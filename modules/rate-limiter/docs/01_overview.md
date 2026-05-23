# 01 — Overview

## What is a rate limiter?

A rate limiter is a control-plane component that decides whether to **allow** or **reject** a request, based on how many similar requests have already been processed within a recent time window. The decision is made before the request reaches the business logic — usually at the edge (gateway), occasionally inside the service itself.

It's not about *protecting* a request from being slow. It's about *protecting the system* from being overwhelmed by callers — abusive or accidental.

## Why it's needed

Five real reasons, not "for security." Lumping them all under "abuse prevention" is a tell that someone hasn't actually run one.

1. **Capacity protection.** Even with autoscaling, your backend has a saturation point — DB connections, downstream API quotas, memory. A rate limiter caps the inflow so you fail predictably (429s) instead of unpredictably (cascading timeouts).
2. **Cost control.** A single misbehaving client making 10M API calls/day can blow your cloud bill or your SaaS provider's quota. Rate-limit them and the cost is bounded.
3. **Fairness.** Without limits, the loudest tenant takes all the capacity. Limits enforce per-tenant fairness so quiet users don't starve.
4. **Abuse mitigation.** Credential stuffing, scraping, brute force — these all rely on high request volume. A modest per-IP / per-account limit kills most of them.
5. **Monetisation.** Free tier = 100 req/day, paid tier = 100k req/day. The limiter is what makes the pricing model enforceable.

If you only mention #4 in an interview, the interviewer will assume you've never operated a real service.

## Real-world examples (publicly documented)

| Company | What's published | What we can say |
|---|---|---|
| **Stripe** | [2017 blog: "Scaling your API with rate limiters"](https://stripe.com/blog/rate-limiters) | Multiple limiter types per endpoint: a token-bucket "request rate limiter," a separate "concurrent-requests limiter," and a "load shedder." Redis-backed. |
| **GitHub** | [REST API docs: rate limiting](https://docs.github.com/en/rest/overview/resources-in-the-rest-api#rate-limiting) | 5000 req/hour for authenticated, 60/hour unauthenticated. Search API has its own 30 req/min limit. Exposes `X-RateLimit-Limit`, `-Remaining`, `-Reset`. |
| **AWS API Gateway** | [Throttling docs](https://docs.aws.amazon.com/apigateway/latest/developerguide/api-gateway-request-throttling.html) | Token-bucket per-account, per-API, per-stage. Default burst=5000, rate=10000/s. Returns 429 with `Retry-After`. |
| **Cloudflare** | [Engineering blog: counting requests with sliding window](https://blog.cloudflare.com/counting-things-a-lot-of-different-things/) | Documented their **sliding-window-counter** algorithm — the de-facto reference for the approximation we discuss in [03_algorithms.md](03_algorithms.md). |
| **Twitter/X** | Public API docs | Per-endpoint windows (15-minute), per-user and per-app tiers. Standard 429 + `Retry-After`. |

Claims marked "publicly documented" come from the linked sources. Specific internal implementations beyond these are not public and I won't fabricate them.

## Types of rate limiting (the "what dimension are we limiting on?")

These are not mutually exclusive — a real system stacks several.

```
                ┌─────────────────────────────────────┐
   Request ───► │   Limiter stack (any/all may apply) │ ───► Backend
                └─────────────────────────────────────┘
                  ▲      ▲       ▲        ▲       ▲
                  │      │       │        │       │
              Per-IP  Per-user  Per-API  Per-EP  Global
```

- **Per-IP** — cheap, no auth needed. Easy to bypass (rotating proxies, NAT). Blunt: kills shared offices.
- **Per-user / per-account** — requires authentication. The most useful dimension for SaaS APIs.
- **Per-API-key / per-app** — for B2B APIs. Lets you tier customers by plan.
- **Per-endpoint** — finer-grained, e.g. "5 password resets per hour even within your 1000/hour overall."
- **Global** — the safety net. "No more than 100k req/s to this backend, full stop." Prevents one misconfigured tenant from blowing capacity.
- **Per-region / per-zone** — for multi-region. See [10_advanced_topics.md](10_advanced_topics.md#global-vs-regional).

**Common mistake:** picking only one dimension. The right answer in interviews is usually "stack of limiters, evaluated in order, deny on first failure." Each layer addresses a different threat.

## Where this fits in the rest of the doc set

| Topic | Read next |
|---|---|
| Algorithm internals | [03_algorithms.md](03_algorithms.md) |
| Working Java reference impls | [04_algorithms_code.md](04_algorithms_code.md) |
| Distributed/Redis design | [06_distributed_design.md](06_distributed_design.md) |
| HTTP shape and headers | [08_api_design.md](08_api_design.md) |
| How to handle this in interview | [11_interview_guide.md](11_interview_guide.md) |

## Interview Tip

If asked "what is a rate limiter?", do **not** start with the algorithms. Start with **what it protects and what dimension it limits on** (the items above). The algorithms are an implementation detail that come later in the interview — leading with them telegraphs that you've memorized HLD blogs but haven't reasoned about the problem.

Strong opening sentence:
> "A rate limiter is an admission-control component that bounds inflow per a chosen dimension — typically per-user, per-IP, per-endpoint, or some combination — to protect downstream capacity, enforce fairness, and bound cost. The interesting engineering decisions are: which dimensions, what algorithm per dimension, and where in the request path it runs."
