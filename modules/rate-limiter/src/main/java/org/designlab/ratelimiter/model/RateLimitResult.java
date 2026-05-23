package org.designlab.ratelimiter.model;

/**
 * Decision returned by a {@link RateLimiter}.
 *
 * <p>This is intentionally richer than the boolean from {@code allowRequest()} —
 * a caller building an HTTP 429 response needs to know:
 * <ul>
 *   <li>was this allowed?</li>
 *   <li>how many permits remain (for {@code X-RateLimit-Remaining})?</li>
 *   <li>when does the window reset (for {@code X-RateLimit-Reset})?</li>
 *   <li>how long until the next retry might succeed (for {@code Retry-After})?</li>
 * </ul>
 *
 * <p>Why this is immutable: same reason as {@link RateLimitRule} — read on the
 * hot path, often passed across threads (especially in async/reactive stacks).
 */
public final class RateLimitResult {

    private final boolean allowed;
    private final long limit;
    private final long remaining;
    private final long retryAfterMillis;
    private final long resetAtEpochMillis;

    public RateLimitResult(boolean allowed, long limit, long remaining,
                           long retryAfterMillis, long resetAtEpochMillis) {
        this.allowed = allowed;
        this.limit = limit;
        this.remaining = remaining;
        this.retryAfterMillis = retryAfterMillis;
        this.resetAtEpochMillis = resetAtEpochMillis;
    }

    public boolean allowed() { return allowed; }
    public long limit() { return limit; }
    public long remaining() { return remaining; }
    public long retryAfterMillis() { return retryAfterMillis; }
    public long resetAtEpochMillis() { return resetAtEpochMillis; }

    /**
     * Convenience factory for the "allowed" path.
     * Why: keeps call sites in algorithm code visually clean —
     * {@code return RateLimitResult.allow(rule.limit(), remaining, resetAt);}
     * is easier to read than the 5-arg constructor.
     */
    public static RateLimitResult allow(long limit, long remaining, long resetAtEpochMillis) {
        return new RateLimitResult(true, limit, remaining, 0L, resetAtEpochMillis);
    }

    /**
     * Convenience factory for the "denied" path.
     */
    public static RateLimitResult deny(long limit, long retryAfterMillis, long resetAtEpochMillis) {
        return new RateLimitResult(false, limit, 0L, retryAfterMillis, resetAtEpochMillis);
    }
}
