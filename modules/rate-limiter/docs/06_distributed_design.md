# 06 — Distributed Design

The hard part of rate limiting at scale is **shared state**. Algorithm choice is the easy part — making it work across N instances without races is what the senior interview is actually about.

## Why a single instance isn't enough

```
            ┌─────────────┐
   100/min  │ Instance A  │  count = 50
   limit    └─────────────┘
            ┌─────────────┐
            │ Instance B  │  count = 50
            └─────────────┘
            ┌─────────────┐
            │ Instance C  │  count = 50
            └─────────────┘

   Total seen by user: 150  (3× the intended limit)
```

If each instance keeps its own counter, the limit gets multiplied by the number of instances. Either:
1. **Share the counter** — Redis (the common path).
2. **Approximate** — give each instance `limit / N` and accept ±N% error.
3. **Coordinate periodically** — instances broadcast their counts.

Option 1 is the default. Options 2 and 3 are the optimisations.

## Shared-state options

| Store | Pros | Cons |
|---|---|---|
| **Redis** | µs latency, atomic ops + Lua, pub/sub, mature client libs. | Operational overhead — needs HA setup. Single shard is a SPOF. |
| **Memcached** | Even faster, simpler. | No Lua, no sorted sets. Atomic ops are limited (no compound check-then-act). |
| **DynamoDB / Cassandra** | No-ops storage (managed). | 5–20ms latency. Conditional writes work but expensive. Not for hot-path. |
| **Zookeeper / Etcd** | Strongly consistent. | Designed for config / leader election, NOT for high-throughput counters. Will fall over at 10k+ writes/s. |
| **In-process broadcast (gossip)** | No external dep. | Eventually consistent. Acceptable only for soft limits. |

**99% of production rate limiters use Redis.** The remainder use a custom approximate algorithm precisely because they couldn't tolerate Redis as a hot-path dependency.

## Redis data structures per algorithm

### Fixed window — `INCR` + `EXPIRE`
```
key      : rl:<rule>:<user>:<windowStart>
value    : counter (integer)
TTL      : windowMillis
```
- `INCR key` — atomic increment, returns new value.
- `EXPIRE key seconds` — sets TTL. Apply only when `count == 1` to save calls.
- **Race:** crash between INCR and EXPIRE → key leaks. Fix: Lua.

See `distributed/RedisRateLimiter.java`.

### Sliding window log — sorted set
```
key      : rl:<rule>:<user>
members  : timestamps (also used as scores)
TTL      : windowMillis (refreshed on add)
```
- `ZREMRANGEBYSCORE key -inf <cutoff>` — evict expired timestamps.
- `ZCARD key` — count remaining.
- `ZADD key <now> <now>` — add this request.
- All three in a Lua script for atomicity.

See `distributed/RedisAtomicRateLimiter.java`.

### Sliding window counter — two `INCR`s in Lua
```
prev_key  : rl:<rule>:<user>:<prevWindow>     value: counter
curr_key  : rl:<rule>:<user>:<currWindow>     value: counter
```
- Lua: read both, compute weighted sum, INCR curr if under limit.
- Both keys auto-expire after 2× window.

### Token bucket — hash + Lua
```
key       : rl:<rule>:<user>
fields    : tokens (float as string), lastRefillMillis (long)
TTL       : a few minutes of inactivity (auto-cleanup)
```
- Lua reads both fields, computes lazy refill, decrements, writes back.
- One round-trip total.

### Leaky bucket — same shape as token bucket
Hash with `level` + `lastLeakMillis`. Identical script structure.

## Race conditions to watch for

### 1. Read-then-write race (the classic)
```java
long c = jedis.get(key);
if (c < limit) jedis.set(key, c + 1);
```
Two clients both read `c=50`, both write `c+1=51`. True count is 52. **Fix:** `INCR` (already atomic) or Lua.

### 2. INCR-then-EXPIRE crash race
Crash between `INCR` and `EXPIRE` leaves a key without TTL. **Fix:** put both in Lua.

### 3. Sorted-set same-millisecond collision
Two requests in the same millisecond, both use timestamp as the unique member: the second `ZADD` is a no-op (member already exists). **Fix:** append a UUID or thread counter to the member string.

### 4. Lua script timeout
Lua scripts run single-threaded — a slow script blocks all Redis commands. Default `lua-time-limit` is 5s, after which Redis logs a warning but the script keeps running (other clients see errors). **Fix:** keep scripts short, never call blocking commands in Lua.

### 5. Clock skew between application instances
`now = System.currentTimeMillis()` differs across instances. If you use it as a sorted-set score, an instance with a clock 500ms ahead will write "future" timestamps that the next instance's `ZREMRANGEBYSCORE -inf <now-window>` won't evict. **Fix:** use Redis's own clock (`TIME` command, redis.call('TIME')` in Lua) as the source of truth.

## Hot-key problem

A single key (`rl:/login:user:popular`) can receive 100k+ req/s — all going to one Redis shard.

```
                         ┌─────────────┐
   all traffic ───►──── │ Redis shard │  ← bottleneck
   for popular           │      A      │
   user                  └─────────────┘
                         ┌─────────────┐
                         │ Redis shard │  ← idle
                         │      B      │
                         └─────────────┘
                         ┌─────────────┐
                         │ Redis shard │  ← idle
                         │      C      │
                         └─────────────┘
```

**Mitigations (in order of cost):**

1. **Local cache** (HybridRateLimiter) — keep a per-instance deny-cache for already-rejected users. Saves Redis calls for the abuse case.
2. **Split the hot key.** Replace `rl:/login:user:X` with N sub-keys `rl:/login:user:X:{0..N-1}`. Each request routes to a sub-key by `hash(requestId) % N`. Combine counters when checking. Trade-off: imprecise (each sub-key races independently), so the effective limit becomes `~N × limit / N = limit`, but with some slop.
3. **Coordinated approximate counter (CRDT-ish).** Each instance keeps a local counter that increments on each request and a soft cap. Periodically (e.g. every 100ms) sync to Redis. Trade-off: limit can be exceeded by `N × (local_increment_since_sync)` between syncs.
4. **Out-band detection.** When you see a hot key (via monitoring), bypass it: hardcoded deny list, slower endpoint, captcha, etc.

The order matters. Don't reach for option 2 if option 1 solves it.

## Local cache + Redis hybrid

Two patterns under this name — make sure you specify which:

### (a) Negative cache (implemented)
What `distributed/HybridRateLimiter.java` does. Cache *deny* decisions locally; allow decisions go through to Redis.

| When it helps | When it doesn't |
|---|---|
| A small set of abusers hammering the API. | First-request scenarios. |
| Per-IP limiters under botnets. | Spread-out, fair traffic — every request still hits Redis. |

### (b) Fair-share local + borrow-from-global
Each instance gets `limit / N` locally. If local is exhausted, ask Redis for "spare capacity" from other instances' unused quotas.

```
   Global limit:   1000/min
   Instances:      10
   Local share:    100/min each
   
   Instance A: used 100 locally
       → before denying, ask Redis: "global usage so far?"
       → Redis reports 600/1000 used → spare 400
       → A "borrows" 50 → local cap raises to 150
       → cache the borrow for 10s
```

| Pros | Cons |
|---|---|
| Most requests skip Redis entirely (when each instance is within its share). | Trickier code. Borrow races between instances. |
| Naturally reduces hot-key pressure. | Imprecise — global limit might be briefly exceeded by `N × borrow_increment`. |

This is the pattern Stripe describes in their engineering posts. **Not implemented in this module** — it's a follow-up exercise.

## Cross-region: global vs regional limits

```
  Region: us-east             Region: eu-west             Region: ap-south
  ┌──────────────┐           ┌──────────────┐           ┌──────────────┐
  │ Redis-east   │           │ Redis-west   │           │ Redis-south  │
  └──────────────┘           └──────────────┘           └──────────────┘
```

Two designs:

1. **Per-region limit** — each region has its own Redis. Limits are enforced per-region. A user moving regions effectively gets `N × limit`. **Use when:** users are sticky to a region and a generous limit is fine.

2. **Global limit via a "home" region** — each user has a designated region; their counter lives there. Other regions forward to it. **Use when:** strict global limits matter (spend protection). Adds cross-region latency.

3. **Approximate global** — local Redis per region, periodic sync to a global aggregator. Limit is enforced approximately. **Use when:** scale is too large for option 2 and option 1 is too loose.

Option 1 is the typical default. Reach for 2 or 3 only when budget-protection or compliance requires.

## Common mistake

Talking about "atomic Redis ops" without specifying *which observer* sees atomicity. Inside the Redis process, Lua is atomic. To the application calling Redis, the application code around the call is **not** atomic — anything between "build the request" and "process the response" can interleave with other threads. If you're combining a Redis check with a local check, you need explicit coordination (e.g. a local lock).

## Interview Tip

If asked "how would you scale this to 1M req/s?", the worst answer is "shard Redis." The right answer walks the layers:

1. **First:** is Redis even necessary on the hot path? A hybrid local + Redis design can keep most requests off Redis entirely.
2. **Then:** Redis cluster sharding by limit-key. With consistent hashing on the key.
3. **Then:** hot-key mitigation (cache, key-splitting, approximate counters).
4. **Then:** approximate algorithms (fair-share local + borrow) when the limit doesn't need to be exact.

That's a layered scaling story — interviewers can follow up at any step. "Shard Redis" alone is a one-line answer with nothing to drill into.
