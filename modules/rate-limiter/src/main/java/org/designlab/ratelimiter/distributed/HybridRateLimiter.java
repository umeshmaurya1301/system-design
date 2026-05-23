package org.designlab.ratelimiter.distributed;

import org.designlab.ratelimiter.model.RateLimitResult;
import org.designlab.ratelimiter.model.RateLimiter;

import java.util.concurrent.ConcurrentHashMap;

/**
 * <h2>Hybrid (Local Cache + Redis) Rate Limiter</h2>
 *
 * <p>Composes a remote (usually {@link RedisAtomicRateLimiter}) with a local
 * <em>negative cache</em> of recent deny decisions. The optimisation target is
 * the case where a misbehaving client is hammering an endpoint after they've
 * already been rate-limited: instead of paying a Redis round-trip on every
 * denied request, we remember "user X is blocked until epoch T" locally and
 * short-circuit.
 *
 * <p><b>Decision flow:</b>
 * <pre>
 *   if denyCache.contains(userId) and now &lt; denyCache[userId]:
 *       return false                          // fast deny, no Redis call
 *   result = redis.allowRequest(userId)
 *   if not result:
 *       denyCache[userId] = now + retryAfter  // cache the next-allowed time
 *   return result
 * </pre>
 *
 * <p><b>Why a negative cache and not a positive one?</b> Caching "allow"
 * decisions locally is unsafe — by the time we decide locally that
 * "user X is fine," another instance could have already pushed user X over
 * the global limit. Caching <em>denies</em> is safe because once Redis says
 * "you've hit the limit until T," no other instance can un-do that decision
 * before T (the window-based limiters are monotonic within a window).
 *
 * <p><b>Caveats:</b>
 * <ul>
 *   <li>The deny cache is per-instance — same user hitting two instances will
 *       cause two initial Redis denies before both caches are warm. That's
 *       fine; the optimization is for sustained abuse, not the first request.</li>
 *   <li>If the rule's window/limit changes at runtime, stale cache entries
 *       could over-deny briefly. Cache entries auto-expire by their stored
 *       deadline, so the staleness is bounded.</li>
 *   <li>{@link ConcurrentHashMap} grows unboundedly here for simplicity. In
 *       production, swap for Caffeine with a size cap + TTL.</li>
 * </ul>
 *
 * <p><b>What this class is NOT:</b> it is not a "fair-share local +
 * borrow-from-global" hybrid (where each instance gets {@code globalLimit / N}
 * locally and only checks Redis to "borrow" unused capacity). That's a richer
 * pattern — see {@code docs/06_distributed_design.md} for the discussion.
 */
public class HybridRateLimiter implements RateLimiter {

    private final RateLimiter remote;
    private final ConcurrentHashMap<String, Long> denyUntilEpochMillis = new ConcurrentHashMap<>();

    public HybridRateLimiter(RateLimiter remote) {
        this.remote = remote;
    }

    @Override
    public boolean allowRequest(String userId) {
        long now = System.currentTimeMillis();

        // Fast path: skip Redis if we recently learned this user is denied.
        Long denyUntil = denyUntilEpochMillis.get(userId);
        if (denyUntil != null) {
            if (now < denyUntil) {
                return false;                       // still in the denied window
            }
            denyUntilEpochMillis.remove(userId, denyUntil); // CAS-style remove avoids races
        }

        // Authoritative path: ask the remote limiter.
        boolean allowed = remote.allowRequest(userId);

        if (!allowed) {
            // Cache the deny until the remote says the window should reset.
            // We fetch the status to learn the exact retry-after — one extra
            // call now buys many skipped calls later.
            RateLimitResult status = remote.getStatus(userId);
            long retryAfter = Math.max(0L, status.retryAfterMillis());
            denyUntilEpochMillis.put(userId, now + retryAfter);
        }
        return allowed;
    }

    @Override
    public RateLimitResult getStatus(String userId) {
        // Reads always go to authoritative — local cache only optimizes writes.
        // (We could short-circuit a status check too, but the cache only stores
        // "denied until when," not the remaining count. Round-trip is correct.)
        return remote.getStatus(userId);
    }
}
