package com.yumu.insightfeed.dto;

import java.time.Instant;

/**
 * Aggregate LLM enrichment observability, returned by
 * {@code GET /api/articles/enrichment-stats}.
 *
 * <p>Counts are by {@code summary_status}; token totals sum the
 * provider-reported usage of successful enrichments (articles enriched
 * before usage tracking existed, or by providers that report no usage,
 * contribute 0). {@code totalAttempts} counts enrichment calls — one
 * per article per enrich run, regardless of how many HTTP retries the
 * client made inside the call. Aggregates only: per-article error
 * messages are never exposed through the API.
 */
public record EnrichmentStatsResponse(
        long pending,
        long succeeded,
        long failed,
        long exhausted,
        long uncertain,
        long totalAttempts,
        long totalPromptTokens,
        long totalCompletionTokens,
        Instant lastSummarizedAt
) {
}
