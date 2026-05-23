# 12 — Learning Roadmap

What to study in what order. Tuned for someone who already knows backend basics (HTTP, REST, threads, databases) and is preparing for SDE2/SDE3 system-design interviews.

## Phase 1 — Must know (do this first)

Goal: handle the standard interview question end-to-end without prep notes.

1. **[03_algorithms.md](03_algorithms.md) — the 5 algorithms.** Be able to draw each one, write the pseudocode from memory, and state the time/space complexity. Around 4–6 hours.
2. **[04_algorithms_code.md](04_algorithms_code.md) + the Java source.** Read each implementation. Pay attention to **why each lock/atomic is where it is**. Around 3–4 hours.
3. **[02_requirements.md](02_requirements.md) + [11_interview_guide.md](11_interview_guide.md).** Memorise the clarifying-question list and the interview arc. Around 2 hours.
4. **The atomicity story** (in [04_algorithms_code.md](04_algorithms_code.md) and [06_distributed_design.md](06_distributed_design.md)). You will be asked about it. Be able to walk through "read-then-write race → INCR+EXPIRE race → Lua." Around 1–2 hours.

By the end of Phase 1 you can describe a rate-limiter at the API gateway, pick an algorithm with reasoning, explain Redis-based shared state, and answer "what about atomicity?"

## Phase 2 — Should know (interview differentiators)

5. **[06_distributed_design.md](06_distributed_design.md) — distributed concerns.** Hot keys, fair-share local + borrow, multi-region patterns. The hot-key story is asked in ~50% of interviews. Around 4 hours.
6. **[07_failure_handling.md](07_failure_handling.md) — failure modes.** Fail-open vs fail-closed per endpoint. Circuit breaker integration. Around 2 hours.
7. **[09_rule_storage.md](09_rule_storage.md) — rule layer.** The DB → config service → cache pattern. Multi-tenancy override hierarchy. Around 2 hours.
8. **[08_api_design.md](08_api_design.md) — HTTP surface.** Status codes, headers, body, client-side patterns. Around 1 hour.

Phase 2 is what gets you past "you understand rate limiters" to "you've operated rate limiters." That's the SDE2 → SDE3 gap.

## Phase 3 — Nice to know (signals depth)

9. **[10_advanced_topics.md](10_advanced_topics.md) — the corners.** Cost-based limiting, adaptive rate limiting, distributed semaphore vs rate limiter, throttling-vs-rate-limiting distinction. Around 2–3 hours.
10. **Real Redis at the keyboard.** Spin up Redis locally, play with `INCR` / `EXPIRE` / `ZADD` / `EVAL` / `EVALSHA`. Reproduce the INCR-EXPIRE race by killing the client between calls. Around 2 hours of hands-on.
11. **Lua scripting basics.** Write the sliding-window-counter script from scratch. Understand `KEYS[]` vs `ARGV[]` and why mixing them up will break cluster routing. Around 1–2 hours.

## Phase 4 — Read for depth (when you want SDE3-level mastery)

External resources that will sharpen the answers above. Verified-real links — none fabricated; if a link rots, search the title.

### Papers / posts

- **Stripe — "Scaling your API with rate limiters"** (Paul Tarjan, 2017). [https://stripe.com/blog/rate-limiters](https://stripe.com/blog/rate-limiters). Describes their multi-limiter architecture, Redis backing, and the rationale for separate "request rate" and "concurrent request" limiters.
- **Cloudflare — "How we built rate limiting capable of scaling to millions of domains"** (2017). [https://blog.cloudflare.com/counting-things-a-lot-of-different-things/](https://blog.cloudflare.com/counting-things-a-lot-of-different-things/). The sliding-window-counter approximation with measured error rates.
- **AWS Architecture Blog — "Exponential Backoff and Jitter"** (Marc Brooker). [https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/). Client-side companion to server-side rate limiting.
- **draft-ietf-httpapi-ratelimit-headers** — the IETF effort to standardise the `RateLimit-*` headers. Status as of writing: draft. Worth reading to see where the headers are going.

### Documentation (skim, don't read cover-to-cover)

- **Redis command reference** for the key commands: `INCR`, `EXPIRE`, `EVAL`, `EVALSHA`, `ZADD`, `ZREMRANGEBYSCORE`, `ZCARD`, `PEXPIRE`. [https://redis.io/commands/](https://redis.io/commands/).
- **Redis Lua scripting docs.** [https://redis.io/docs/latest/develop/interact/programmability/eval-intro/](https://redis.io/docs/latest/develop/interact/programmability/eval-intro/).
- **Jedis client docs** — the Java client used in this module. [https://github.com/redis/jedis](https://github.com/redis/jedis).
- **Envoy global rate limit service spec.** [https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/rate_limit_filter](https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/rate_limit_filter). The de-facto gateway-side reference.
- **GitHub API rate-limiting docs.** [https://docs.github.com/en/rest/overview/resources-in-the-rest-api#rate-limiting](https://docs.github.com/en/rest/overview/resources-in-the-rest-api#rate-limiting). Concrete example of the headers in production.

### Open-source projects to read (in order of usefulness)

1. **[bucket4j](https://github.com/bucket4j/bucket4j)** — Java token-bucket library with in-memory and distributed (Hazelcast/Redis/Ignite) backends. Read `TokenBucket` and `BucketState`. Their distributed sync is more sophisticated than the toy implementations here.
2. **[Resilience4j](https://github.com/resilience4j/resilience4j)** — circuit breaker, rate limiter, retry. The `RateLimiter` interface is similar to ours; their `AtomicRateLimiter` is a good real-world implementation. Bonus: the circuit-breaker integration patterns map directly onto [07_failure_handling.md](07_failure_handling.md).
3. **[Envoy rate limit service](https://github.com/envoyproxy/ratelimit)** — Go implementation of the Envoy gateway-side limiter. Read the `service/ratelimit` package. Shows how to expose a gRPC API for "limit me this descriptor."
4. **[Kong](https://github.com/Kong/kong)** — API gateway with rate-limit plugins. Look at the `rate-limiting` and `rate-limiting-advanced` plugins for Lua-script-based implementations.
5. **[Nginx limit_req module source](https://github.com/nginx/nginx/tree/master/src/http/modules)** — `ngx_http_limit_req_module.c`. The classic leaky-bucket reference, in plain C. Read for the algorithm, not the C.

The first two will teach you the most for the time invested.

## Practice problems

Variations to design or implement that exercise different parts of the space:

| Problem | What it forces you to think about |
|---|---|
| **Per-user + per-IP simultaneously** | Stacked limiters, evaluation order. |
| **Tiered limits with custom enterprise overrides** | Rule lookup hierarchy. |
| **"Burst then steady" — 500 in 10s OR 100/min sustained** | Two-tier token bucket. |
| **Quota per cost-unit instead of per request** | Cost-based rate limiting. |
| **Limit reset at user's local midnight** | Time-zone-aware windows. Trickier than it sounds. |
| **Refund quota on retryable failures** | Decrement semantics on 5xx. Race conditions on the refund. |
| **Limit applies to read-replica fanout** | Counter shared across N database reads from one request. |
| **Multi-region global limit with < 100ms cross-region RTT** | Pattern B home-region; latency budget. |
| **Adaptive: lower the limit when downstream p99 latency is high** | Feedback loop. Stability concerns. |
| **A new flag: "soft limit"  — allow but log warning** | Soft vs hard. Billing implications. |

If you can sketch a complete design (algorithm + storage + atomicity + failure + API + rules) for any 5 of these, you're at strong SDE3 level for this problem class.

## Common mistake

Studying breadth at the expense of depth. Knowing 12 algorithms shallowly is worse than knowing 5 deeply. Interviewers test depth — they will follow up on one algorithm until you run out of detail or hit a "I'd need to check." That's the signal of where your real boundary is. **Pick depth.**

## Interview Tip (for the roadmap itself)

When asked "how do you stay current on this stuff?" — name **one or two specific resources** from the list above. "I follow the Cloudflare engineering blog and read Resilience4j's source when I want to see real implementations" is a much stronger answer than "I read blogs."

Specificity signals you actually do what you claim.
