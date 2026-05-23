package org.designlab.ratelimiter.algorithms;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * <h2>Sliding Window Log</h2>
 *
 * <p>For each key keep a log (sorted by time) of recent request timestamps.
 * On every request: evict all timestamps older than {@code now - windowMillis},
 * then check {@code log.size() &lt; limit}.
 *
 * <p><b>Mechanics:</b>
 * <pre>
 *   evict all t in log where t &lt;= now - windowMillis
 *   if log.size() &lt; limit: log.add(now); allow
 *   else: deny
 * </pre>
 *
 * <p><b>Why it's the gold standard for accuracy:</b> the "window" literally
 * slides — at any wall-clock instant, you're counting exactly the requests
 * within the last N seconds. No boundary burst problem (see
 * {@link FixedWindowRateLimiter}'s class doc).
 *
 * <p><b>Why it's not the default:</b> memory is O(limit) per key. For
 * 10M active users and limit=1000/min, that's 10B timestamps. At 8 bytes each,
 * that's 80GB just for the log — before counting overhead. In Redis this
 * is even worse because you store the timestamps as members of a sorted set
 * with key overhead per member.
 *
 * <p><b>When to use:</b> low-volume but high-accuracy endpoints (auth, password
 * reset, "send OTP") where the limit is small (e.g. 5/hour) and accuracy beats
 * memory cost.
 *
 * <p><b>Thread safety:</b> we lock per key via {@code ConcurrentHashMap.compute}.
 * The {@link ArrayDeque} is not thread-safe by itself but is only ever mutated
 * inside the {@code compute} lambda, which is bin-locked for the key.
 */
public class SlidingWindowLogRateLimiter implements RateLimiter {

    private final RateLimitRule rule;
    private final ConcurrentHashMap<String, Deque<Long>> logs = new ConcurrentHashMap<>();

    public SlidingWindowLogRateLimiter(RateLimitRule rule) {
        this.rule = rule;
    }

    /**
     * WRONG approach (do not copy):
     * <pre>
     *   Deque&lt;Long&gt; log = logs.computeIfAbsent(userId, k -&gt; new ArrayDeque&lt;&gt;());
     *   synchronized (log) {
     *       while (!log.isEmpty() &amp;&amp; log.peekFirst() &lt;= now - windowMillis) log.pollFirst();
     *       if (log.size() &lt; limit) { log.add(now); return true; }
     *       return false;
     *   }
     * </pre>
     * It works, but two issues:
     * <ol>
     *   <li>You synchronize on the Deque instance — that object's identity changes
     *       if you ever rebuild it; safer to lock through the map.</li>
     *   <li>The Deque sticks around forever even when a key goes cold. In
     *       production, layer a TTL eviction (e.g. Caffeine) on top.</li>
     * </ol>
     *
     * <p>CORRECT enough for teaching: use {@code compute} so the map handles the
     * locking for us, and accept the leak (we are not building production code).
     */
    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();
        long cutoff = now - rule.windowMillis();

        boolean[] allowed = new boolean[1];
        logs.compute(userId, (k, prev) -> {
            Deque<Long> log = (prev == null) ? new ArrayDeque<>() : prev;
            // Evict expired timestamps from the head (oldest first).
            while (!log.isEmpty() && log.peekFirst() <= cutoff) {
                log.pollFirst();
            }
            if (log.size() < rule.limit()) {
                log.addLast(now);
                allowed[0] = true;
            } else {
                allowed[0] = false;
            }
            return log;
        });
        return allowed[0];
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        long cutoff = now - rule.windowMillis();

        long[] count = new long[1];
        long[] oldest = new long[]{Long.MAX_VALUE};
        // Read-only-ish: still use compute so eviction doesn't race with allowRequest.
        logs.computeIfPresent(userId, (k, log) -> {
            while (!log.isEmpty() && log.peekFirst() <= cutoff) {
                log.pollFirst();
            }
            count[0] = log.size();
            if (!log.isEmpty()) oldest[0] = log.peekFirst();
            return log;
        });

        long remaining = Math.max(0, rule.limit() - count[0]);
        // The window resets when the oldest in-window timestamp falls off.
        long resetAt = (oldest[0] == Long.MAX_VALUE) ? now : oldest[0] + rule.windowMillis();
        if (count[0] >= rule.limit()) {
            return RateLimitResult.deny(rule.limit(), resetAt - now, resetAt);
        }
        return RateLimitResult.allow(rule.limit(), remaining, resetAt);
    }
}
