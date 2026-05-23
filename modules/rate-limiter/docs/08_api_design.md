# 08 — API Design

What the rate limiter actually puts on the wire, and how clients should consume it. The HTTP surface seems trivial but has more subtlety than candidates expect.

## Status code: 429 Too Many Requests

[RFC 6585](https://datatracker.ietf.org/doc/html/rfc6585) defined `429 Too Many Requests` for exactly this purpose.

Common mistakes:
- Returning `503 Service Unavailable` — wrong. 503 means the *server is unavailable*, not "you're throttled." It tells clients to retry with broad backoff, which is fine, but it confuses monitoring (which can't distinguish actual outages from rate-limited traffic).
- Returning `403 Forbidden` — wrong. 403 means "credentials don't allow this action," which is a different problem. Clients won't know to retry.
- Returning `200 OK` with an error in the body — wrong. Breaks HTTP semantics. Clients (and CDNs, and observability tools) treat it as success.

**Always use 429.**

## Standard headers

There is no single RFC for these headers — they're community standard via the [draft IETF spec](https://datatracker.ietf.org/doc/html/draft-ietf-httpapi-ratelimit-headers). GitHub, Stripe, Twitter, and AWS all use the `X-RateLimit-*` form below; the IETF draft proposes `RateLimit-*` without the `X-` prefix. Use whatever your gateway/upstream consensus is — consistency matters more than choosing the "right" one.

| Header | Meaning | Example |
|---|---|---|
| `X-RateLimit-Limit` | Total permits in the window. | `100` |
| `X-RateLimit-Remaining` | Permits left after **this** request. | `42` |
| `X-RateLimit-Reset` | Unix epoch seconds when the window resets. | `1700000060` |
| `Retry-After` | Seconds to wait before retrying. Sent only on 429. | `30` |

**Two ways to express "Reset":**
- **Absolute** (`Unix epoch seconds`) — GitHub, Stripe, this code.
- **Relative** (`seconds-until-reset`) — some APIs.

Absolute is friendlier for clients across time zones and reduces local-clock-drift errors. Pick absolute unless you have a reason not to.

**Send these headers on every response, not just 429.** Clients use them to throttle themselves proactively. Only sending headers on 429 means clients learn their budget only after they've exceeded it.

## Response body (429)

```json
{
  "error": "rate_limited",
  "message": "Too many requests. Retry after 30s.",
  "retry_after_seconds": 30,
  "limit": 100,
  "scope": "user:123:/orders"
}
```

Best practices for the body:
- **Machine-readable error code** (`"rate_limited"`) — clients pattern-match on this. Don't make them parse English.
- **Human-readable message** — for logs and dashboards.
- **Repeat structured info from headers** — defensive: some HTTP clients drop or rename headers in proxies; having it in the body is a backup.
- **Scope** — useful for debugging. The client wants to know *which* limit they hit (per-IP? per-user? per-endpoint?) so they don't blindly retry against a different bucket.

**Don't include:** stack traces, internal IDs, request IDs that map to internal state. Standard 4xx body hygiene.

## Reference

The HTTP-shape logic lives in `src/main/java/org/designlab/ratelimiter/model/RateLimitResponse.java`. Read alongside this doc — the `from(RateLimitResult)` factory is the gateway-side adapter that turns a limiter decision into wire format.

Note in that file:
- Reset is divided by 1000 to convert millis → epoch seconds.
- `Retry-After` is `max(1, retryAfterMs / 1000)` — never below 1 second, even for sub-second retry hints. The header spec requires whole seconds.

## Client best practices

How a well-behaved client should consume rate-limit headers:

### 1. Read the headers, even on 200
```python
remaining = int(response.headers.get('X-RateLimit-Remaining', '999'))
if remaining < 5:
    # Pre-emptively slow down — don't wait for a 429
    time.sleep(0.5)
```

Self-throttling is what AWS SDK / GCP SDK do by default. It's nicer to the server *and* gives the client lower error rates.

### 2. On 429, respect `Retry-After`
```python
if response.status_code == 429:
    retry_after = int(response.headers.get('Retry-After', '1'))
    time.sleep(retry_after)
    # ... retry
```

**Not** "exponential backoff" if the server told you exactly when to retry. Honour the hint.

### 3. Exponential backoff with jitter (for cases without `Retry-After`)
If the server doesn't send `Retry-After` (or if you don't trust it — some misconfigured servers send 0):

```
attempt 1 → wait random(0, 1) sec
attempt 2 → wait random(0, 2) sec
attempt 3 → wait random(0, 4) sec
attempt 4 → wait random(0, 8) sec
... cap at 60s, give up at 6 attempts
```

**Jitter (the random component) is critical.** Without it, all retrying clients synchronise, the server gets a thundering-herd at each retry boundary, and you cause the very problem you're recovering from. AWS published the classic ["Exponential Backoff and Jitter" post](https://aws.amazon.com/blogs/architecture/exponential-backoff-and-jitter/) — worth reading.

### 4. Idempotency on retried writes
Retrying a `POST` is unsafe by default. If you're going to retry, the request must be idempotent:
- Read-only (`GET`, `HEAD`) — always safe.
- `PUT`, `DELETE` — idempotent by design.
- `POST` — **only** safe if you send an `Idempotency-Key` header that the server uses to deduplicate (Stripe popularised this pattern).

This isn't strictly a rate-limit concern, but it's the most common follow-up question.

### 5. Don't burn quota on health checks
Health checks and meta calls (`/version`, `/health`) should be on a separate, much higher (or no) limit. Otherwise a stuck client hammering its own health-check endpoint exhausts its quota and 429s its own real traffic.

## Common mistake

Returning `Retry-After: 0` (or omitting it on a 429). The client treats it as "try again now" and immediately retries → server returns 429 → loop. Always send `Retry-After >= 1`. If you genuinely don't know how long to wait, send a conservative `60`.

## Interview Tip

If asked "what does the limiter return to the client?", the **boring complete answer**:

> "HTTP 429 with `X-RateLimit-Limit`, `-Remaining`, `-Reset` headers, `Retry-After`, and a JSON body containing a machine-readable error code, a human message, and the scope of the limit. The headers go on **every response** including 200s so clients can self-throttle pre-emptively."

Then add the client side:

> "On the client side I'd expect well-behaved SDKs to read headers on success, exponential-backoff with jitter on failure, and honour `Retry-After` when present."

Both sides covered. Most candidates do only the server side and miss "headers on 200s." That's where SDE2 vs SDE3 separates.
