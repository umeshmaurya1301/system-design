# 09 — Rule Storage

Algorithms enforce limits, but where do the limits themselves come from?

```
   "user:123 → tier=paid → /api/orders → 10000 req/min, token bucket"
       ▲                                       ▲
       └─ subject of the rule ─────────────────┘
       └─ rule payload (limit, window, algo) ──┘
```

This data has to live somewhere and be looked up on every request (or close to every request — see caching). For working code referencing rules see `src/main/java/org/designlab/ratelimiter/model/RateLimitRule.java`.

## What's actually in a rule?

```
RateLimitRule {
    key                 = "/api/orders"      // logical scope
    limit               = 10000              // permits per window OR capacity
    windowMillis        = 60_000             // for window-based algos
    refillRatePerSecond = 166.67             // for token bucket
    leakRatePerSecond   = 0                  // for leaky bucket
}
```

But that's just the payload. The **lookup key** for the rule is the interesting part. Usually it's:

```
(tier, endpoint, dimension)
       ↓
  e.g. (paid, /api/orders, per_user)
       → returns: 10000 req/min, token bucket, refill=166.67/s
```

Where `tier` comes from the user's account, `endpoint` from the request path, `dimension` is the policy (per-user, per-IP, per-key).

## Storage options

| Store | Latency | Update propagation | Survives store outage? |
|---|---|---|---|
| **Hardcoded config file (deploy-time)** | 0 (in memory) | minutes to hours (redeploy) | yes |
| **Database (SQL/NoSQL)** | 5–20ms | seconds | with cache |
| **Config service (Etcd, Consul, ZK)** | 1–5ms | seconds (with watches) | with cache |
| **Feature-flag service (LaunchDarkly etc.)** | 1–50ms | seconds | with cache |
| **CDN / KV at edge (Cloudflare KV, Lambda@Edge)** | ms | seconds | yes |

**The hot path must hit a local cache.** A network round-trip per rule lookup is unacceptable. Pick any of the above as the system-of-record, but always **layer a local in-process cache with TTL** (60s is a common default).

## Typical architecture

```
   ┌────────────────────────────┐
   │     Admin UI / API         │
   │     "set tier=paid =       │
   │      10000/min"            │
   └─────────────┬──────────────┘
                 │
                 ▼
   ┌────────────────────────────┐
   │   Rule DB (system of       │
   │   record, e.g. Postgres)   │
   └─────────────┬──────────────┘
                 │ Pub/Sub OR watch
                 ▼
   ┌────────────────────────────┐
   │   Config service (Etcd /   │
   │   Consul / Redis pub/sub)  │
   └─────────────┬──────────────┘
                 │ push / poll
                 ▼
   ┌────────────────────────────┐
   │    Gateway-local cache     │  ── hot path reads from here
   │    (60s TTL + invalidate)  │
   └────────────────────────────┘
```

Three layers because each does a different job:
- **DB** — durable, source of truth, audit log of changes.
- **Config service** — propagation. Pushes updates to all gateway instances within seconds.
- **Local cache** — hot path. Sub-microsecond reads.

## Rule update propagation strategies

| Strategy | Update latency | Complexity |
|---|---|---|
| **TTL-only refresh** | Up to TTL (60s) | Trivial. |
| **Watch / push** (Etcd watch, Consul blocking query, Redis pub/sub) | Seconds | Moderate. Each gateway holds an open connection to the config service. |
| **Polling + version stamp** | Polling interval (e.g. 5s) | Simple. Each poll asks "version > X?", returns either nothing or the full delta. |
| **Immediate via webhook** | < 1s | Fragile. Webhooks fail silently. Use as an *optimisation* on top of polling, never as the only mechanism. |

**Default:** polling + version stamp every 5–10s, plus TTL safety net. Watches/webhooks are an optimisation when seconds matter.

## Multi-tenancy: per-tier limits

The most common rule structure in SaaS:

```
   Tier      | /api/orders | /api/search | /api/admin
   ─────────────────────────────────────────────────
   free      | 100/min     | 500/min     | denied
   paid      | 10000/min   | 10000/min   | 100/min
   enterprise| custom      | custom      | custom
```

Implementation:
- **User → tier** lookup: from the auth token / JWT claim, or a small lookup table.
- **(tier, endpoint) → rule** lookup: from the cache described above.
- **Custom limits** (enterprise): overlay table `(userId, endpoint) → rule` that takes precedence over tier defaults.

```
   lookup_order:
     1. user-specific override  (e.g. enterprise customer)
     2. tier default            (free / paid)
     3. global default          (catch-all)
```

The order matters — overrides win. Otherwise an enterprise customer's negotiated 1M/min gets overridden by the paid-tier 10k/min default.

## Schema example (Postgres)

```sql
CREATE TABLE rate_limit_rule (
    id              BIGSERIAL PRIMARY KEY,
    scope           TEXT NOT NULL,           -- 'tier', 'user', 'global'
    scope_value     TEXT,                    -- 'paid', 'user:123', NULL
    endpoint_pattern TEXT NOT NULL,          -- '/api/orders' or '/api/*'
    dimension       TEXT NOT NULL,           -- 'per_user', 'per_ip', 'per_api_key'
    algorithm       TEXT NOT NULL,           -- 'token_bucket', 'sliding_window_counter'
    limit_value     BIGINT NOT NULL,
    window_millis   BIGINT,
    refill_rate     DOUBLE PRECISION,
    priority        INT NOT NULL DEFAULT 100, -- override order
    created_at      TIMESTAMP NOT NULL,
    updated_at      TIMESTAMP NOT NULL,
    UNIQUE (scope, scope_value, endpoint_pattern, dimension)
);

CREATE INDEX idx_rule_lookup ON rate_limit_rule (scope, scope_value, endpoint_pattern);
```

The schema **owns** the change history (via `updated_at` and an audit log table not shown). The config service and caches are derivations.

## Common mistake

Storing rules in the same Redis instance as the counters. Two problems:
1. **Failure coupling** — Redis down means BOTH "can't read rule" AND "can't read counter." If you fail-open without a rule, you have no idea what limit to apply.
2. **No durability** — counters are ephemeral by design (TTL'd). Rules are configuration that must survive restarts. Mixing them is a category error.

Keep rules in a system that can survive Redis being down. Postgres + local cache is the boring-and-correct answer.

## What about runtime rule updates being "atomic"?

If you change a rule from 100/min to 50/min while a window is in progress, what happens?

- Existing in-window state was sized for 100. A user at count=80 is now over the new limit of 50 → they get denied for the rest of the window. Mildly annoying for legitimate users.
- The opposite (raising the limit mid-window) just gives users more headroom — fine.

**Acceptable in practice.** Most systems don't try to gracefully "transition" rules. The window resets soon enough. If you really need to (e.g. raising a limit in response to an incident), invalidate the in-progress counter manually.

## Interview Tip

When asked "where do the rules live?", the strong answer has **three explicit components**:

> "Source of truth is a relational DB — Postgres in my mind — with an audit log of changes. Propagation is via a config service (Etcd or Consul) that gateways watch. Hot-path lookup hits a local in-process cache with TTL of about a minute, refreshed by both TTL expiry and config-service push."

Three layers, each motivated by a different concern (durability, propagation, latency). Then mention: "I'd keep this strictly separate from the counter store (Redis) so failures don't compound."

Bonus point if you mention the override hierarchy (user → tier → global) without being prompted — that shows you've thought about multi-tenancy beyond two tiers.
