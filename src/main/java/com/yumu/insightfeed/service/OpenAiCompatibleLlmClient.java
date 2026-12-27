package com.yumu.insightfeed.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yumu.insightfeed.config.LlmProperties;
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

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.timeoutMs()))
                .build());
    }

    /** Package-private so tests can inject a stubbed HttpClient. */
    OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper,
                              HttpClient httpClient) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    @Override
    public LlmSummary summarize(String title, String content) {
        HttpRequest request = HttpRequest.newBuilder(chatCompletionsUri())
                .timeout(Duration.ofMillis(properties.timeoutMs()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(requestBody(title, content)))
                .build();
        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new LlmException("LLM request failed: " + e.getMessage(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("LLM request interrupted", e);
        }
        if (response.statusCode() != 200) {
            // Status only: the body may echo request details, keep it out.
            throw new LlmException("LLM request failed with HTTP " + response.statusCode());
        }
        return parseSummaryJson(extractMessageContent(response.body()));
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
        root.put("temperature", 0.3);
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

    /** Extracts choices[0].message.content from a chat-completions reply. */
    private String extractMessageContent(String responseBody) {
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
        return content.asText();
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
        String summary = root.path("summary").asText("").replaceAll("\\s+", " ").trim();
        if (summary.isEmpty()) {
            throw new LlmException("LLM summary JSON had no summary text");
        }
        if (summary.length() > MAX_SUMMARY_LENGTH) {
            summary = summary.substring(0, MAX_SUMMARY_LENGTH).trim();
        }
        List<String> tags = normalizeTags(root.path("tags"));
        if (tags.isEmpty()) {
            throw new LlmException("LLM summary JSON had no usable tags");
        }
        return new LlmSummary(summary, tags);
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
        if (!tagsNode.isArray()) {
            return List.of();
        }
        Set<String> tags = new LinkedHashSet<>();
        for (JsonNode node : tagsNode) {
            if (!node.isTextual()) {
                continue;
            }
            String tag = node.asText().trim().toLowerCase(Locale.ROOT)
                    .replaceAll("[,\\s]+", "-")
                    .replaceAll("^-+|-+$", "");
            if (tag.isEmpty()) {
                continue;
            }
            if (tag.length() > MAX_TAG_LENGTH) {
                tag = tag.substring(0, MAX_TAG_LENGTH).replaceAll("-+$", "");
            }
            tags.add(tag);
            if (tags.size() == MAX_TAGS) {
                break;
            }
        }
        return new ArrayList<>(tags);
    }
}
