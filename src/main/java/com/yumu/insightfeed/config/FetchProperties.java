package com.yumu.insightfeed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RSS fetching settings, bound from {@code insightfeed.fetch.*} in
 * application.yml and overridable via environment variables
 * ({@code FETCH_ALLOW_PRIVATE_ADDRESSES}, {@code FETCH_MAX_REDIRECTS},
 * ...). The scheduling keys ({@code scheduling-enabled}, {@code cron})
 * are read directly by the scheduled job and are not part of this record.
 *
 * @param connectTimeoutMs      TCP connect timeout for one feed download
 * @param readTimeoutMs         overall request timeout for one feed download
 * @param userAgent             User-Agent header sent to feed servers
 * @param allowPrivateAddresses escape hatch for local development only:
 *                              when true, feeds may point at loopback /
 *                              private addresses (e.g. a local test feed).
 *                              NEVER enable this on a public deployment —
 *                              it disables the SSRF address checks.
 * @param maxRedirects          max redirects followed per feed download;
 *                              every redirect target is re-validated
 * @param maxFeedBytes          hard cap on the downloaded feed size; the
 *                              body is streamed and aborted past this cap
 */
@ConfigurationProperties(prefix = "insightfeed.fetch")
public record FetchProperties(
        long connectTimeoutMs,
        long readTimeoutMs,
        String userAgent,
        boolean allowPrivateAddresses,
        int maxRedirects,
        long maxFeedBytes
) {
    /** Default feed size cap: real RSS feeds are far smaller than 5 MB. */
    public static final long DEFAULT_MAX_FEED_BYTES = 5L * 1024 * 1024;

    public FetchProperties {
        connectTimeoutMs = connectTimeoutMs <= 0 ? 5_000 : Math.min(connectTimeoutMs, 15_000);
        readTimeoutMs = readTimeoutMs <= 0 ? 10_000 : Math.min(readTimeoutMs, 30_000);
        userAgent = (userAgent == null || userAgent.isBlank())
                ? "InsightFeed/0.1 (+https://github.com/yumuhunzhu03/insightfeed)"
                : userAgent.trim();
        // 0 is a legitimate value (follow no redirects); only a negative
        // value means "unset", and an absurd value is clamped.
        maxRedirects = maxRedirects < 0 ? 3 : Math.min(maxRedirects, 10);
        maxFeedBytes = maxFeedBytes <= 0 ? DEFAULT_MAX_FEED_BYTES : Math.min(maxFeedBytes, 10L * 1024 * 1024);
    }
}
