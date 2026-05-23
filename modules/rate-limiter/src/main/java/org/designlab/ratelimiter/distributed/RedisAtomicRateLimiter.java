package org.designlab.ratelimiter.distributed;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.Jedis;

import java.util.Arrays;
import java.util.Collections;

/**
 * <h2>Atomic Sliding-Window-Log Rate Limiter via Redis Lua Script</h2>
 *
 * <p>Fixes the two big weaknesses of {@link RedisRateLimiter}:
 * <ol>
 *   <li><b>Atomicity:</b> the whole check-and-record is one Lua script. Redis
 *       runs Lua scripts single-threaded — no other client can observe an
 *       intermediate state, no INCR-without-EXPIRE leaks possible.</li>
 *   <li><b>Accuracy:</b> implements a true sliding-window log via Redis
 *       sorted set instead of a fixed-window counter, so no boundary burst.</li>
 * </ol>
 *
 * <p>Storage shape — one sorted set per (rule, user):
 * <pre>
 *   key            = "rl:&lt;ruleKey&gt;:&lt;userId&gt;"  (ONE key, not per-window)
 *   members        = request timestamps (epoch millis, also used as score)
 *   TTL            = windowMillis (refreshed on every successful add)
 * </pre>
 *
 * <p><b>The Lua script (executed atomically by Redis):</b>
 * <pre>
 *   -- KEYS[1] = the sorted-set key
 *   -- ARGV[1] = nowMillis
 *   -- ARGV[2] = windowMillis
 *   -- ARGV[3] = limit
 *   local cutoff = tonumber(ARGV[1]) - tonumber(ARGV[2])
 *   redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', cutoff)  -- evict expired
 *   local count = redis.call('ZCARD', KEYS[1])               -- count remaining
 *   if count &lt; tonumber(ARGV[3]) then
 *       redis.call('ZADD', KEYS[1], ARGV[1], ARGV[1])       -- add now
 *       redis.call('PEXPIRE', KEYS[1], ARGV[2])              -- refresh TTL
 *       return 1
 *   else
 *       return 0
 *   end
 * </pre>
 *
 * <p><b>Why a sorted set and not a list:</b> {@code ZREMRANGEBYSCORE} lets us
 * evict expired timestamps in O(log N + M) without scanning. With a list we'd
 * have to LPOP one at a time.
 *
 * <p><b>Why timestamps are both score AND member:</b> sorted-set members must
 * be unique. Using timestamp-as-member usually works (millisecond resolution),
 * but if two requests land in the same millisecond, the second ZADD is a no-op
 * — silently undercounting. <em>Production fix:</em> append a per-request
 * UUID or a counter to the member string (e.g. {@code "1700000000000:abc"}).
 * Score stays as the raw timestamp. The teaching code here keeps the simpler
 * form so the algorithm is easier to see.
 *
 * <p><b>Memory:</b> still O(limit) per key — same as the in-memory sliding
 * window log. Sorted sets in Redis have ~64 bytes/member overhead. For
 * high-cardinality + high-limit workloads, prefer a Lua-based sliding window
 * <em>counter</em> instead (two INCRs in a script).
 *
 * <p><b>Performance:</b> typically 0.3–1ms per call against a co-located Redis,
 * dominated by network round-trip (the Lua itself runs in microseconds).
 * Use connection pooling (JedisPool) — never share a Jedis across threads.
 */
public class RedisAtomicRateLimiter implements RateLimiter {

    /**
     * Lua script kept as a constant. Should be EVALSHA'd in production for
     * lower bandwidth — Jedis manages SCRIPT LOAD / EVALSHA transparently if
     * you use {@code scriptLoad()} + {@code evalsha()}. Skipped here for
     * pedagogical clarity.
     */
    private static final String SCRIPT = """
            local cutoff = tonumber(ARGV[1]) - tonumber(ARGV[2])
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', cutoff)
            local count = redis.call('ZCARD', KEYS[1])
            if count < tonumber(ARGV[3]) then
                redis.call('ZADD', KEYS[1], ARGV[1], ARGV[1])
                redis.call('PEXPIRE', KEYS[1], ARGV[2])
                return 1
            else
                return 0
            end
            """;

    private final JedisPool pool;
    private final RateLimitRule rule;

    public RedisAtomicRateLimiter(JedisPool pool, RateLimitRule rule) {
        this.pool = pool;
        this.rule = rule;
    }

    /**
     * WRONG approach (what every junior solution looks like):
     * <pre>
     *   long count = jedis.zcard(key);
     *   if (count &lt; limit) {
     *       jedis.zadd(key, now, String.valueOf(now));   // race window starts here
     *       return true;
     *   }
     *   return false;
     * </pre>
     * Between the ZCARD read and the ZADD write, another client (or another
     * call from this client) can pass the same check and ZADD too — letting
     * limit+1 requests through. Doing the same logic inside a Lua script makes
     * it atomic from Redis's perspective.
     */
    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();
        String key = redisKey(userId);

        try (Jedis jedis = pool.getResource()) {
            Object result = jedis.eval(
                    SCRIPT,
                    Collections.singletonList(key),
                    Arrays.asList(
                            String.valueOf(now),
                            String.valueOf(rule.windowMillis()),
                            String.valueOf(rule.limit())
                    )
            );
            // Lua `return 1` / `return 0` decodes to a Long in Jedis.
            return ((Long) result) == 1L;
        }
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        long cutoff = now - rule.windowMillis();
        String key = redisKey(userId);

        try (Jedis jedis = pool.getResource()) {
            // Redis: ZREMRANGEBYSCORE key -inf <cutoff>  — clean up before counting.
            jedis.zremrangeByScore(key, Double.NEGATIVE_INFINITY, cutoff);
            // Redis: ZCARD key
            long count = jedis.zcard(key);
            long remaining = Math.max(0, rule.limit() - count);

            // Redis: ZRANGE key 0 0 WITHSCORES  — oldest timestamp = next eviction time.
            var oldest = jedis.zrangeWithScores(key, 0, 0);
            long resetAt = oldest.isEmpty() ? now
                    : (long) oldest.get(0).getScore() + rule.windowMillis();

            if (count >= rule.limit()) {
                return RateLimitResult.deny(rule.limit(), resetAt - now, resetAt);
            }
            return RateLimitResult.allow(rule.limit(), remaining, resetAt);
        }
    }

    private String redisKey(String userId) {
        // No per-window suffix here — sliding window uses ONE key per (rule, user)
        // and lets ZREMRANGEBYSCORE handle expiry.
        return "rl:" + rule.key() + ":" + userId;
    }
}
