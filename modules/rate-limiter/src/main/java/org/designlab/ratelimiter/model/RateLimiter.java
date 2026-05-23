package org.designlab.ratelimiter.model;

/**
 * Common contract every rate-limiter implementation honours.
 *
 * <p>Why this interface exists:
 * the study module ships ~7 reference implementations (fixed-window, sliding-window-log,
 * sliding-window-counter, token-bucket, leaky-bucket, Redis-naive, Redis-atomic, hybrid).
 * Driving them through a single interface lets a reader swap implementations
 * without touching call sites and lets benchmarks compare apples to apples.
 *
 * <p>Naming note on {@code userId}:
 * the parameter is called {@code userId} per the study spec, but in practice
 * the "key" can be anything — IP address, API key, tenant ID, or a composite
 * like {@code "user:123:endpoint:/orders"}. Read {@code userId} as "limit key".
 *
 * <p>Why {@link #allowRequest(String)} returns just {@code boolean}:
 * the spec keeps the surface minimal for teaching. A production API would
 * return {@link RateLimitResult} directly so callers can populate headers
 * (X-RateLimit-Remaining, Retry-After) without a second call. {@link #getStatus(String)}
 * exists as the escape hatch for observability / response-building.
 */
public interface RateLimiter {

    /**
     * Atomically check-and-consume one permit for {@code userId}.
     *
     * @return {@code true} if the request is allowed (and a permit was consumed),
     *         {@code false} if the limit is exhausted.
     */
    boolean allowRequest(String userId);

    /**
     * Non-mutating snapshot of the limiter state for {@code userId}.
     * Useful for filling response headers without "spending" a permit.
     */
    RateLimitResult getStatus(String userId);
}
