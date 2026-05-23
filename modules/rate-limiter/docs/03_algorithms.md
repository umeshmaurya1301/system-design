# 03 — Algorithms

Five algorithms cover ~100% of real rate-limiter implementations. Know all five at depth; know which to pick in interview.

For working Java reference implementations, see [04_algorithms_code.md](04_algorithms_code.md) which links to actual files.

---

## 1. Fixed Window Counter

For each key, keep `count` and `windowStart`. Reset both when the wall clock crosses into a new window.

```
   12:00 ─────────── 12:01 ─────────── 12:02 ─────────── 12:03
   │                 │                 │                 │
   │  count = 0…100  │  count = 0…100  │  count = 0…100  │
   │  RESET ─────────►│  RESET ─────────►│  RESET ─────────►│
```

**Mechanics:**
```
windowStart = floor(now / windowMillis) * windowMillis
if request's window != currentWindow: reset counter
if counter < limit: counter++, allow
else: deny
```

**Pros:**
- O(1) memory per key (two longs).
- Trivially distributable: Redis `INCR` + `EXPIRE` is the whole implementation.

**Cons:**
- **The boundary burst problem.** Limit = 100/min. A client sends 100 at 12:00:59.500 (window A), then another 100 at 12:01:00.500 (window B). Both windows accept it, but the server saw 200 in 1 second.

**Time/space:**
- Time: O(1) per check.
- Space: O(K) where K = active keys.

**When to use:** internal-only services, prototypes, or when paired with a global safety-net limiter that catches boundary bursts.

---

## 2. Sliding Window Log

For each key, keep a sorted log of recent request timestamps. On every request, evict timestamps older than `now - windowMillis`, then check `log.size() < limit`.

```
   now-window                                        now
   │                                                 │
   ▼                                                 ▼
   ●──●──●─────●─────●──●──●──────────────────────────►
                                       ◄── evict ──◄── add now
       (each ● = one request timestamp)
```

**Mechanics:**
```
evict log[t] where t <= now - windowMillis
if len(log) < limit: log.append(now), allow
else: deny
```

**Pros:**
- Exact accuracy. At any wall-clock instant, you count exactly the requests in the last N seconds. No boundary problem.

**Cons:**
- **Memory: O(limit) per key.** 10M users × limit=1000 × 8 bytes = 80GB just for the timestamps, before overhead.
- Redis sorted-set overhead amplifies this — ~64 bytes per member.

**Time/space:**
- Time: O(log N) per check (sorted-set insertion/eviction).
- Space: O(K · limit).

**When to use:** small `limit` and small `K`. Auth endpoints (`5 password resets/hour`), security-critical actions (`3 OTP requests/15min`).

---

## 3. Sliding Window Counter

A compromise between fixed window (cheap, inaccurate at boundaries) and sliding window log (accurate, expensive).

Keep two counters: current-window and previous-window. Estimate the "sliding view" as:

```
estimate = previousCount × (1 - elapsedFractionOfCurrentWindow)
         + currentCount
```

```
        previous window                  current window
   ◄──────── 60s ────────►  ◄──────── 60s ────────►
   │                       │           │            │
   │   previousCount=90    │curr=20    │           now
   │                       │           │            │
                              ◄─25%────► (elapsed)
   estimate = 90 × (1 - 0.25) + 20 = 67.5 + 20 = 87.5
```

**Intuition:** if we're 25% into the current window, the "sliding view of the last full window" is "the last 75% of the previous window plus this window so far." We approximate "last 75% of previous" as `previousCount × 0.75`, assuming uniform distribution within the previous window.

**Pros:**
- O(1) memory per key — same as fixed window.
- ~Exact under typical (non-bursty) traffic. Cloudflare reported <0.003% deviation from a true sliding log in their published analysis.
- Distributable: two Redis counters and a Lua script.

**Cons:**
- Inaccurate when previous-window traffic was extremely bursty (the uniformity assumption fails).
- Slightly trickier to reason about than fixed window.

**Time/space:**
- Time: O(1).
- Space: O(K).

**When to use:** **the sensible default for high-volume distributed limiters.** Used by Cloudflare; Stripe describes a similar approach in their public engineering posts.

---

## 4. Token Bucket

A bucket of capacity `C` refills at `R` tokens/sec. Each request consumes one token; deny when empty.

```
       refill rate R/s
            │
            ▼ ▼ ▼  (continuous trickle)
        ╭───────╮
        │ ●●●●  │ ← capacity C
        │ ●●●●  │
        ╰───┬───╯
            │
            ▼ ← each request takes 1 token
         allow/deny
```

**Mechanics (lazy refill — the trick):**
```
elapsed = now - lastRefillMillis
tokens = min(capacity, tokens + elapsed * R / 1000)
lastRefillMillis = now
if tokens >= 1: tokens -= 1; allow
else: deny
```

Note: no background timer needed. Refill is computed lazily on every request based on wall-clock elapsed.

**Pros:**
- O(1) memory.
- **Native burst support.** A client idle for 60s with R=10/s, C=600 can fire 600 requests at once, then is limited to 10/s. This matches real user behaviour.
- Easy to compute `Retry-After`: `(1 - tokens) / R` seconds.

**Cons:**
- Floating-point arithmetic — careful with comparison rounding. Most implementations use long math (millitokens).

**Time/space:**
- Time: O(1).
- Space: O(K).

**When to use:** **the right default for user-facing APIs.** Used by AWS API Gateway (publicly documented), and most cloud SDK retry-budget code. Picked over sliding-window-counter when you want bursts to be a first-class feature.

---

## 5. Leaky Bucket (as a meter)

A bucket leaks at `L` units/second. Each request adds 1 unit. Overflow = deny.

```
    requests
        │
        ▼
    ╭───────╮
    │ ░░░░  │ ← capacity C
    │ ░░░░  │
    │ ░░░   │
    ╰─┬─────╯
      │ leak L/s
      ▼
```

**Mechanics:**
```
elapsed = now - lastLeakMillis
level = max(0, level - elapsed * L / 1000)
lastLeakMillis = now
if level + 1 <= capacity: level += 1; allow
else: deny
```

**Two variants — be precise about which:**

| Variant | Behaviour | Use case |
|---|---|---|
| **Meter** (this code) | Deny on overflow. Allows bursts up to capacity. | Rate-limit at edge. |
| **Queue** | Buffer rejected requests, drain at L/s. Output is a constant rate. | Downstream is fragile and can't handle bursts at all (legacy systems). |

**vs Token Bucket:** structurally duals — token bucket = "credit balance," leaky bucket = "debt balance." Meter variant behaves the same as token bucket. Queue variant is what people usually mean when they say "leaky bucket" and is more constrained.

**When to use:** the queue variant, when you need a strict constant output rate. For the meter variant, prefer token bucket — its `Retry-After` semantics are cleaner.

---

## Memory and accuracy quick-reference

| Algorithm | Memory/key | Burst behaviour | Boundary burst | Notes |
|---|---|---|---|---|
| Fixed window | O(1) | Up to limit | **YES — broken** | Cheap. Pair with safety net. |
| Sliding window log | O(limit) | Up to limit at start of window only | No | Most accurate, most expensive. |
| Sliding window counter | O(1) | Up to limit start-of-window | No (approx) | Good default. |
| Token bucket | O(1) | **Native bursts up to capacity** | No | Best for user-facing APIs. |
| Leaky bucket (meter) | O(1) | Up to capacity | No | Dual of token bucket. |
| Leaky bucket (queue) | O(queue) | None — strict constant output | No | Use only when downstream demands smoothing. |

## Common mistake

Picking the algorithm before understanding the traffic. The "correct" algorithm is a function of:
- Limit value (`5/hour` favors log, `5000/min` favors counter/bucket).
- Active keys (`<1M` lets you afford log, `>100M` forces O(1) algorithms).
- Whether bursts are desirable (token bucket) or harmful (leaky bucket queue).

If you state "let's use sliding window counter" without showing you considered the others, the interviewer assumes you memorized one.

## Interview Tip

When asked "which algorithm would you use?", **don't just name one**. Say something like:

> "For most user-facing endpoints I'd use token bucket — it allows the natural bursts that real users produce, and the math for `Retry-After` is clean. For a small number of high-stakes endpoints — login, password reset — I'd switch to sliding-window-log because the limit is tiny (5/hour) and exactness matters more than memory. For a global safety-net limiter I'd use sliding-window-counter since it's O(1) but doesn't have the fixed-window boundary problem."

Three different algorithms, three different reasons. That's the SDE2/SDE3 answer.
