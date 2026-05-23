package org.designlab.ratelimiter.algorithms;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * <h2>Fixed Window Counter</h2>
 *
 * <p>Bucket every wall-clock window of length {@code windowMillis} (e.g. "the
 * minute from 12:00:00 to 12:00:59") and keep a per-key counter. Reset to zero
 * when the window rolls over.
 *
 * <p><b>Mechanics:</b>
 * <pre>
 *   windowStart = (now / windowMillis) * windowMillis   // align to boundary
 *   if request's window != currentWindow:
 *       counter = 0; currentWindow = request's window
 *   if counter &lt; limit: counter++; allow
 *   else: deny
 * </pre>
 *
 * <p><b>Why it's popular:</b> O(1) memory per key, dead simple to implement,
 * trivially distributable via Redis INCR + EXPIRE.
 *
 * <p><b>The boundary burst problem (this algorithm's defining weakness):</b>
 * suppose limit = 100/min. A client sends 100 requests at 11:59:59.500 and
 * another 100 at 12:00:00.500 — both windows individually allow it, but the
 * server saw 200 requests in 1 second. Real traffic budget got doubled at the
 * boundary. Fix: use sliding window counter or sliding window log instead.
 *
 * <p><b>Thread safety:</b> we use {@link ConcurrentHashMap#compute} to make the
 * "check current window → maybe reset → increment → compare to limit" sequence
 * atomic for a given key. {@link AtomicLong}-only would not be enough because
 * the window-rollover step is a multi-field update.
 */
public class FixedWindowRateLimiter implements RateLimiter {

    private final RateLimitRule rule;
    private final ConcurrentHashMap<String, WindowState> state = new ConcurrentHashMap<>();

    public FixedWindowRateLimiter(RateLimitRule rule) {
        this.rule = rule;
    }

    /**
     * Check-and-consume one permit.
     *
     * <p>WRONG approach (left here as a teaching counter-example):
     * <pre>
     *   WindowState s = state.computeIfAbsent(userId, k -&gt; new WindowState(...));
     *   if (now is in new window) { s.windowStart = ...; s.count.set(0); }   // (A)
     *   if (s.count.get() &lt; limit) { s.count.incrementAndGet(); return true; } // (B)
     *   return false;
     * </pre>
     * Two races: (A) two threads can reset simultaneously, briefly losing
     * increments from in-flight requests; (B) the read-then-write between
     * {@code get()} and {@code incrementAndGet()} can let limit+1 through.
     *
     * <p>CORRECT approach (used below): {@code ConcurrentHashMap.compute} holds
     * the bin's lock for the duration of the lambda, so the
     * {@code rollover + read + increment} sequence is atomic per key.
     */
    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();
        long windowStart = alignToWindow(now);

        boolean[] allowed = new boolean[1];
        state.compute(userId, (k, prev) -> {
            if (prev == null || prev.windowStart != windowStart) {
                // New window (or first request for this key) — start fresh at 1.
                allowed[0] = rule.limit() >= 1;
                return new WindowState(windowStart, allowed[0] ? 1 : 0);
            }
            if (prev.count + 1 <= rule.limit()) {
                allowed[0] = true;
                return new WindowState(prev.windowStart, prev.count + 1);
            }
            allowed[0] = false;
            return prev;
        });
        return allowed[0];
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        long windowStart = alignToWindow(now);
        WindowState s = state.get(userId);
        long currentCount = (s == null || s.windowStart != windowStart) ? 0 : s.count;
        long remaining = Math.max(0, rule.limit() - currentCount);
        long resetAt = windowStart + rule.windowMillis();
        if (currentCount >= rule.limit()) {
            return RateLimitResult.deny(rule.limit(), resetAt - now, resetAt);
        }
        return RateLimitResult.allow(rule.limit(), remaining, resetAt);
    }

    /** Floor {@code now} to the nearest window boundary — defines which bucket we're in. */
    private long alignToWindow(long now) {
        return (now / rule.windowMillis()) * rule.windowMillis();
    }

    /** Plain holder: (windowStart, count) updated atomically together. */
    private static final class WindowState {
        final long windowStart;
        final long count;
        WindowState(long windowStart, long count) {
            this.windowStart = windowStart;
            this.count = count;
        }
    }
}
