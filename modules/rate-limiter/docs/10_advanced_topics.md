# 10 — Advanced Topics

The follow-up questions interviewers ask after you've shown you understand the basics. Each section is a thread the interviewer might pull on; pre-load the answer.

## Soft limits vs hard limits

| | **Hard limit** | **Soft limit** |
|---|---|---|
| Behaviour | Deny with 429. | Allow but **warn** (log, alert, charge extra). |
| Where used | Quota enforcement, abuse prevention. | Tiered overage billing, capacity planning headroom. |
| Example | "Free tier: 100/min, deny beyond." | "Paid tier: 10k/min target. Allow up to 12k, but bill overage." |

A real system often has both: a soft limit at "expected peak" for billing/alerting, and a hard limit at "we'd actually fall over here" for protection. The soft limit reflects business policy; the hard limit reflects capacity.

## Burst allowance

"100/min sustained, but allow short bursts up to 500" is a common product requirement. Three ways to express it:

### Two-tier token bucket (recommended)
```
   capacity         = 500        // burst pool
   refillRate/sec   = 100/60     // sustained rate
```
Idle client accumulates up to 500 tokens; can fire 500 at once; then is limited to 1.67/s afterwards. Clean, natural.

### Sliding window with overlay
```
   sustained limiter: 100/60s   (sliding window counter)
   burst limiter:     500/10s   (sliding window counter)
   request allowed iff BOTH allow it
```
More explicit about the two regimes; expensive (2 Redis round-trips per request unless batched in one Lua call).

### Leaky bucket queue
Allows bursts up to capacity but smooths output. Use only if downstream needs constant rate. See [03_algorithms.md](03_algorithms.md).

## Sliding-window accuracy vs memory trade-off (revisited)

The recurring theme:

```
   accuracy ▲
            │     Sliding Window Log
            │     • exact
            │     • O(limit) memory
            │
            │           Sliding Window Counter
            │           • ~exact (Cloudflare: <0.003% off)
            │           • O(1) memory
            │           ← good default for most workloads
            │
            │                  Token / Leaky Bucket
            │                  • exact w.r.t. their semantics
            │                  • O(1) memory
            │                  • support bursts (token) or smoothing (leaky)
            │
            │                        Fixed Window
            │                        • broken at boundaries
            │                        • O(1) memory
            │                        ← only when paired with safety net
            │
            └──────────────────────────────────────────────► memory
```

Knowing the **shape of this trade-off** lets you justify any pick under interview pressure. Choose the simplest algorithm that meets the accuracy bar.

## Global rate limiting vs per-region

```
   Pattern A: Per-region
   ─────────────────────
     us-east  ─► Redis-east  (limit 1000/min applied here)
     eu-west  ─► Redis-west  (limit 1000/min applied here)
     ap-south ─► Redis-south (limit 1000/min applied here)
     
     Effect: user can get 3000/min total if they hop regions.
     Use when: regional stickiness, limits are an upper bound not a budget.
```

```
   Pattern B: Global (home region)
   ───────────────────────────────
     User's "home" region holds their counter.
     Other regions forward the rate-limit check there.
     
     Effect: true global limit. Cross-region latency on the check.
     Use when: financial/compliance limits ("max 1 password reset per hour
     worldwide for this user").
```

```
   Pattern C: Approximate global
   ─────────────────────────────
     Local Redis per region, periodic sync (every 100ms) to a global aggregator.
     Each region uses (global_count + local_estimate) to decide.
     
     Effect: limit can be exceeded by N regions × increments-since-sync.
     Use when: scale rules out Pattern B; Pattern A is too loose.
```

| | Latency added | Limit accuracy | Operational complexity |
|---|---|---|---|
| A (per-region) | 0 | N× overshoot | low |
| B (home region) | + cross-region RTT | exact | medium |
| C (approximate) | 0 | small overshoot | high |

**Default for SaaS:** Pattern A with a generous limit. Reach for B or C only when a specific endpoint mandates it.

## Rate limiting in microservices (service-to-service)

The API gateway can't see service-to-service traffic. So east-west rate limiting needs a different mechanism:

```
   Pattern 1: Client-side libraries (in each service)
     - Each service vendors a rate-limit client.
     - Limits are enforced *as the caller is about to make the request*.
     - Configuration via a central config service.
     - Drawback: each service team has to wire it up.
     
   Pattern 2: Service mesh sidecar
     - Envoy/Linkerd intercepts all outgoing traffic.
     - Sidecar enforces limits via a shared store (Envoy supports a
       "global rate limit service" protocol).
     - Drawback: requires mesh adoption. Adds latency per hop.
     
   Pattern 3: Server-side enforcement (the called service does it)
     - Each service rate-limits incoming traffic by caller identity.
     - Identity from mTLS / service tokens.
     - Drawback: noisy neighbours still consume server resources just to
       be denied. Better to deny at the caller.
```

In practice: **client-side + server-side defense in depth.** Caller backs off to be a good citizen; callee enforces to protect itself when the caller misbehaves. Envoy is the operational sweet spot if you have a mesh.

## Throttling vs rate limiting (the language trap)

Terminology in this space is **inconsistent across vendors**. Be precise:

| Term | Common meaning | Synonyms |
|---|---|---|
| **Rate limiting** | Reject requests above a threshold. | Quota enforcement, gating. |
| **Throttling** | Slow requests above a threshold — queue, delay, or stream-pace. | Shaping, paced execution. |
| **Load shedding** | Drop requests when the *server* is overloaded — independent of who sent them. | Brownout, degradation. |
| **Backpressure** | Signal upstream to slow down (TCP-style). | Flow control. |

**Common mistake:** treating them as synonyms. They're not, and senior interviewers will probe the distinction. "Rate limit" denies; "throttle" delays; "load shed" drops based on server state; "backpressure" signals upstream. A real system uses several at different layers.

## Other corners worth knowing

### Distributed semaphore vs rate limiter
A semaphore limits *concurrent* requests, not requests per unit time. "Max 10 concurrent" needs a different mechanism (often Redis `INCR` + `DECR` around the request, with care for crash leaks).

### Cost-based rate limiting
Not all requests cost the same. A `/api/search` may be 100× the cost of a `/api/profile`. Solution: each endpoint declares a cost (e.g. 1, 10, 100), and the token bucket deducts that many tokens. Limit becomes "1000 cost-units per minute" instead of "1000 requests per minute."

### Adaptive rate limiting
Limits that **shift dynamically** based on system state. If downstream latency is rising, lower limits automatically. AWS uses this in some services. Increases protection at the cost of unpredictability for clients.

### Race-the-grant patterns
For premium APIs, the limit isn't "per minute" but "first N people to call this endpoint get the offer." Implementation is closer to a distributed semaphore than a rate limiter, but candidates sometimes confuse the two.

## Common mistake

Using one algorithm everywhere. The right design has **different algorithms for different endpoints**:
- High-volume reads → sliding window counter (cheap, accurate enough).
- User-facing writes → token bucket (allows natural bursts).
- Security-critical endpoints → sliding window log (small limit, exactness matters).
- Internal-only safety net → fixed window (cheap).

If you describe one algorithm and never revisit, you're either oversimplifying or you didn't think about the heterogeneity of real endpoints.

## Interview Tip

These topics are **follow-up territory** — don't volunteer them unless you've nailed the basics. But have one-sentence answers ready:

> "Cost-based limiting? Yeah — instead of 'requests per minute,' each endpoint declares a cost in 'tokens' and the bucket charges that many. Useful when endpoint cost varies widely."

> "Throttling vs rate limiting? Rate limit denies, throttle delays. Different mechanism, different SLO impact, often used together."

The signal you give by being precise on terminology and ready with follow-ups is **larger than the content itself**. It's "this person has actually built and operated one." That's the senior bar.
