package com.yumu.insightfeed.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yumu.insightfeed.config.LlmProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * {@link LlmClient} for OpenAI-compatible chat-completions APIs
 * (DeepSeek by default; any provider speaking the same protocol works
 * by changing {@code LLM_BASE_URL} / {@code LLM_MODEL}).
 *
 * <p>The model is asked to reply with ONLY a JSON object
 * {@code {"summary": "...", "tags": ["...", "...", "..."]}}. Summaries
 * are always in English, whatever the article language, so the web UI
 * and digest stay consistent. Parsing is defensive: code fences and
 * stray prose around the JSON are tolerated, fields are validated and
 * length-capped, and tags are normalized to short lowercase tokens.
 *
 * <p>Only explicit rate-limit HTTP 429 responses or failures known to precede
 * transmission (connection establishment) are retried up to {@code insightfeed.llm.max-retries}
 * times with exponential backoff and jitter, honoring a
 * {@code Retry-After} header up to a cap. Ambiguous network failures, interrupted requests, 5xx and unusable successful replies
 * are parked for administrator review; prior provider charges cannot be ruled out.
 *
 * <p>The API key is sent only in the Authorization header. It is never
 * logged and never included in exception messages; provider error
 * bodies are not propagated either.
 */
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {

    static final int MAX_SUMMARY_LENGTH = 500;
    static final int MAX_TAG_LENGTH = 30;
    static final int MAX_TAGS = 3;
    /** Cap the article text sent to the model, to bound token cost. */
    static final int MAX_CONTENT_CHARS = 4_000;

    private static final String SYSTEM_PROMPT = """
            You summarize news articles for a personal news digest.
            Reply with ONLY a JSON object, no markdown fences, no extra text:
            {"summary": "<1-2 sentence summary in English>", "tags": ["<tag1>", "<tag2>", "<tag3>"]}
            Exactly 3 tags: short, lowercase, single words or hyphenated phrases.""";

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmClient.class);

    /** Cap on an honored Retry-After delay, however large the header. */
    static final long MAX_RETRY_AFTER_MS = 30_000;

    /** Sleep seam so retry tests record delays instead of waiting. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final Sleeper sleeper;
    private final DoubleSupplier jitter;
    private LlmRequestBudget budget;

    @Autowired
    public OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper, LlmRequestBudget budget) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.timeoutMs()))
                .build());
        this.budget = budget;
    }

    /** Package-private so tests can inject a stubbed HttpClient. */
    OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper,
                              HttpClient httpClient) {
        this(properties, objectMapper, httpClient, Thread::sleep,
                () -> ThreadLocalRandom.current().nextDouble());
    }

    /** Package-private so retry tests can fake sleeping and jitter. */
    OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper,
                              HttpClient httpClient, Sleeper sleeper, DoubleSupplier jitter) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
        this.sleeper = sleeper;
        this.jitter = jitter;
    }

    @Override
    public LlmSummary summarize(String title, String content) {
        String body = requestBody(title, content);
        HttpRequest request = HttpRequest.newBuilder(chatCompletionsUri())
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        int maxRetries = properties.maxRetries();
        for (int attempt = 0; ; attempt++) {
            String reservation;
            try {
                reservation = budget == null ? null : budget.begin(
                        body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                        + budget.maxOutputTokens() + 256);
            } catch (LlmBudgetUnavailableException limit) {
                if (attempt > 0) throw new LlmException("LLM retry stopped at local budget", limit);
                throw limit;
            }
            HttpResponse<String> response;
            try {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(properties.timeoutMs());
                response = httpClient.send(request, new BoundedLlmBodyHandler(deadline));
            } catch (IOException e) {
                boolean oversized = containsCause(e, BoundedLlmBodyHandler.ResponseTooLarge.class);
                boolean notSent = !oversized && (containsCause(e, java.net.http.HttpConnectTimeoutException.class)
                        || containsCause(e, java.net.ConnectException.class)
                        || containsCause(e, java.net.UnknownHostException.class));
                if (budget != null) budget.finish(reservation, oversized ? "RESPONSE_TOO_LARGE" :
                        notSent ? "CONNECT_FAILED" : "TRANSPORT_UNKNOWN", null, null);
                if (!notSent) throw new LlmOutcomeUnknownException(oversized
                        ? "LLM response exceeds byte limit; possible provider charge"
                        : "LLM transport outcome unknown; possible provider charge", e);
                if (attempt >= maxRetries) throw new LlmException("LLM connection failed before transmission", e);
                log.warn("LLM connection failed, retry {}/{}", attempt + 1, maxRetries);
                sleepBeforeRetry(attempt, null);
                continue;
            } catch (InterruptedException e) {
                try { if (budget != null) budget.finish(reservation, "INTERRUPTED", null, null); }
                finally { Thread.currentThread().interrupt(); }
                throw new LlmOutcomeUnknownException("LLM request interrupted; possible provider charge", e);
            } catch (RuntimeException unexpected) {
                if (budget != null) budget.finish(reservation, "TRANSPORT_UNKNOWN", null, null);
                throw new LlmOutcomeUnknownException("LLM transport outcome unknown; possible provider charge", unexpected);
            }
            if (budget != null) {
                    Integer input = null, output = null;
                    try {
                        JsonNode usage = objectMapper.readTree(response.body()).path("usage");
                        input = tokenCount(usage, "prompt_tokens", "input_tokens");
                        output = tokenCount(usage, "completion_tokens", "output_tokens");
                    } catch (Exception ignored) { /* usage unknown; still charged reservation */ }
                    budget.finish(reservation, "HTTP_" + response.statusCode(), input, output);
            }
            int status = response.statusCode();
            if (status == 200) {
                try { return parseChatResponse(response.body()); }
                catch (RuntimeException unusable) {
                    throw new LlmOutcomeUnknownException("LLM response was unusable; possible provider charge", unusable);
                }
            }
            if (status >= 500) throw new LlmOutcomeUnknownException(
                    "LLM request failed with HTTP " + status + "; possible provider charge", null);
            boolean transientStatus = status == 429;
            if (!transientStatus || attempt >= maxRetries) {
                // Status only: the body may echo request details, keep it out.
                throw new LlmException("LLM request failed with HTTP " + status);
            }
            log.warn("LLM request returned HTTP {}, retry {}/{}", status, attempt + 1, maxRetries);
            sleepBeforeRetry(attempt,
                    response.headers().firstValue("Retry-After").orElse(null));
        }
    }

    private static boolean containsCause(Throwable e, Class<? extends Throwable> type) {
        for (int i=0; e != null && i < 10; i++, e=e.getCause()) if (type.isInstance(e)) return true;
        return false;
    }

    /**
     * Sleeps before the next retry: a valid {@code Retry-After} (seconds
     * form) wins, capped at {@link #MAX_RETRY_AFTER_MS}; otherwise
     * exponential backoff {@code base * 2^attempt} plus jitter of up to
     * one base interval.
     */
    private void sleepBeforeRetry(int attempt, String retryAfterHeader) {
        long delayMs = retryAfterMs(retryAfterHeader);
        if (delayMs < 0) {
            long base = properties.retryBackoffMs();
            delayMs = base * (1L << Math.min(attempt, 10))
                    + (long) (base * jitter.getAsDouble());
        }
        if (delayMs <= 0) {
            return;
        }
        try {
            sleeper.sleep(delayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("LLM request interrupted during retry backoff", e);
        }
    }

    /** Parses a seconds-form Retry-After header; -1 if absent/invalid. */
    private static long retryAfterMs(String header) {
        if (header == null || header.isBlank()) {
            return -1;
        }
        try {
            long seconds = Long.parseLong(header.trim());
            if (seconds < 0) {
                return -1;
            }
            return Math.min(seconds, MAX_RETRY_AFTER_MS / 1000) * 1000;
        } catch (NumberFormatException e) {
            // HTTP-date form is not honored; fall back to backoff.
            return -1;
        }
    }

    private URI chatCompletionsUri() {
        String base = properties.baseUrl();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return URI.create(base + "/chat/completions");
    }

    private String requestBody(String title, String content) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", properties.model());
        root.put("max_tokens", budget == null ? 256 : budget.maxOutputTokens());
        // Current DeepSeek Flash/Pro defaults to thinking. A short summary
        // needs the bounded output budget for JSON, not hidden reasoning.
        URI endpoint = chatCompletionsUri();
        boolean officialDeepSeek = "https".equalsIgnoreCase(endpoint.getScheme())
                && "api.deepseek.com".equalsIgnoreCase(endpoint.getHost())
                && ("deepseek-flash".equals(properties.model())
                    || "deepseek-v4-pro".equals(properties.model()));
        if (officialDeepSeek) {
            root.putObject("thinking").put("type", "disabled");
            root.putObject("response_format").put("type", "json_object");
        } else {
            // Keep compatibility with other OpenAI-compatible providers.
            root.put("temperature", 0.3);
        }
        ArrayNode messages = root.putArray("messages");
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content", userPrompt(title, content));
        try {
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new LlmException("Failed to build LLM request", e);
        }
    }

    private String userPrompt(String title, String content) {
        StringBuilder prompt = new StringBuilder("Title: ").append(title == null ? "" : title);
        if (content != null && !content.isBlank()) {
            String excerpt = content.length() <= MAX_CONTENT_CHARS
                    ? content : content.substring(0, MAX_CONTENT_CHARS);
            prompt.append("\n\nContent:\n").append(excerpt);
        }
        return prompt.toString();
    }

    /**
     * Parses a chat-completions reply: the message content (summary
     * JSON) plus observability metadata — the model that answered and
     * the provider-reported token usage, when present.
     */
    private LlmSummary parseChatResponse(String responseBody) {
        JsonNode root;
        try {
            root = objectMapper.readTree(responseBody);
        } catch (JsonProcessingException e) {
            throw new LlmException("LLM returned a non-JSON response", e);
        }
        JsonNode content = root.path("choices").path(0).path("message").path("content");
        if (!content.isTextual() || content.asText().isBlank()) {
            throw new LlmException("LLM response contained no message content");
        }
        LlmSummary parsed = parseSummaryJson(content.asText());
        String model = root.path("model").asText("");
        JsonNode usage = root.path("usage");
        return new LlmSummary(parsed.summary(), parsed.tags(),
                model.isBlank() ? properties.model() : model.substring(0, Math.min(128, model.length())),
                PROMPT_VERSION,
                tokenCount(usage, "prompt_tokens", "input_tokens"),
                tokenCount(usage, "completion_tokens", "output_tokens"));
    }

    /** Reads a token count from the usage object; null when unreported. */
    private static Integer tokenCount(JsonNode usage, String primary, String fallback) {
        JsonNode node = usage.path(primary);
        if (node.isMissingNode() || node.isNull()) {
            node = usage.path(fallback);
        }
        if (node.isMissingNode() || node.isNull()) return null;
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 0)
            throw new LlmException("LLM usage must be a nonnegative integer");
        return node.intValue();
    }

    /**
     * Parses and validates the model's JSON reply. Tolerates markdown
     * code fences and prose around the object; rejects anything without
     * a usable summary and at least one tag.
     */
    LlmSummary parseSummaryJson(String text) {
        String json = extractJsonObject(text);
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (JsonProcessingException e) {
            throw new LlmException("LLM summary was not valid JSON", e);
        }
        if (!root.path("summary").isTextual()) throw new LlmException("LLM summary must be text");
        String summary = root.path("summary").asText("").replaceAll("\\s+", " ").trim();
        if (summary.isEmpty()) {
            throw new LlmException("LLM summary JSON had no summary text");
        }
        if (summary.length() > MAX_SUMMARY_LENGTH) {
            summary = summary.substring(0, MAX_SUMMARY_LENGTH).trim();
        }
        List<String> tags = normalizeTags(root.path("tags"));
        if (tags.size() != MAX_TAGS) {
            throw new LlmException("LLM summary JSON must contain three distinct valid tags");
        }
        return new LlmSummary(summary, tags, properties.model(),
                PROMPT_VERSION, null, null);
    }

    private String extractJsonObject(String text) {
        if (text == null) {
            throw new LlmException("LLM returned empty content");
        }
        String cleaned = text.trim()
                .replaceAll("(?s)^```(?:json)?\\s*", "")
                .replaceAll("(?s)\\s*```$", "")
                .trim();
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new LlmException("LLM summary contained no JSON object");
        }
        return cleaned.substring(start, end + 1);
    }

    /** Lowercase, dedupe, strip commas/spaces, cap length and count. */
    private List<String> normalizeTags(JsonNode tagsNode) {
        if (!tagsNode.isArray() || tagsNode.size() != MAX_TAGS) return List.of();
        Set<String> tags = new LinkedHashSet<>();
        for (JsonNode node : tagsNode) {
            if (!node.isTextual()) return List.of();
            String tag = node.asText().trim().toLowerCase(Locale.ROOT).replaceAll("[,\\s]+", "-");
            if (tag.length() > MAX_TAG_LENGTH || !tag.matches("[a-z0-9]+(?:-[a-z0-9]+)*") || !tags.add(tag))
                return List.of();
        }
        return new ArrayList<>(tags);
    }
}
