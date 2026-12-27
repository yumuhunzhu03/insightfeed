package com.yumu.insightfeed.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * One day's digest: how many articles landed that day, the top-ranked
 * ones, and simple tag/source breakdowns over the whole day.
 *
 * <p>{@code totalCount} counts every article of the day, while
 * {@code articles} is the ranked top list (capped by the request limit).
 * An empty day is a normal 200 response with zero counts and empty lists.
 */
public record DailyDigestResponse(
        LocalDate date,
        long totalCount,
        List<ArticleResponse> articles,
        List<TagCount> topTags,
        List<SourceCount> sources
) {
    /** How often one tag appeared across the day's articles. */
    public record TagCount(String tag, long count) {
    }

    /** How many of the day's articles came from one feed source. */
    public record SourceCount(String sourceName, long count) {
    }
}
