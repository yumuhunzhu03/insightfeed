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
     * Version of the summarization prompt. Bump this whenever the
     * system/user prompt wording changes, so stored summaries can be
     * attributed to the prompt that produced them
     * ({@code article.summary_prompt_version}).
     */
    String PROMPT_VERSION = "v1";

    /**
     * Summarizes one article.
     *
     * @param title   article title
     * @param content plain-text article content/excerpt; may be null
     * @return English summary (1-2 sentences) and up to 3 lowercase tags
     * @throws LlmException if the provider call or response parsing fails
     */
    LlmSummary summarize(String title, String content);

    /**
     * Parsed, validated LLM output plus observability metadata:
     * the model that answered, the prompt version used, and the
     * provider-reported token usage ({@code null} when the provider
     * does not report usage).
     */
    record LlmSummary(String summary, List<String> tags, String model,
                      String promptVersion, Integer promptTokens,
                      Integer completionTokens) {

        /** Convenience for stubs/tests that only care about the text. */
        public LlmSummary(String summary, List<String> tags) {
            this(summary, tags, null, PROMPT_VERSION, null, null);
        }
    }
}
