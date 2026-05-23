package org.designlab.ratelimiter.algorithms;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.concurrent.ConcurrentHashMap;

/**
 * <h2>Token Bucket</h2>
 *
 * <p>Imagine a bucket of capacity {@code C} (= {@code rule.limit()}) that
 * refills at {@code R} tokens/second ({@code rule.refillRatePerSecond()}).
 * Each request consumes one token. If the bucket is empty, the request is
 * denied.
 *
 * <p><b>Mechanics (the key trick — we don't actually refill on a timer):</b>
 * we store {@code (tokens, lastRefillMillis)} and on every request we
 * lazily compute how many tokens have been added since {@code lastRefillMillis},
 * capped at the capacity. Then we try to spend one.
 *
 * <pre>
 *   elapsed = now - lastRefillMillis
 *   tokens = min(capacity, tokens + elapsed * R / 1000)
 *   lastRefillMillis = now
 *   if tokens &gt;= 1: tokens -= 1; allow
 *   else: deny
 * </pre>
 *
 * <p><b>Why it's loved:</b> natively supports <em>bursts</em>. A client that
 * was silent for a minute (with R=10/s, C=600) can fire 600 requests at once,
 * then is limited to 10/s afterwards. This matches how real users behave
 * (idle, then bursty).
 *
 * <p><b>vs Leaky Bucket:</b> token bucket allows bursts up to capacity; leaky
 * bucket smooths bursts into a steady output rate. Choose token bucket when
 * you want fairness over a window; leaky bucket when downstream needs a
 * constant arrival rate (e.g. an unscalable legacy API).
 *
 * <p><b>Memory:</b> O(1) per key — same as fixed window — but expresses richer
 * behavior. Almost always the right default unless you have a specific reason.
 *
 * <p><b>Used by:</b> AWS (their public docs describe API Gateway as token-bucket-based),
 * many cloud SDKs' client-side retry budgets.
 */
public class TokenBucketRateLimiter implements RateLimiter {

    private final RateLimitRule rule;
    private final ConcurrentHashMap<String, BucketState> buckets = new ConcurrentHashMap<>();

    public TokenBucketRateLimiter(RateLimitRule rule) {
        this.rule = rule;
    }

    /**
     * WRONG approach (a classic interview footgun):
     * <pre>
     *   // Use a ScheduledExecutorService to refill all buckets every 100ms
     *   scheduler.scheduleAtFixedRate(this::refillAllBuckets, 0, 100, MS);
     * </pre>
     * Why it's wrong:
     * <ol>
     *   <li>You must iterate every active key on every tick — O(active_keys) per
     *       tick, which dominates the cost at scale.</li>
     *   <li>Refill granularity is bounded by the tick (100ms here). You can't
     *       deliver fractional tokens between ticks without floating point.</li>
     *   <li>You need a separate thread, lifecycle, error handling.</li>
     * </ol>
     *
     * <p>CORRECT approach: lazy refill, computed on every request. No timer,
     * no background work, O(1) per request.
     */
    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();

        boolean[] allowed = new boolean[1];
        buckets.compute(userId, (k, prev) -> {
            BucketState s = (prev == null) ? new BucketState(rule.limit(), now) : prev;

            // Lazy refill — see method javadoc above for why this beats a timer.
            double elapsedSec = (now - s.lastRefillMillis) / 1000.0;
            double refilled = elapsedSec * rule.refillRatePerSecond();
            double newTokens = Math.min(rule.limit(), s.tokens + refilled);

            if (newTokens >= 1.0) {
                allowed[0] = true;
                return new BucketState(newTokens - 1.0, now);
            }
            allowed[0] = false;
            // Still update lastRefillMillis so we don't double-credit on next call.
            return new BucketState(newTokens, now);
        });
        return allowed[0];
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        BucketState s = buckets.get(userId);
        double tokens = (s == null) ? rule.limit() : Math.min(rule.limit(),
                s.tokens + ((now - s.lastRefillMillis) / 1000.0) * rule.refillRatePerSecond());

        long remaining = (long) Math.floor(tokens);
        if (tokens < 1.0) {
            // ms until at least 1 token will be available.
            long retryAfterMs = (long) Math.ceil((1.0 - tokens) * 1000.0 / rule.refillRatePerSecond());
            return RateLimitResult.deny(rule.limit(), retryAfterMs, now + retryAfterMs);
        }
        return RateLimitResult.allow(rule.limit(), remaining, now);
    }

    /** Holder for the two fields refill must update together. */
    private static final class BucketState {
        final double tokens;
        final long lastRefillMillis;
        BucketState(double tokens, long lastRefillMillis) {
            this.tokens = tokens;
            this.lastRefillMillis = lastRefillMillis;
        }
    }
}
