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
 * @param batchLimit  max articles enriched per batch / fetch run (cost cap);
 *                    for fetch-all this is a global budget across all
 *                    sources in the run, not a per-source allowance
 * @param maxRetries  retries for HTTP 429 and connection-establishment failures;
 *                    ambiguous outcomes are not automatically retried. 0 disables retrying.
 * @param retryBackoffMs base delay for exponential backoff with jitter
 *                    between retries (Retry-After is honored up to a cap)
 */
@ConfigurationProperties(prefix = "insightfeed.llm")
public record LlmProperties(
        boolean enabled,
        String apiKey,
        String baseUrl,
        String model,
        long timeoutMs,
        boolean autoEnrich,
        int batchLimit,
        int maxRetries,
        long retryBackoffMs
) {
    public LlmProperties {
        apiKey = apiKey == null ? "" : apiKey.trim();
        baseUrl = (baseUrl == null || baseUrl.isBlank())
                ? "https://api.deepseek.com" : baseUrl.trim();
        java.net.URI endpoint;
        try { endpoint = java.net.URI.create(baseUrl); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Invalid LLM base URL"); }
        String host = endpoint.getHost();
        boolean https = "https".equalsIgnoreCase(endpoint.getScheme());
        boolean localKeyless = apiKey.isBlank() && "http".equalsIgnoreCase(endpoint.getScheme())
                && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "[::1]".equals(host));
        if (host == null || endpoint.getRawUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null || (!https && !localKeyless)
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535)
            throw new IllegalArgumentException("LLM base URL must use HTTPS without embedded credentials, query or fragment");
        model = (model == null || model.isBlank()) ? "deepseek-flash" : model.trim();
        timeoutMs = timeoutMs <= 0 ? 30_000 : Math.min(timeoutMs, 60_000);
        batchLimit = batchLimit <= 0 ? 20 : Math.min(batchLimit, 100);
        maxRetries = maxRetries < 0 ? 0 : Math.min(maxRetries, 5);
        retryBackoffMs = retryBackoffMs < 0 ? 500 : Math.min(retryBackoffMs, 30_000);
    }

    @Override
    public String toString() {
        return "LlmProperties[enabled=" + enabled + ", apiKey=[redacted], model=" + model
                + ", batchLimit=" + batchLimit + "]";
    }
    /** True only when summarization is switched on AND a key is present. */
    public boolean isConfigured() {
        return enabled && !apiKey.isBlank();
    }
}
