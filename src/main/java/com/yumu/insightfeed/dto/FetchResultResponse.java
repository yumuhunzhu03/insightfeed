package com.yumu.insightfeed.dto;

/**
 * Summary of one feed-fetch run for a single source.
 *
 * <p>{@code fetchedCount} is how many entries the feed contained,
 * {@code newCount} how many were stored as new articles, and
 * {@code skippedCount} how many were dropped (duplicates or entries
 * without a usable title/link). When the fetch itself fails,
 * {@code error} carries a short message and the counts are zero —
 * one broken feed must never fail the whole run.
 */
public record FetchResultResponse(
        Long sourceId,
        String sourceName,
        int fetchedCount,
        int newCount,
        int skippedCount,
        String error
) {
    public static FetchResultResponse success(Long sourceId, String sourceName,
                                              int fetchedCount, int newCount, int skippedCount) {
        return new FetchResultResponse(sourceId, sourceName, fetchedCount, newCount, skippedCount, null);
    }

    public static FetchResultResponse failure(Long sourceId, String sourceName, String error) {
        return new FetchResultResponse(sourceId, sourceName, 0, 0, 0, error);
    }
}
