# 11 — Interview Guide

How to actually run this problem in a 45–60 minute interview. The rate-limiter question is asked a lot; interviewers have heard every memorised answer. Standing out means structure, depth in the right places, and honesty about trade-offs.

## The arc of a good answer (in time order)

```
   00:00  ┃ Clarify (5 min) — requirements, scale, latency, NFRs
   05:00  ┃ Restate (1 min) — "so we're building X, Y, Z. Right?"
   06:00  ┃ HLD sketch (5 min) — placement (gateway), 4-tier diagram
   11:00  ┃ Algorithm choice (5 min) — token bucket primary, sliding window
          ┃                          counter for global, log for security
   16:00  ┃ Storage / shared state (10 min) — Redis, Lua, atomicity
   26:00  ┃ Failure handling (5 min) — fail-open/closed by endpoint
   31:00  ┃ API surface (3 min) — 429, headers, body
   34:00  ┃ Multi-tenancy / rules (5 min) — DB → config → cache
   39:00  ┃ Scaling deep-dive (any 1-2 of:) — hot keys, multi-region,
          ┃   cost-based, microservices
   45:00  ┃ Open Q's, summary, "what did I miss?"
```

The times are illustrative — the **order** is what matters. If you hit storage before HLD, the interviewer has to constantly map your details to a diagram in their head. That's mental load they take out on your grade.

## How to approach this problem (step by step)

### Step 1: Clarify (don't skip even if the interviewer says "just start")
See [02_requirements.md](02_requirements.md). The minimum is:
- Limit dimension (per-user? per-IP?)
- Tiered (free/paid)?
- Bursts allowed?
- Scale (req/s, active keys)?
- Latency budget for the limiter?
- What happens when the store is down?

### Step 2: Restate assumptions
After 5 minutes of clarifying, **summarise back**. Force the interviewer to confirm before you spend 30 minutes designing for the wrong target. See the "Sample assumptions" block in [02_requirements.md](02_requirements.md).

### Step 3: Place the limiter in the request path
Draw the 4-tier diagram (CDN / API Gateway / Service Mesh / In-process). Pick **API Gateway** as primary, **with stated reasoning**.

### Step 4: Pick the algorithm
**Not one** — at least two, justified by traffic shape:
- Token bucket (primary, user-facing, allows bursts)
- Sliding window counter (global safety net or high-volume reads)
- Sliding window log (security-critical, small limits)

### Step 5: Walk shared state
This is where the question gets hard. See [06_distributed_design.md](06_distributed_design.md).
- Single instance → multi-instance → shared store (Redis).
- INCR + EXPIRE race → Lua script.
- Per-algorithm Redis data structures.

### Step 6: Failure handling
Default fail-open, override fail-closed for specific endpoints. See [07_failure_handling.md](07_failure_handling.md).

### Step 7: API and rule storage
Headers, body, status code. Rules: DB → config service → local cache.

### Step 8: At least one deep dive
Pick one and go deep:
- Hot-key mitigation
- Multi-region
- Cost-based limiting
- Service-to-service

### Step 9: Summarise and ask
> "What did I miss that you'd like me to expand on?"

This signals confidence and respects the interviewer's remaining time.

## Common mistakes (and the strong alternative)

### Mistake 1: Jumping to "use Redis"
Weak: "I'd use Redis with INCR for counters."  
Strong: "I'd start in-memory for the per-instance case to show the algorithm, then add Redis as the shared store, then explain why Lua is needed for atomicity."

The interviewer wants to **see your reasoning unfold**, not your final answer dropped.

### Mistake 2: One algorithm, no justification
Weak: "I'll use sliding window."  
Strong: "Token bucket as the primary because it supports bursts cleanly. For the global safety net I'd use sliding window counter — O(1) memory and no boundary problem."

### Mistake 3: Forgetting the boundary burst on fixed window
If you mention fixed window without flagging that it allows up to 2× the limit at the boundary, the interviewer will ask leading questions. Pre-empt.

### Mistake 4: Treating "atomic" as magic
Specify *what observer* sees atomicity: same-JVM threads, other Redis clients, both. See the atomicity walkthrough in [04_algorithms_code.md](04_algorithms_code.md).

### Mistake 5: No failure story
"What if Redis goes down?" — if you don't have a confident answer, the interviewer thinks you haven't operated systems. The fail-open/closed-by-endpoint answer is the differentiator.

### Mistake 6: No metrics / observability
A real limiter emits `allowed_count`, `denied_count`, `top_hot_keys`, `redis_latency`, `fallback_invocations`. Volunteering this list signals operational maturity.

### Mistake 7: Forgetting the rule layer
Algorithm + storage + API → 75% done. Where do the limit *values* come from? See [09_rule_storage.md](09_rule_storage.md).

## Questions the interviewer is likely to ask (and strong answers)

> **"What happens if a user spreads requests across multiple instances?"**

Walk through it: each instance with its own counter → N× limit overshoot → shared store fixes it → Redis with atomic ops → Lua for compound check-and-set. Three layers of "why this and not the previous."

> **"How do you handle Redis being down?"**

The three-part answer from [07_failure_handling.md](07_failure_handling.md): detection (timeout + circuit breaker), policy (fail-open default, fail-closed for specific endpoints with reasoning), telemetry (alert on fallback invocations and denied-ratio drop to 0).

> **"How do you scale to 1M req/s?"**

Layered: hybrid local + Redis (most requests stay local), Redis cluster sharding, hot-key mitigations, approximate algorithms. Not "shard Redis."

> **"How do you make the rule change propagate to all gateways?"**

DB → config service (with watches) → local cache (with TTL + push invalidation). Three layers, each with a different concern. Stress: "I'd not store rules in Redis with the counters — failure coupling."

> **"What if a single user has 100k req/s — hot key?"**

Layer the answer: local negative cache → key splitting → approximate counter (CRDT-style) → out-band detection and bypass.

> **"Can a client client be rate-limited if they have a valid token?"**

Yes. Auth and rate-limit are independent. A valid token means "you are who you claim to be"; rate limit means "you've used your quota." A user can pass auth and still hit a 429.

> **"Should rate-limit be synchronous or asynchronous?"**

Synchronous on the request path — async would mean accepting the request before knowing whether it's over-quota, which is too late to be useful. Async makes sense only for *logging* / counting *after* the decision (e.g. for billing).

## SDE2 vs SDE3 signals

What separates the two levels in interviewer notes:

| | **SDE2 signals** | **SDE3 signals** |
|---|---|---|
| Algorithm | Names all 5, picks one with reasoning. | Picks 2–3 for different endpoints with explicit traffic-shape reasoning. |
| Storage | Redis + INCR. | Redis + Lua, with the EXPIRE-race story. |
| Failure | Fail-open or fail-closed. | Fail-open default + fail-closed exceptions, with reasoning for each. |
| Multi-instance | "Use Redis." | Hybrid local + Redis, hot-key story, approximate counters. |
| Rules | "Stored somewhere." | DB + config + cache, with propagation story. |
| Observability | "We'd have metrics." | Names 4–5 specific metrics with alert conditions. |
| Trade-offs | Lists them when asked. | Volunteers them with the choices. |
| Surprises | "I'm not sure" → moves on. | "I'm not sure — here's how I'd find out" or "here's a related thing I do know." |

The headline difference: SDE2 answers the question; SDE3 **shapes the conversation**. The interviewer should feel they're guiding you between depth areas rather than dragging answers out.

## Checklist before you finish your answer

Walk through this before saying "I'm done":

```
   [ ]  Stated assumptions (scale, latency budget, accuracy)
   [ ]  Placement chosen (API gateway as primary) with reason
   [ ]  At least 2 algorithms with reasoning per endpoint class
   [ ]  Storage chosen (Redis) with atomicity story (Lua)
   [ ]  Failure handling (fail-open default + endpoint exceptions)
   [ ]  API surface (429 + standard headers + Retry-After)
   [ ]  Rule storage layered (DB → config → cache)
   [ ]  Multi-tenancy considered (free vs paid tiers)
   [ ]  Observability metrics named (≥ 4)
   [ ]  Hot-key / scaling mention (at least 1 mitigation)
   [ ]  Asked "what would you like me to expand on?"
```

Missing any one of these is recoverable — missing 3+ usually downgrades the rating.

## Interview Tip

The single most-important interview behaviour for this question: **state trade-offs before being asked.** Every algorithm choice has a downside. Every storage choice has a failure mode. Saying "the trade-off here is X" without prompting is what makes the difference between "knows the answer" and "thinks like a designer."

If you walk out remembering only one thing from this doc, it's that.
