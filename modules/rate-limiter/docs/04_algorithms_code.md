# 04 — Algorithm Code Tour

Each algorithm in [03_algorithms.md](03_algorithms.md) has a working plain-Java implementation under `src/main/java/org/designlab/ratelimiter/`. This doc tells you what to look for in each file — read alongside the source.

All algorithms implement the single interface:

```
src/main/java/org/designlab/ratelimiter/model/RateLimiter.java
```

```java
public interface RateLimiter {
    boolean allowRequest(String userId);   // atomic check-and-consume
    RateLimitResult getStatus(String userId);
}
```

Treat `userId` as "limit key" — the same code handles IP, API key, or composite keys.

---

## In-memory algorithms

### `algorithms/FixedWindowRateLimiter.java`

What to look for:
- **`ConcurrentHashMap.compute(...)` lambda** — *why* we don't use `AtomicLong` alone. The window-rollover step is a multi-field update (`windowStart` + `count`); independent atomics race during rollover.
- The "WRONG approach" javadoc on `allowRequest` shows the classic interview footgun: `if (count.get() < limit) count.incrementAndGet()` — read-then-write race that lets `limit+1` through under concurrency.
- The boundary burst problem is in the class javadoc, not the code (the *code* doesn't fix it — that's the point).

### `algorithms/SlidingWindowLogRateLimiter.java`

What to look for:
- Why `ArrayDeque` and not `TreeSet` — head/tail-only access pattern, no random reads.
- Memory cost made explicit in the class doc: `O(limit)` per key.
- The eviction loop runs on every `allowRequest`. If the deque is huge and most entries are expired, this is O(N) — acceptable because in practice `N ≤ limit`.

### `algorithms/SlidingWindowCounterRateLimiter.java`

What to look for:
- The `rotateIfNeeded` method — the **multi-field rotation** that makes `ConcurrentHashMap.compute` necessary.
- The edge case for "more than one window has passed" (silent key) — both counters reset, otherwise stale `previousCount` from hours ago contaminates the estimate.
- The accuracy claim (Cloudflare's <0.003% deviation) — that's the engineering pitch for this algorithm.

### `algorithms/TokenBucketRateLimiter.java`

What to look for:
- **Lazy refill** — the most important idea in the file. The WRONG-approach javadoc explicitly contrasts with a `ScheduledExecutorService` ticker. Lazy is O(1) per request; ticker is O(active_keys) per tick.
- Why we still update `lastRefillMillis` on a deny: prevents double-credit on the next call.
- Why `tokens` is `double` and not `long`: fractional tokens between integer thresholds. In production you'd use `millitokens` (long) to avoid float comparison surprises.

### `algorithms/LeakyBucketRateLimiter.java`

What to look for:
- The class javadoc distinguishes **meter vs queue** variants. This file implements the meter — the queue variant needs an actual queue and a draining thread (not implemented here).
- Structural duality with token bucket: this code is nearly identical with "fill on add, leak on time" instead of "drain on take, refill on time."

---

## Distributed algorithms (Redis-backed)

### `distributed/RedisRateLimiter.java` — naive fixed-window

What to look for:
- **The race in the class javadoc** — `INCR` then `EXPIRE` is two operations. If the process dies between them, the key has no TTL → leaks forever.
- The "set TTL only on first increment" idiom (`if (count == 1) jedis.expire(...)`). Saves one round-trip per request in the window but exposes the race above.
- Inline Redis commands as comments above each Jedis call.

### `distributed/RedisAtomicRateLimiter.java` — Lua sliding-window-log

What to look for:
- **The Lua script as a constant** — read it. Five lines: `ZREMRANGEBYSCORE`, `ZCARD`, conditional `ZADD` + `PEXPIRE`. Redis runs scripts single-threaded, so no other client observes intermediate state.
- **Why sorted sets, not lists** — `ZREMRANGEBYSCORE` evicts expired in O(log N + M) without scanning. Lists would require popping one at a time.
- **The "timestamp as both score and member" trap** — sorted set members must be unique. Same-millisecond collisions silently undercount. Production fix: append a UUID to the member.
- The WRONG-approach javadoc shows what the naive `ZCARD` + `ZADD` (without Lua) race looks like.

### `distributed/HybridRateLimiter.java` — local cache + Redis

What to look for:
- **Why a *negative* cache, not a positive cache.** Class javadoc explains: caching "allow" is unsafe (other instances could push the user over the global limit between our cache write and the next request); caching "deny" is safe within the window.
- The composition pattern: `HybridRateLimiter` takes any `RateLimiter` as the authoritative source. Wrap a `RedisAtomicRateLimiter` and you've added a fast deny path.
- The caveat about per-instance caches: the optimization is for *sustained abuse*, not the first request. Each instance independently learns about each abuser.
- What's **not** here: the "fair-share local + borrow-from-global" pattern. See [06_distributed_design.md](06_distributed_design.md) for that — it's a separate design choice.

---

## The atomicity problem (read this section even if you skip the others)

Three escalating versions of the same logic — only the third is safe.

### Version 1 — broken naive (DO NOT USE)
```java
long count = jedis.get(key);   // read
if (count < limit) {
    jedis.set(key, count + 1); // write — RACE!
    return true;
}
```
Between read and write, another client (or another thread on this client) can read the same value, pass the check, and write `count + 1` too. Both clients now see `count + 1` and both have been "allowed" — but the true count is `count + 2`. Result: `limit` can be exceeded by up to `(N concurrent clients - 1)`.

### Version 2 — `INCR` is atomic, but `EXPIRE` isn't tied to it
```java
long count = jedis.incr(key);        // atomic
if (count == 1) jedis.expire(key, w); // race window: crash here → leak
return count <= limit;
```
`INCR` is fine. But `EXPIRE` is a second round-trip. If the process crashes between them, the key has no TTL. See `RedisRateLimiter.java`.

### Version 3 — Lua script (correct)
```lua
local count = redis.call('INCR', KEYS[1])
if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
return count
```
Both ops in one script. Redis runs Lua single-threaded — atomic from every client's perspective. See `RedisAtomicRateLimiter.java`.

**The same pattern applies to every check-then-act sequence in Redis.** When in doubt: Lua script.

---

## Algorithm selection — comparison table

| Algorithm | Memory/key | Bursts? | Boundary burst | Distributed cost | Implementation cost |
|---|---|---|---|---|---|
| Fixed window | O(1) | yes | **YES — broken** | INCR + EXPIRE | trivial |
| Sliding window log | O(limit) | start-of-window only | no | ZADD/ZREMRANGEBYSCORE + Lua | medium |
| Sliding window counter | O(1) | start-of-window only | no (approx) | 2× INCR + Lua | medium |
| Token bucket | O(1) | **native, up to capacity** | no | Lua (compute + update) | medium |
| Leaky bucket (meter) | O(1) | up to capacity | no | Lua | medium |
| Leaky bucket (queue) | O(queue) | none (smoothed output) | no | rarely Redis — needs queue | high |

### Picking the right one (decision flow)

```
                       Bursts desirable? ──── Yes ──► Token Bucket
                              │
                              No
                              ▼
                     Limit value small? ──── Yes (e.g. 5/hr) ──► Sliding Window Log
                              │
                              No
                              ▼
                     Need O(1) memory? ─── Yes ──► Sliding Window Counter
                              │
                              No
                              ▼
                       Internal-only? ──── Yes ──► Fixed Window
```

## Common mistake

Treating "atomic" as a magic incantation. **Atomic with respect to what observer?**
- `AtomicLong.incrementAndGet()` is atomic to other threads in the same JVM.
- `Redis INCR` is atomic to other clients of the same Redis.
- Neither is atomic if you mix them — e.g. "increment a `JedisCluster` counter AND a local counter" needs explicit coordination.

If you mention "atomic" in an interview, follow it with "with respect to {other JVM threads | other Redis clients | both}." That precision is what SDE3-level answers sound like.

## Interview Tip

When the interviewer asks "how do you make the counter atomic across multiple application instances?", **do not jump to Lua**. Walk through it:

1. "Within one instance, `ConcurrentHashMap.compute` or `AtomicLong` gives me per-JVM atomicity."
2. "Across instances, we need a shared store. Redis's `INCR` is atomic with respect to other Redis clients."
3. "But check-then-act sequences — like 'INCR then EXPIRE only on first hit' — require both ops in one Lua script, because Redis runs scripts single-threaded."

Three levels of atomicity, each motivated by the previous one's limitation. That's the structured reasoning interviewers grade for.
