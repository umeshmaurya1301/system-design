package org.designlab.ratelimiter.algorithms;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.concurrent.ConcurrentHashMap;

/**
 * <h2>Sliding Window Counter (a.k.a. "weighted fixed window")</h2>
 *
 * <p>A compromise between {@link FixedWindowRateLimiter} (cheap, inaccurate at
 * boundaries) and {@link SlidingWindowLogRateLimiter} (accurate, memory-hungry).
 *
 * <p>Keep two counters per key — one for the current fixed window, one for
 * the previous fixed window. The "smoothed" count is:
 * <pre>
 *   estimate = previousCount * (1 - elapsedFractionOfCurrentWindow) + currentCount
 * </pre>
 *
 * <p><b>Intuition:</b> if we're 25% into the current window, then the "sliding
 * view" of the last full window is "the last 75% of the previous window plus
 * everything in this window so far." We approximate "last 75% of previous"
 * as {@code previousCount * 0.75}, assuming previous-window traffic was
 * uniformly distributed.
 *
 * <p><b>Accuracy:</b> Cloudflare published a study showing &lt;0.003% deviation
 * from a true sliding-window log under realistic traffic. The approximation
 * breaks down when previous-window traffic was extremely bursty.
 *
 * <p><b>Memory:</b> O(1) per key — same as fixed window, two longs.
 *
 * <p><b>When to use:</b> the sweet-spot default for most distributed limiters.
 * Stripe and Cloudflare both publicly describe using this shape.
 */
public class SlidingWindowCounterRateLimiter implements RateLimiter {

    private final RateLimitRule rule;
    private final ConcurrentHashMap<String, Counters> state = new ConcurrentHashMap<>();

    public SlidingWindowCounterRateLimiter(RateLimitRule rule) {
        this.rule = rule;
    }

    /**
     * Why we can't just use two {@link java.util.concurrent.atomic.AtomicLong}
     * fields and increment independently:
     * the "is this still the current window or do we need to rotate counters?"
     * decision is a multi-field update — current → previous, then current = 0.
     * Independent atomics race during the rotation. {@code compute} on the
     * map gives us per-key linearizability for free.
     */
    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();
        long window = rule.windowMillis();
        long currentWindowStart = (now / window) * window;

        boolean[] allowed = new boolean[1];
        state.compute(userId, (k, prev) -> {
            Counters c = (prev == null)
                    ? new Counters(currentWindowStart, 0, 0)
                    : rotateIfNeeded(prev, currentWindowStart, window);

            double elapsedFraction = (now - currentWindowStart) / (double) window;
            double estimated = c.previousCount * (1.0 - elapsedFraction) + c.currentCount;

            if (estimated + 1 <= rule.limit()) {
                allowed[0] = true;
                return new Counters(c.currentWindowStart, c.previousCount, c.currentCount + 1);
            }
            allowed[0] = false;
            return c;
        });
        return allowed[0];
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        long window = rule.windowMillis();
        long currentWindowStart = (now / window) * window;
        Counters c = state.get(userId);
        if (c != null) c = rotateIfNeeded(c, currentWindowStart, window);
        double elapsedFraction = (now - currentWindowStart) / (double) window;
        double estimated = (c == null) ? 0.0
                : c.previousCount * (1.0 - elapsedFraction) + c.currentCount;
        long remaining = Math.max(0, rule.limit() - (long) Math.ceil(estimated));
        long resetAt = currentWindowStart + window;
        if (estimated >= rule.limit()) {
            return RateLimitResult.deny(rule.limit(), resetAt - now, resetAt);
        }
        return RateLimitResult.allow(rule.limit(), remaining, resetAt);
    }

    /**
     * Rotate counters when the wall clock has crossed into a new window.
     *
     * <p>Edge case worth noting: if a key is silent for more than 2 full
     * windows, we drop the old "previous" entirely (treat as zero). Without
     * this, a stale {@code previousCount} from hours ago would contaminate
     * the estimate.
     */
    private Counters rotateIfNeeded(Counters c, long currentWindowStart, long window) {
        if (c.currentWindowStart == currentWindowStart) return c;
        if (c.currentWindowStart == currentWindowStart - window) {
            // Exactly one window has passed — promote current → previous.
            return new Counters(currentWindowStart, c.currentCount, 0);
        }
        // More than one window has passed — both counters expire.
        return new Counters(currentWindowStart, 0, 0);
    }

    /** Holder: window-start anchor + both counters, updated atomically together. */
    private static final class Counters {
        final long currentWindowStart;
        final long previousCount;
        final long currentCount;
        Counters(long currentWindowStart, long previousCount, long currentCount) {
            this.currentWindowStart = currentWindowStart;
            this.previousCount = previousCount;
            this.currentCount = currentCount;
        }
    }
}
