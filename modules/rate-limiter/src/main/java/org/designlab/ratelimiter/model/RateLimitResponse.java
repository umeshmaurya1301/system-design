package org.designlab.ratelimiter.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HTTP-shaped view of a {@link RateLimitResult} — what a gateway/filter would
 * actually put on the wire.
 *
 * <p>Two responsibilities:
 * <ol>
 *   <li>Pick the right status code ({@code 200} when allowed, {@code 429} when denied).</li>
 *   <li>Populate the standard X-RateLimit-* headers and {@code Retry-After}.</li>
 * </ol>
 *
 * <p>Header conventions (community standard — there is no single RFC for these,
 * see draft-ietf-httpapi-ratelimit-headers for the work-in-progress version):
 * <ul>
 *   <li>{@code X-RateLimit-Limit} — total permits in the window</li>
 *   <li>{@code X-RateLimit-Remaining} — permits left after this request</li>
 *   <li>{@code X-RateLimit-Reset} — Unix epoch seconds when the window resets</li>
 *   <li>{@code Retry-After} — seconds to wait before retrying (denied only)</li>
 * </ul>
 *
 * <p>Why we emit Reset in epoch <em>seconds</em>, not millis: that's the convention
 * GitHub and Stripe use (per their public docs). Confusingly, some APIs emit
 * Reset as "seconds-until-reset" instead of "absolute-epoch-seconds." We use
 * absolute — easier for clients to schedule retries without local clock drift.
 */
public final class RateLimitResponse {

    private final int statusCode;
    private final Map<String, String> headers;
    private final String body;

    private RateLimitResponse(int statusCode, Map<String, String> headers, String body) {
        this.statusCode = statusCode;
        this.headers = headers;
        this.body = body;
    }

    public int statusCode() { return statusCode; }
    public Map<String, String> headers() { return headers; }
    public String body() { return body; }

    /**
     * Build an HTTP response shape from a {@link RateLimitResult}.
     *
     * <p>Why static factory instead of constructor: separates the "construct from
     * a decision" path (the common case) from the raw 3-arg constructor (only
     * useful for tests / custom shapes).
     */
    public static RateLimitResponse from(RateLimitResult result) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-RateLimit-Limit", String.valueOf(result.limit()));
        headers.put("X-RateLimit-Remaining", String.valueOf(result.remaining()));
        // Reset emitted in epoch seconds — see class javadoc for rationale.
        headers.put("X-RateLimit-Reset", String.valueOf(result.resetAtEpochMillis() / 1000));

        if (result.allowed()) {
            return new RateLimitResponse(200, headers, null);
        }

        // 429 path: also include Retry-After (in seconds, per RFC 6585).
        long retryAfterSeconds = Math.max(1L, result.retryAfterMillis() / 1000);
        headers.put("Retry-After", String.valueOf(retryAfterSeconds));

        String body = "{\"error\":\"rate_limited\","
                + "\"message\":\"Too many requests. Retry after " + retryAfterSeconds + "s.\"}";
        return new RateLimitResponse(429, headers, body);
    }
}
