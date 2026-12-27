package com.yumu.insightfeed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;

/**
 * Daily-digest settings, bound from {@code insightfeed.digest.*} in
 * application.yml and overridable via the {@code DIGEST_TIMEZONE}
 * environment variable.
 *
 * @param timezone IANA zone id (e.g. {@code Asia/Shanghai}) that defines
 *                 where one digest day ends and the next begins, and what
 *                 "today" means when no date is requested
 */
@ConfigurationProperties(prefix = "insightfeed.digest")
public record DigestProperties(String timezone) {

    public static final String DEFAULT_TIMEZONE = "Asia/Shanghai";

    public DigestProperties {
        timezone = (timezone == null || timezone.isBlank())
                ? DEFAULT_TIMEZONE : timezone.trim();
    }

    /** Parsed zone; an invalid configured value fails fast at first use. */
    public ZoneId zoneId() {
        return ZoneId.of(timezone);
    }
}
