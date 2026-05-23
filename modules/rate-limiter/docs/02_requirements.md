# 02 — Requirements (Interview-Style Clarification)

The single biggest failure mode in this interview is jumping to algorithms before clarifying the problem. The right move is to spend the first 5 minutes pinning down requirements — both functional and non-functional. An interviewer who lets you skip this step is testing whether you remember to do it anyway.

## Questions to ask (and why each matters)

Pick a few — don't fire all of them. Each question changes the design.

### Scope of limiting (what are we limiting?)

1. **What's the limit key?** Per-user, per-IP, per-API-key, per-tenant, per-endpoint, or some composite?  
   *Why it matters:* per-IP is keyless (no auth needed) but blunt. Per-user requires the request to be authenticated by the time it hits the limiter.
2. **Is the limit uniform or tiered?** "100 req/min for everyone" vs "100 for free, 10k for paid, custom for enterprise."  
   *Why it matters:* tiered needs a rule-lookup step — see [09_rule_storage.md](09_rule_storage.md).
3. **One limit per endpoint, or one limit across all endpoints per user?** Or both?  
   *Why it matters:* stacked limiters are a common production answer; if the interviewer expects only one, picking the wrong scope wastes time.

### Behaviour on hit

4. **Should denied requests be rejected (HTTP 429) or queued for later?**  
   *Why it matters:* queueing is leaky-bucket-as-queue territory. Rejection is the default and is what 99% of services do.
5. **Are bursts allowed?** "100 req/min" — does that mean exactly 100 per any 60-second window, or can a client burst 100 in 1 second and then wait?  
   *Why it matters:* token bucket allows bursts up to capacity; sliding-window-log does not. Different algorithms.
6. **What should the response carry?** Just the 429, or also `X-RateLimit-Remaining`, `Retry-After`, etc?  
   *Why it matters:* not free — computing "exact retry-after" is more work than "you're blocked." See [08_api_design.md](08_api_design.md).

### System scale & SLO

7. **How many requests per second at peak?**  
   *Why it matters:* informs whether single-instance is enough, whether you can afford a Redis call per request, whether you need local caching.
8. **How many active rate-limit keys at peak?**  
   *Why it matters:* dictates memory pressure. 10M concurrent users × sliding-window-log × limit=1000 = 80GB+ of state. See [03_algorithms.md](03_algorithms.md).
9. **What's the latency budget for the limiter itself?**  
   *Why it matters:* if the budget is < 1ms p99, a Redis call (typically 0.5–2ms) eats it. You need local caching or in-process limiting. If 5ms is fine, Redis-only is simpler.
10. **What's the accuracy tolerance?** "Exactly 100" or "approximately 100, ±5%"?  
    *Why it matters:* drives sliding-window-log (exact) vs sliding-window-counter (approximate but ~100× cheaper).

### Operational concerns

11. **What happens if the rate-limit store (Redis) is down?**  
    *Why it matters:* see [07_failure_handling.md](07_failure_handling.md). Fail-open vs fail-closed is a real design choice with consequences.
12. **Are rules dynamic?** Can ops change "free tier = 100/min" without a deploy?  
    *Why it matters:* rule storage and propagation. Static config = simple but slow to change. Dynamic config = needs a propagation mechanism.
13. **Multi-region?** Are limits global across regions or per-region?  
    *Why it matters:* global = expensive (cross-region Redis or a coordination service). Per-region = simpler but allows 3× capacity if you have 3 regions.

## Functional requirements (typical defaults)

If the interviewer says "use reasonable defaults," state these explicitly so you can move on:

- Rate-limit by **(userId, endpoint)** composite key. Fall back to per-IP for unauthenticated.
- Two tiers: **free (100 req/min)** and **paid (10000 req/min)**. Rule lookup at request time.
- Return **HTTP 429** with `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, and `Retry-After` headers.
- Allow modest **bursts** — choose **token bucket** by default.
- Rules stored in **config service** (e.g. Etcd, Zookeeper, a DB) with **local cache** + **TTL-based refresh** (60s).

## Non-functional requirements (typical defaults)

| Requirement | Reasonable target | Why |
|---|---|---|
| **Throughput** | Match downstream service throughput (e.g. 100k req/s) | The limiter should never be the bottleneck. |
| **Latency added by limiter** | p99 ≤ 5ms with Redis, ≤ 1ms with hybrid local cache | Anything more and engineers will bypass it. |
| **Accuracy** | ±5% (sliding-window-counter) by default, exact (sliding-window-log) for security-critical endpoints | Approximation buys 100× memory savings. |
| **Availability** | ≥ 99.95% (one nine more than the protected service) | If the limiter is less available than your service, it's a SPOF. |
| **Fail mode on limiter failure** | Fail-open by default, fail-closed for spend-protection endpoints (payments, signups) | Default to "user experience over abuse prevention" unless cost/security mandates the opposite. |

## Sample assumptions to state upfront (interview script)

If the interviewer is hands-off, state these out loud and write them on the whiteboard:

```
ASSUMPTIONS
───────────
• Scale:       100k req/s peak, 10M monthly active limit-keys.
• Latency:     p99 ≤ 5ms added by limiter.
• Scope:       per (user, endpoint) for authenticated; per IP for anon.
• Algorithm:   token bucket (allows bursts), sliding-window-counter
               where exactness matters.
• Storage:     Redis cluster (3 shards), with local in-process cache.
• Failure:     fail-OPEN (allow request) when Redis is unavailable;
               fail-CLOSED for /signup and /payment endpoints.
• Rules:       loaded from config service, cached locally with 60s TTL.
• Distribution: API-gateway-side limiter (not per-service).
```

Stating these explicitly shows the interviewer you've done this before. Don't read it from a sheet — derive it from the answers to the clarifying questions above.

## Common mistake

Saying "let's assume some scale" without saying the numbers. Numbers drive every downstream decision: 1k req/s vs 100k req/s changes which algorithm is viable, whether you can afford a Redis round-trip, whether local caching is necessary. Stating numbers — even rough ones — is what separates SDE2-level answers from juniors who just describe algorithms abstractly.

## Interview Tip

After clarifying, **summarise back to the interviewer in 30 seconds**. Something like:
> "So we're building a token-bucket limiter, per (user, endpoint), 100/min free and 10k/min paid, 100k req/s peak, fail-open on Redis failure. p99 ≤ 5ms. Limiter sits at the API gateway. Did I get that right?"

This forces them to confirm or correct before you spend the next 30 minutes designing for the wrong target. It also demonstrates the senior skill of "lock alignment before committing."
