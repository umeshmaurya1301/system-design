package org.designlab.ratelimiter.model;

import java.util.Objects;

/**
 * Configuration of a rate-limiting rule.
 *
 * <p>Why one class for all algorithms (instead of per-algo subclasses):
 * keeps the demo small and lets a single {@link RateLimiter} signature
 * accept any rule. The trade-off: some fields are unused per algorithm
 * (e.g. {@code refillRatePerSecond} is meaningless for fixed-window).
 * In production code you'd either (a) use a sealed hierarchy
 * {@code FixedWindowRule | SlidingWindowRule | TokenBucketRule} or
 * (b) keep this flat form and validate per-impl.
 *
 * <p>Field summary:
 * <ul>
 *   <li>{@code key} — logical namespace ("api:create_order", "ip:global", ...).
 *       Combined with the per-request userId/IP to form the storage key.</li>
 *   <li>{@code limit} — permits per window (window-based algos) or
 *       bucket capacity (token/leaky bucket).</li>
 *   <li>{@code windowMillis} — window size for fixed/sliding window. Ignored
 *       by bucket algorithms.</li>
 *   <li>{@code refillRatePerSecond} — token-bucket refill rate. Ignored by
 *       window-based algorithms and leaky bucket (which uses leakRatePerSecond).</li>
 *   <li>{@code leakRatePerSecond} — leaky-bucket drain rate.</li>
 * </ul>
 *
 * <p>This class is immutable — every implementation reads the rule on the hot
 * path, so making it thread-safe by construction avoids a class of races.
 */
public final class RateLimitRule {

    private final String key;
    private final long limit;
    private final long windowMillis;
    private final double refillRatePerSecond;
    private final double leakRatePerSecond;

    private RateLimitRule(Builder b) {
        this.key = Objects.requireNonNull(b.key, "key");
        this.limit = b.limit;
        this.windowMillis = b.windowMillis;
        this.refillRatePerSecond = b.refillRatePerSecond;
        this.leakRatePerSecond = b.leakRatePerSecond;
    }

    public String key() { return key; }
    public long limit() { return limit; }
    public long windowMillis() { return windowMillis; }
    public double refillRatePerSecond() { return refillRatePerSecond; }
    public double leakRatePerSecond() { return leakRatePerSecond; }

    public static Builder builder() { return new Builder(); }

    /**
     * Builder over a public constructor so missing fields fail fast at build()
     * rather than producing a half-configured rule that breaks at request time.
     */
    public static final class Builder {
        private String key;
        private long limit;
        private long windowMillis;
        private double refillRatePerSecond;
        private double leakRatePerSecond;

        public Builder key(String key) { this.key = key; return this; }
        public Builder limit(long limit) { this.limit = limit; return this; }
        public Builder windowMillis(long w) { this.windowMillis = w; return this; }
        public Builder refillRatePerSecond(double r) { this.refillRatePerSecond = r; return this; }
        public Builder leakRatePerSecond(double r) { this.leakRatePerSecond = r; return this; }

        public RateLimitRule build() {
            if (limit <= 0) {
                throw new IllegalArgumentException("limit must be > 0");
            }
            return new RateLimitRule(this);
        }
    }
}
