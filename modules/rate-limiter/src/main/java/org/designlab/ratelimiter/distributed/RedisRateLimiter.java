package org.designlab.ratelimiter.distributed;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimitRule;
import org.designlab.ratelimiter.model.RateLimiter;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.Jedis;

/**
 * <h2>Redis-backed Fixed-Window Rate Limiter (INCR + EXPIRE)</h2>
 *
 * <p>The canonical "5-line Redis rate limiter" you'll see in blog posts.
 * Uses fixed-window mechanics with Redis as the shared counter store, so
 * counts are consistent across N application instances.
 *
 * <p>Storage shape — one key per (rule, user, window-bucket):
 * <pre>
 *   key   = "rl:&lt;ruleKey&gt;:&lt;userId&gt;:&lt;windowStartEpochMs&gt;"
 *   value = monotonically increasing count
 *   TTL   = windowMillis (so old buckets auto-expire)
 * </pre>
 *
 * <p><b>Race condition this code intentionally has (read this before believing it works):</b>
 * the canonical pattern looks like this:
 * <pre>
 *   long count = INCR key
 *   if count == 1: EXPIRE key windowMillis
 * </pre>
 * If the process crashes (or the connection drops) between INCR and EXPIRE,
 * the key now lives forever with no TTL. Subsequent requests get stuck on
 * that key until something cleans it up. This is the textbook reason to
 * switch to {@link RedisAtomicRateLimiter}, which does both ops in a single
 * Lua script (atomic from Redis's perspective).
 *
 * <p><b>Also has the fixed-window boundary burst problem</b> — see
 * {@link org.designlab.ratelimiter.algorithms.FixedWindowRateLimiter}.
 *
 * <p><b>When this is still acceptable:</b> internal services where occasional
 * TTL leaks are tolerable, or when paired with a Redis-side "MAXMEMORY +
 * allkeys-lru" eviction policy that will reclaim leaked keys eventually.
 *
 * <p><b>Connection management:</b> we use {@link JedisPool} so each call
 * borrows a connection from the pool, runs its commands, and returns it.
 * Don't share a raw {@link Jedis} instance across threads — it isn't thread-safe.
 */
public class RedisRateLimiter implements RateLimiter {

    private final JedisPool pool;
    private final RateLimitRule rule;

    public RedisRateLimiter(JedisPool pool, RateLimitRule rule) {
        this.pool = pool;
        this.rule = rule;
    }

    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();
        long windowStart = (now / rule.windowMillis()) * rule.windowMillis();
        String key = redisKey(userId, windowStart);

        // try-with-resources returns the Jedis connection to the pool automatically.
        try (Jedis jedis = pool.getResource()) {
            // Redis: INCR rl:<rule>:<user>:<windowStart>
            long count = jedis.incr(key);

            // Redis: EXPIRE rl:<rule>:<user>:<windowStart> <windowSeconds>
            //
            // The "set TTL only on first INCR" trick:
            //   - saves one round-trip on every subsequent request in the window
            //   - BUT exposes the race described in the class javadoc
            if (count == 1L) {
                long windowSeconds = Math.max(1L, rule.windowMillis() / 1000);
                jedis.expire(key, windowSeconds);
            }
            return count <= rule.limit();
        }
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        long now = System.currentTimeMillis();
        long windowStart = (now / rule.windowMillis()) * rule.windowMillis();
        String key = redisKey(userId, windowStart);

        try (Jedis jedis = pool.getResource()) {
            // Redis: GET rl:<rule>:<user>:<windowStart>
            String raw = jedis.get(key);
            long count = (raw == null) ? 0 : Long.parseLong(raw);
            long remaining = Math.max(0, rule.limit() - count);
            long resetAt = windowStart + rule.windowMillis();
            if (count >= rule.limit()) {
                return RateLimitResult.deny(rule.limit(), resetAt - now, resetAt);
            }
            return RateLimitResult.allow(rule.limit(), remaining, resetAt);
        }
    }

    private String redisKey(String userId, long windowStart) {
        // Including windowStart in the key means old buckets auto-disappear
        // (after TTL) without explicit cleanup. Each window gets its own key.
        return "rl:" + rule.key() + ":" + userId + ":" + windowStart;
    }
}
