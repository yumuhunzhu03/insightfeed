package com.yumu.insightfeed.service;

import java.util.List;

/**
 * Generates a short summary and tags for one article via an LLM.
 *
 * <p>Kept as a small interface (like {@link FeedContentFetcher}) so tests
 * can stub it and run fully offline, and so the provider implementation
 * can be swapped without touching the enrichment logic.
 */
public interface LlmClient {

    /**
     * Summarizes one article.
     *
     * @param title   article title
     * @param content plain-text article content/excerpt; may be null
     * @return English summary (1-2 sentences) and up to 3 lowercase tags
     * @throws LlmException if the provider call or response parsing fails
     */
    LlmSummary summarize(String title, String content);

    /** Parsed, validated LLM output. */
    record LlmSummary(String summary, List<String> tags) {
    }
}
