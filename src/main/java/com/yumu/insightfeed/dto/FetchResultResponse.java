package com.yumu.insightfeed.dto;

/**
 * Summary of one feed-fetch run for a single source.
 *
 * <p>{@code fetchedCount} is how many entries the feed contained,
 * {@code newCount} how many were stored as new articles, and
 * {@code skippedCount} how many were dropped or deferred (sum of duplicate, invalid and truncated counts). When the fetch itself fails,
 * {@code error} carries a short message and the counts are zero —
 * one broken feed must never fail the whole run.
 */
public record FetchResultResponse(
        Long sourceId,
        String sourceName,
        int fetchedCount,
        int newCount,
        int skippedCount,
        int duplicateCount,
        int invalidCount,
        int truncatedCount,
        int failedCount,
        String error,
        String sourceStatus
) {
    public FetchResultResponse(Long sourceId, String sourceName, int fetchedCount, int newCount,
                               int skippedCount, int duplicateCount, int invalidCount, int truncatedCount,
                               int failedCount, String error) {
        this(sourceId, sourceName, fetchedCount, newCount, skippedCount, duplicateCount, invalidCount,
                truncatedCount, failedCount, error, error == null ? "COMPLETED" : "PARTIAL");
    }
    public static FetchResultResponse success(Long sourceId, String sourceName,
                                              int fetchedCount, int newCount, int skippedCount) {
        return new FetchResultResponse(sourceId, sourceName, fetchedCount, newCount, skippedCount, skippedCount, 0, 0, 0, null);
    }

    public static FetchResultResponse failure(Long sourceId, String sourceName, String error) {
        return new FetchResultResponse(sourceId, sourceName, 0, 0, 0, 0, 0, 0, 0, error, "FAILED");
    }
    public static FetchResultResponse deferred(Long sourceId, String sourceName, String reason) {
        return new FetchResultResponse(sourceId, sourceName, 0, 0, 0, 0, 0, 0, 0, reason, "DEFERRED");
    }
}
