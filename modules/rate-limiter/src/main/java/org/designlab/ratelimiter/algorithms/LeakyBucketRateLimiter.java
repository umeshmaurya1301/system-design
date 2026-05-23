package org.designlab.ratelimiter.algorithms;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.concurrent.ConcurrentHashMap;

/**
 * <h2>Leaky Bucket (as a meter)</h2>
 *
 * <p>Imagine a bucket of capacity {@code C} (= {@code rule.limit()}) with a
 * hole at the bottom that "leaks" at {@code L} units/second
 * ({@code rule.leakRatePerSecond()}). Each request adds 1 unit of water.
 * If the bucket would overflow, the request is denied.
 *
 * <p><b>Mechanics:</b>
 * <pre>
 *   elapsed = now - lastLeakMillis
 *   level = max(0, level - elapsed * L / 1000)
 *   lastLeakMillis = now
 *   if level + 1 &lt;= capacity: level += 1; allow
 *   else: deny
 * </pre>
 *
 * <p><b>Two common variants — make sure you know which you mean:</b>
 * <ol>
 *   <li><em>Leaky bucket as a meter</em> (this implementation): denies on
 *       overflow. Used as a rate-limit.</li>
 *   <li><em>Leaky bucket as a queue</em>: rejected requests are queued and
 *       drained at the leak rate. Smooths output to a constant rate. Used
 *       when downstream cannot handle bursts at all.</li>
 * </ol>
 *
 * <p><b>vs Token Bucket:</b> structurally these are duals — token bucket
 * tracks how full the "credit" account is; leaky bucket tracks how full the
 * "debt" account is. The big behavioral difference: token bucket allows
 * bursts up to capacity (great for human-driven APIs); leaky-bucket-as-queue
 * forces a smooth output rate (great when downstream is fragile). The meter
 * variant here behaves more like token bucket — both allow bursts up to C.
 *
 * <p><b>When to choose this over token bucket:</b> rarely, unless you
 * specifically want the queue/smoothing variant. For the meter variant,
 * token bucket is usually preferred because "tokens" map more cleanly to
 * Retry-After ("come back when there's at least 1 token") than "level" does.
 *
 * <p><b>Memory:</b> O(1) per key.
 */
public class LeakyBucketRateLimiter implements RateLimiter {

    private final RateLimitRule rule;
    private final ConcurrentHashMap<String, BucketState> buckets = new ConcurrentHashMap<>();

    public LeakyBucketRateLimiter(RateLimitRule rule) {
        this.rule = rule;
    }

    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();

        boolean[] allowed = new boolean[1];
        buckets.compute(userId, (k, prev) -> {
            BucketState s = (prev == null) ? new BucketState(0.0, now) : prev;

            // Lazy "leak": same trick as Token Bucket's lazy refill — compute
            // the level drop based on wall-clock elapsed, no background thread.
            double elapsedSec = (now - s.lastLeakMillis) / 1000.0;
            double leaked = elapsedSec * rule.leakRatePerSecond();
            double newLevel = Math.max(0.0, s.level - leaked);

            if (newLevel + 1.0 <= rule.limit()) {
                allowed[0] = true;
                return new BucketState(newLevel + 1.0, now);
            }
            allowed[0] = false;
            return new BucketState(newLevel, now);
        });
        return allowed[0];
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        BucketState s = buckets.get(userId);
        double level = (s == null) ? 0.0 : Math.max(0.0,
                s.level - ((now - s.lastLeakMillis) / 1000.0) * rule.leakRatePerSecond());

        long remaining = (long) Math.max(0, rule.limit() - Math.ceil(level));
        if (level + 1.0 > rule.limit()) {
            // Time until 1 unit drains away (= 1 / leakRatePerSecond seconds).
            long retryAfterMs = (long) Math.ceil(1000.0 / rule.leakRatePerSecond());
            return RateLimitResult.deny(rule.limit(), retryAfterMs, now + retryAfterMs);
        }
        return RateLimitResult.allow(rule.limit(), remaining, now);
    }

    /** Holder for atomic (level, lastLeakMillis) updates. */
    private static final class BucketState {
        final double level;
        final long lastLeakMillis;
        BucketState(double level, long lastLeakMillis) {
            this.level = level;
            this.lastLeakMillis = lastLeakMillis;
        }
    }
}
