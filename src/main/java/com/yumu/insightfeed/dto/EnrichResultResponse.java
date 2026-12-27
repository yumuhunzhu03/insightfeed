package com.yumu.insightfeed.dto;

/**
 * Summary of one LLM enrichment batch.
 *
 * <p>{@code attempted} is how many articles were sent to the LLM,
 * {@code succeeded} how many got a summary + tags stored,
 * {@code failed} how many errored (left without a summary so a later
 * batch can retry them), and {@code skipped} how many already had a
 * summary. {@code disabled} is true when no API key is configured (or
 * summarization is switched off), in which case nothing was attempted.
 * Error details are logged server-side only — never returned, so no
 * provider internals (and certainly no API key) leak to clients.
 */
public record EnrichResultResponse(
        int attempted,
        int succeeded,
        int failed,
        int skipped,
        boolean disabled
) {
    public static EnrichResultResponse disabledResult() {
        return new EnrichResultResponse(0, 0, 0, 0, true);
    }
}
