# 05 — High-Level Design

## Where does the rate limiter run?

Four placements, each with different trade-offs. The choice is rarely "one of these" — production systems usually stack two of them.

```
       Client ──► CDN/Edge ──► API Gateway ──► Service Mesh ──► Service ──► DB
       ──(A)──    ──(B)──     ──(C)──         ──(D)──          ──(E)──
```

### (A) Client-side
*"Don't even leave the browser/app if we know we'd be limited."*

| Pros | Cons |
|---|---|
| Zero server cost for denied requests. | Untrusted — easy to disable. Cannot enforce. |
| Better UX (instant feedback, no round-trip). | Per-client only, can't enforce per-user across devices. |

**Reality:** useful as an **advisory** layer (a hint to the SDK to back off), never as enforcement. Most SDKs implement client-side token bucket for retry budgeting (AWS SDK, GCP SDK).

### (B) CDN / Edge (Cloudflare, Fastly, CloudFront)
*"Drop the request before it crosses the public/private boundary."*

| Pros | Cons |
|---|---|
| Closest to attacker — DDoS mitigation lives here. | Limited rule expressiveness — usually per-IP, per-ASN, per-path. No app-level identity. |
| Free or near-free at edge providers' scale. | Coarse-grained — can't easily do "5 password resets per user" because edge has no user identity. |

**Reality:** mandatory for any service exposed to the public Internet. Handles the volumetric/abuse layer. **Does NOT** replace app-level rate limiting.

### (C) API Gateway *(usually the right primary)*
*"After authentication, before the service."*

| Pros | Cons |
|---|---|
| Has user identity (post-auth) — can do per-user, per-tier, per-endpoint. | Adds one hop. |
| Centralized config — change a rule without redeploying services. | Becomes a SPOF if not redundant. |
| Standard place to attach 429 responses, headers, observability. | Cannot rate-limit inter-service traffic (those calls bypass it). |

**Reality:** **the default answer in an interview.** Justify it with "user identity is available, rules are centralized, and 429 shape is consistent across endpoints."

### (D) Service Mesh / Sidecar (Envoy, Linkerd)
*"At the network layer, between every service."*

| Pros | Cons |
|---|---|
| Handles inter-service rate limiting (where the gateway can't reach). | Operationally heavier (service mesh adoption). |
| Decentralised — no SPOF. | Rule propagation across mesh is non-trivial. |
| Envoy has a built-in rate-limit filter ([global rate limit service spec](https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_filters/rate_limit_filter)). | Adds latency per hop (small but real). |

**Reality:** the right place for service-to-service quotas in microservice architectures. Often used **in addition to** an API gateway, not instead.

### (E) In-process (library inside the service)
*"Just import a rate-limit library and call it before processing."*

| Pros | Cons |
|---|---|
| Lowest latency — no network call. | Per-instance state — wrong unless you also push to shared store. |
| Easy to reason about. | Each service team must wire it up consistently. |
| Useful as a *last-line* limiter inside the service. | Doesn't help if the service itself is the abuser. |

**Reality:** good for protecting downstream calls (database, external APIs) from a runaway service. Bad as the primary user-facing limiter.

---

## Why API Gateway is the preferred *primary* spot

```
   ┌─────────┐   ┌────────────┐   ┌─────────────┐   ┌──────────┐
   │ Client  │──►│  CDN/WAF   │──►│ API Gateway │──►│ Service  │
   └─────────┘   └────────────┘   └─────┬───────┘   └──────────┘
                  per-IP, DDoS     │   per-user,
                                   │   per-endpoint,
                                   ▼   per-tier
                            ┌──────────────┐
                            │  Limiter     │◄── Redis (counters)
                            │  (sidecar or │◄── Config service (rules)
                            │   filter)    │
                            └──────────────┘
```

1. **Has user identity.** Auth runs here (or just before). Without identity you're stuck with per-IP limiting, which is blunt and easy to evade.
2. **Single place for rules.** Operations team updates one config, all endpoints behave consistently.
3. **Standard 429 shape.** Headers, body, retry-after — all formatted once. Backends don't reinvent it per endpoint.
4. **Observability.** Allow/deny counts, top abusers, distribution by endpoint — all in one place.

**When NOT API gateway:**
- **Service-to-service** internal traffic — gateway is for north-south, not east-west. Use service mesh or in-process.
- **Per-resource** limits ("max 100 file uploads per hour per user *with this file size*") — the gateway typically doesn't have request-body context. Push to the service.
- **Workflows that fan out internally** — limit at the entry point, not at every step.

---

## High-level architecture (target design)

```
   ┌───────────┐
   │  Client   │
   └─────┬─────┘
         │ 1. Request
         ▼
   ┌────────────┐
   │  CDN/WAF   │  ── (A) per-IP volumetric, DDoS shield
   └─────┬──────┘
         │
         ▼
   ┌──────────────────────────────────────────┐
   │           API Gateway                    │
   │   ┌──────────────────────────────────┐   │
   │   │  Auth filter                     │   │ ── (B) attach userId, tier
   │   └────────────┬─────────────────────┘   │
   │                ▼                         │
   │   ┌──────────────────────────────────┐   │
   │   │  Rate-limit filter               │   │
   │   │  - look up rule for (user, ep)   │◄──┼──── Config service
   │   │  - call HybridRateLimiter        │   │     (rule cache, 60s TTL)
   │   │  - return 429 if denied          │   │
   │   └────────────┬─────────────────────┘   │
   │                │                         │
   └────────────────┼─────────────────────────┘
                    │
                    ▼
                ┌────────────────┐
                │  Redis cluster │  ── (C) shared counter / sorted-set state
                │  (3+ shards)   │       Lua scripts for atomic check-and-set
                └────────┬───────┘
                         │
                    ┌────▼───────┐
                    │  Backend   │ ── (D) optional in-process limiter
                    │  Service   │       for DB / downstream calls
                    └────────────┘
```

The four limiters in the diagram are **layered**, not alternatives:
- **A** absorbs the abusive volume before it costs you anything.
- **B** attaches identity so **C** can be per-user.
- **C** is the main thing — does the work.
- **D** protects internal resources from runaway internal callers.

## Request flow (the 429 path)

Step by step, what happens when a user hits a rate-limited endpoint:

```
 1. Client → CDN
    └─► passes (under volumetric limit)

 2. CDN → API Gateway
    └─► passes (no DDoS pattern)

 3. Gateway:Auth
    └─► verifies token, attaches { userId, tier="free" } to request context

 4. Gateway:RateLimitFilter
    ├─► look up rule for (tier="free", endpoint="/orders")
    │     └─► hit local cache (60s TTL) → { limit: 100/min, algorithm: token_bucket }
    ├─► call rateLimiter.allowRequest("user:123:/orders")
    │     ├─► HybridRateLimiter checks local deny-cache → miss
    │     ├─► HybridRateLimiter calls RedisAtomicRateLimiter
    │     │     └─► Jedis.eval(Lua script, ["rl:/orders:user:123"], [now, win, lim])
    │     │           └─► Redis: ZREMRANGEBYSCORE / ZCARD / ZADD / PEXPIRE atomically
    │     │           └─► returns 0 (denied — over limit)
    │     └─► HybridRateLimiter caches "deny until t+retryAfter" locally
    └─► returns false (denied)

 5. Gateway:RateLimitFilter constructs 429 response:
    ├─► status: 429 Too Many Requests
    ├─► headers: X-RateLimit-Limit, -Remaining=0, -Reset, Retry-After
    └─► body: { error: "rate_limited", ... }

 6. Gateway → Client
    └─► 429 returned. Backend service never invoked.
```

The **happy path** (200) is identical through step 4, except `allowRequest` returns true and the request proceeds to the backend. The rate-limit headers are still attached to the 200 response so the client knows their remaining budget.

## Common mistake

Drawing this architecture without showing **where the rules live**. Many candidates draw a perfect request path but skip "how does the limiter know that user X is on the paid tier?" The rule storage and lookup is a real subsystem — see [09_rule_storage.md](09_rule_storage.md). Forgetting it earns you the "what about dynamic config?" follow-up that derails the rest of the interview.

## Interview Tip

Sketch the **four-tier diagram** (CDN / Gateway / Mesh-or-Service / In-process) and **explicitly say** "the primary limiter for this design will be at the API gateway, with [reason: identity available, central config]. I'd also put a coarse limiter at the CDN for DDoS and an in-process limiter inside the service to protect the DB."

That's a complete answer in three sentences. Compare to candidates who say "I'd use Redis" — that's the *storage*, not the *placement*. Interviewers grading SDE3-level expect you to distinguish the two.
