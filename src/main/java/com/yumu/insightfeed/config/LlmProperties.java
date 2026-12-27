package com.yumu.insightfeed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * LLM summarization settings, bound from {@code insightfeed.llm.*} in
 * application.yml and overridable via environment variables
 * ({@code LLM_API_KEY}, {@code LLM_BASE_URL}, {@code LLM_MODEL}, ...).
 *
 * <p>The API key only ever comes from the environment — it is never
 * hardcoded, logged, or included in error messages. When the key is
 * empty (the default) or {@code enabled} is false, summarization is a
 * no-op and the app runs exactly as before.
 *
 * @param enabled     master switch for summarization
 * @param apiKey      provider API key; empty disables summarization
 * @param baseUrl     OpenAI-compatible API base URL (DeepSeek by default)
 * @param model       model name sent in chat-completion requests
 * @param timeoutMs   HTTP timeout for one LLM call
 * @param autoEnrich  enrich newly fetched articles right after a fetch
 * @param batchLimit  max articles enriched per batch / fetch run (cost cap)
 */
@ConfigurationProperties(prefix = "insightfeed.llm")
public record LlmProperties(
        boolean enabled,
        String apiKey,
        String baseUrl,
        String model,
        long timeoutMs,
        boolean autoEnrich,
        int batchLimit
) {
    public LlmProperties {
        apiKey = apiKey == null ? "" : apiKey.trim();
        baseUrl = (baseUrl == null || baseUrl.isBlank())
                ? "https://api.deepseek.com" : baseUrl.trim();
        model = (model == null || model.isBlank()) ? "deepseek-chat" : model.trim();
        timeoutMs = timeoutMs <= 0 ? 30_000 : timeoutMs;
        batchLimit = batchLimit <= 0 ? 20 : batchLimit;
    }

    /** True only when summarization is switched on AND a key is present. */
    public boolean isConfigured() {
        return enabled && !apiKey.isBlank();
    }
}
