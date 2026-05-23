# 07 — Failure Handling

A rate limiter that adds itself as a SPOF is worse than no rate limiter. This doc covers the failure scenarios and the decisions you'll be asked about in interviews.

## The central question: fail-open vs fail-closed

When the rate-limit store (Redis) is unreachable, you have exactly two choices:

| Mode | Decision on Redis failure | Risk |
|---|---|---|
| **Fail-open** | Allow the request. | Abuse traffic gets through. Cost/security exposure. |
| **Fail-closed** | Deny the request. | Legitimate users see 429. Limiter availability becomes a SPOF for the API. |

Neither is universally right. **The correct answer is "per-endpoint":**

```
  /api/orders          ─► fail-open  (revenue path, latency-sensitive)
  /api/profile         ─► fail-open
  /api/signup          ─► fail-closed (abuse vector, irreversible)
  /api/payment/charge  ─► fail-closed (financial risk)
  /api/password/reset  ─► fail-closed (security-critical)
  /api/login           ─► fail-closed (brute-force vector)
```

**Rule of thumb:** fail-open by default. Fail-closed only when allowing an unlimited burst could cause irreversible damage (money, account takeover, signup floods).

### Stating this in an interview

> "I'd fail-open by default — the rate limiter shouldn't degrade the API's availability. But for endpoints where unlimited bursts could cause real harm — signups, payments, password resets — I'd fail-closed. The trade-off is a brief outage of those endpoints during a Redis failure, which is acceptable because they're not on the latency-critical path."

That's a complete answer in three sentences with explicit reasoning. Far stronger than "fail-open" or "fail-closed" alone.

## What can go wrong

| Failure mode | Symptom | Mitigation |
|---|---|---|
| **Redis hard down** (whole cluster) | All `eval` / `INCR` calls error. | Per-endpoint fail-open/closed policy. Circuit breaker to stop hammering. |
| **Redis partial down** (one shard) | Subset of keys errors. | Same as above, scoped to the affected hash range. |
| **Redis slow** (network spike, GC pause) | Latency p99 jumps from 1ms to 200ms. | Timeout on the client (e.g. 50ms) → treat timeout as "failure" → policy. |
| **Network partition** (gateway can't reach Redis) | Connect errors. | Circuit breaker + retry budget. |
| **Lua script bug** | Specific keys consistently error. | Versioned script, canary deploy, roll back. |
| **Hot-key DoS** | One key gets 100k req/s, shard overloaded. | See hot-key mitigations in [06_distributed_design.md](06_distributed_design.md). |
| **TTL leak** (INCR without EXPIRE — see `RedisRateLimiter.java`) | Memory growth on Redis. | Use Lua. Set `maxmemory-policy allkeys-lru` as a safety net. |
| **Gateway crash mid-request** | Counter incremented, request never served. | Acceptable — the user can retry. Don't try to "undo" the increment; it's a slippery slope. |

## Circuit breaker pattern

```
                  ┌──────────────────────────────┐
                  │      Closed (normal)         │
                  │  Every request hits Redis.   │
                  └──────────────┬───────────────┘
                                 │ errors > threshold
                                 ▼
                  ┌──────────────────────────────┐
                  │       Open (degraded)        │
                  │  Skip Redis. Apply fallback. │
                  └──────────────┬───────────────┘
                                 │ cooldown elapsed
                                 ▼
                  ┌──────────────────────────────┐
                  │      Half-open (probing)     │
                  │  Send 1% to Redis. If OK,    │
                  │  → Closed. If fail, → Open.  │
                  └──────────────────────────────┘
```

**Why a circuit breaker matters:** without it, every request still tries Redis during an outage, paying the timeout cost (50ms × throughput). That latency cascades into your own SLO violation. Open the circuit and requests fail fast (no Redis call), apply the configured fallback (open/closed), continue serving.

Libraries: [Resilience4j](https://resilience4j.readme.io/), Netflix Hystrix (deprecated but still widely deployed), or write a small one — it's ~50 lines.

## Fallback strategies (in order of sophistication)

### 1. Static fail-open/closed
Just apply the policy. Simplest, ~99% of teams stop here.

### 2. In-process fallback limiter
When Redis is down, fall through to an **in-process** token bucket per (instance, key). This is per-instance — N instances means N× the limit — but it's better than fully open during a Redis outage.

```java
if (circuitBreaker.isOpen()) {
    return inProcessLimiter.allowRequest(userId);   // best-effort
}
return redisLimiter.allowRequest(userId);
```

### 3. Last-known-state cache
Keep a local snapshot of recent counts from Redis (e.g. updated every 100ms). When Redis fails, use the stale snapshot to make best-effort decisions. Stops abuse but lets through some over-quota traffic.

### 4. Asynchronous reconciliation
Track requests locally during the outage in a write-ahead log. Once Redis recovers, replay the deltas. Most teams don't go this far — abuse traffic during the outage is usually already through, and the bookkeeping cost is high.

## Monitoring and alerting

The non-negotiable metrics, with rough alert thresholds you should adjust to your traffic shape:

| Metric | Why | Alert when |
|---|---|---|
| `rate_limit.allowed` / `rate_limit.denied` | Volume and ratio. | `denied_ratio` spikes (something is over-quota) OR drops to 0 (limiter is broken — allowing everything). |
| `rate_limit.redis_latency_p99` | Is Redis healthy? | p99 > 10ms for sustained 5 min. |
| `rate_limit.redis_error_rate` | Are calls failing? | > 0.1% sustained, OR > 1% spike. |
| `rate_limit.fallback_invocations` | Are we degraded? | Any non-zero rate. |
| `rate_limit.top_hot_keys` | Hot-key surveillance. | One key > 1% of total volume. |
| `rate_limit.config_age` | Are rule updates propagating? | Cached config age > 5 min. |

The most underappreciated metric is the **denied ratio dropping to 0**. That's not "everyone is well-behaved suddenly"; that's "the limiter is broken and silently letting everything through." Alert on it.

## Common mistake

"We'll fail-open because availability matters." — Then the interviewer asks: "what about your signup endpoint? An attacker creates 1M accounts during a 10-minute Redis outage." Now you scramble to add "well, fail-closed for some endpoints." The strong answer states this upfront, with the reasoning, without prompting.

## Interview Tip

When the interviewer asks "what if Redis is down?", give the **three-part answer**:

1. **Detection** — "I'd set a 50ms timeout on Redis calls and use a circuit breaker (Resilience4j or similar) to stop hammering once error rate exceeds a threshold."
2. **Policy** — "Default to fail-open. Override to fail-closed for endpoints where unlimited bursts cause irreversible damage — signup, payment, password reset."
3. **Telemetry** — "Alert when fallback invocations are non-zero, when denied-ratio drops to 0 (limiter silently broken), and when Redis p99 latency degrades."

Three parts, three sentences. Then ask: "want me to dive into any of these?" That gives the interviewer a choice and signals you can go deeper.
