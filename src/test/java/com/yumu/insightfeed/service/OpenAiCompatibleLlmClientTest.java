package com.yumu.insightfeed.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumu.insightfeed.config.LlmProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * LLM client tests, fully offline: the HttpClient is mocked and returns
 * canned chat-completions responses.
 */
class OpenAiCompatibleLlmClientTest {

    private static final String FAKE_KEY = "sk-test-fake-key";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private LlmProperties properties() {
        return new LlmProperties(true, FAKE_KEY, "https://api.deepseek.com/",
                "deepseek-chat", 30_000, true, 20, 2, 500);
    }

    @SuppressWarnings("unchecked")
    private OpenAiCompatibleLlmClient clientReturning(int status, String body,
                                                      HttpClient httpClient) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(response);
        return new OpenAiCompatibleLlmClient(properties(), objectMapper, httpClient);
    }

    @SuppressWarnings("unchecked")
    private HttpResponse<String> response(int status, String body, String retryAfter) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        Map<String, List<String>> headers = retryAfter == null
                ? Map.of() : Map.of("Retry-After", List.of(retryAfter));
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        return response;
    }

    /**
     * Client whose HttpClient replays the given outcomes (responses or
     * IOExceptions) in order; retry sleeps are recorded, never real.
     * Jitter is fixed at 0 so backoff delays are exact.
     */
    @SuppressWarnings("unchecked")
    private OpenAiCompatibleLlmClient retryingClient(HttpClient httpClient,
                                                     List<Long> sleeps,
                                                     Object... outcomes) throws Exception {
        var stubbing = when(httpClient.send(any(HttpRequest.class),
                any(HttpResponse.BodyHandler.class)));
        for (Object outcome : outcomes) {
            if (outcome instanceof IOException io) {
                stubbing = stubbing.thenThrow(io);
            } else {
                stubbing = stubbing.thenReturn((HttpResponse<String>) outcome);
            }
        }
        return new OpenAiCompatibleLlmClient(properties(), objectMapper, httpClient,
                sleeps::add, () -> 0.0);
    }

    private String chatResponse(String messageContent) throws Exception {
        return objectMapper.writeValueAsString(java.util.Map.of(
                "choices", List.of(java.util.Map.of(
                        "message", java.util.Map.of("content", messageContent)))));
    }

    @Test
    void summarizeParsesSummaryAndTagsAndSendsAuthHeader() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client = clientReturning(200, chatResponse(
                "{\"summary\":\"Agents are getting better at browsing.\","
                        + "\"tags\":[\"AI\",\"Agents\",\"Browsing\"]}"), httpClient);

        LlmClient.LlmSummary result = client.summarize("AI agents", "Long article text");

        assertThat(result.summary()).isEqualTo("Agents are getting better at browsing.");
        assertThat(result.tags()).containsExactly("ai", "agents", "browsing");

        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any());
        HttpRequest request = captor.getValue();
        // Trailing slash on the base URL is normalized away.
        assertThat(request.uri().toString())
                .isEqualTo("https://api.deepseek.com/chat/completions");
        assertThat(request.headers().firstValue("Authorization"))
                .contains("Bearer " + FAKE_KEY);
        assertThat(requestBody(request)).contains("deepseek-chat").contains("AI agents");
    }

    @Test
    @SuppressWarnings("unchecked")
    void currentDeepSeekDefaultRequestsBoundedNonThinkingJson() throws Exception {
        LlmProperties defaults = new LlmProperties(true, FAKE_KEY, null,
                null, 30_000, true, 20, 0, 500);
        assertThat(defaults.model()).isEqualTo("deepseek-flash");
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> reply = response(200, chatResponse(
                "{\"summary\":\"S.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), null);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(reply);
        new OpenAiCompatibleLlmClient(defaults, objectMapper, httpClient).summarize("Title", "content");
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any());
        var sent = objectMapper.readTree(requestBody(captor.getValue()));
        assertThat(sent.path("model").asText()).isEqualTo("deepseek-flash");
        assertThat(sent.path("thinking").path("type").asText()).isEqualTo("disabled");
        assertThat(sent.path("response_format").path("type").asText()).isEqualTo("json_object");
        assertThat(sent.path("max_tokens").asInt()).isEqualTo(256);
        assertThat(sent.has("temperature")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void otherCompatibleProvidersDoNotReceiveDeepSeekSpecificFields() throws Exception {
        LlmProperties custom = new LlmProperties(true, FAKE_KEY, "https://example.test/v1",
                "custom-model", 30_000, true, 20, 0, 500);
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> reply = response(200, chatResponse(
                "{\"summary\":\"S.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), null);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(reply);
        new OpenAiCompatibleLlmClient(custom, objectMapper, httpClient).summarize("Title", "content");
        ArgumentCaptor<HttpRequest> captor = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(captor.capture(), any());
        var sent = objectMapper.readTree(requestBody(captor.getValue()));
        assertThat(sent.path("model").asText()).isEqualTo("custom-model");
        assertThat(sent.has("thinking")).isFalse();
        assertThat(sent.has("response_format")).isFalse();
        assertThat(sent.path("max_tokens").asInt()).isEqualTo(256);
    }

    @Test
    void summarizeCapturesUsageModelAndPromptVersion() throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "model", "deepseek-chat",
                "choices", List.of(java.util.Map.of(
                        "message", java.util.Map.of("content",
                                "{\"summary\":\"S.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"))),
                "usage", java.util.Map.of(
                        "prompt_tokens", 123,
                        "completion_tokens", 45,
                        "total_tokens", 168)));
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client = clientReturning(200, body, httpClient);

        LlmClient.LlmSummary result = client.summarize("Title", "content");

        assertThat(result.model()).isEqualTo("deepseek-chat");
        assertThat(result.promptVersion()).isEqualTo(LlmClient.PROMPT_VERSION);
        assertThat(result.promptTokens()).isEqualTo(123);
        assertThat(result.completionTokens()).isEqualTo(45);
    }

    @Test
    void summarizeWithoutUsageReportsNullTokens() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client = clientReturning(200, chatResponse(
                "{\"summary\":\"S.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), httpClient);

        LlmClient.LlmSummary result = client.summarize("Title", "content");

        assertThat(result.promptTokens()).isNull();
        assertThat(result.completionTokens()).isNull();
        // Model falls back to the configured model name.
        assertThat(result.model()).isEqualTo("deepseek-chat");
        assertThat(result.promptVersion()).isEqualTo(LlmClient.PROMPT_VERSION);
    }

    @Test
    void summarizeToleratesCodeFencedJson() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client = clientReturning(200, chatResponse(
                "```json\n{\"summary\":\"A summary.\",\"tags\":[\"tech\",\"testing\",\"news\"]}\n```"), httpClient);

        LlmClient.LlmSummary result = client.summarize("Title", null);

        assertThat(result.summary()).isEqualTo("A summary.");
        assertThat(result.tags()).containsExactly("tech", "testing", "news");
    }

    @Test
    void parseNormalizesCapsAndDedupesTags() {
        OpenAiCompatibleLlmClient client =
                new OpenAiCompatibleLlmClient(properties(), objectMapper, mock(HttpClient.class));

        LlmClient.LlmSummary result = client.parseSummaryJson(
                "{\"summary\":\"  Spaced   summary.  \",\"tags\":"
                        + "[\"Machine Learning\",\"AI,Agents\",\"extra\"]}");

        assertThat(result.summary()).isEqualTo("Spaced summary.");
        assertThat(result.tags()).containsExactly("machine-learning", "ai-agents", "extra");
    }

    @Test
    void invalidJsonThrowsLlmException() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client =
                clientReturning(200, chatResponse("Sorry, I cannot do that."), httpClient);

        assertThatThrownBy(() -> client.summarize("Title", "content"))
                .isInstanceOf(LlmException.class);
    }

    @Test
    void missingSummaryOrTagsThrowsLlmException() {
        OpenAiCompatibleLlmClient client =
                new OpenAiCompatibleLlmClient(properties(), objectMapper, mock(HttpClient.class));

        assertThatThrownBy(() -> client.parseSummaryJson("{\"tags\":[\"ai\",\"testing\",\"news\"]}"))
                .isInstanceOf(LlmException.class);
        assertThatThrownBy(() -> client.parseSummaryJson("{\"summary\":\"S.\",\"tags\":[]}"))
                .isInstanceOf(LlmException.class);
    }

    @Test
    void httpErrorThrowsWithoutLeakingApiKey() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client =
                clientReturning(401, "{\"error\":\"bad key " + FAKE_KEY + "\"}", httpClient);

        assertThatThrownBy(() -> client.summarize("Title", "content"))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("401")
                .hasMessageNotContaining(FAKE_KEY);
    }

    @Test
    void retriesAfter429ThenSucceeds() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        OpenAiCompatibleLlmClient client = retryingClient(httpClient, sleeps,
                response(429, "rate limited", null),
                response(200, chatResponse(
                        "{\"summary\":\"Recovered.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), null));

        LlmClient.LlmSummary result = client.summarize("Title", "content");

        assertThat(result.summary()).isEqualTo("Recovered.");
        verify(httpClient, times(2)).send(any(HttpRequest.class), any());
        // Base backoff 500ms * 2^0, jitter fixed at 0.
        assertThat(sleeps).containsExactly(500L);
    }

    @Test
    void ambiguousServerErrorDoesNotRetry() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        var client = retryingClient(httpClient, sleeps, response(503, "unknown", null));
        assertThatThrownBy(() -> client.summarize("Title", "content"))
                .isInstanceOf(LlmOutcomeUnknownException.class).hasMessageContaining("503");
        verify(httpClient, times(1)).send(any(HttpRequest.class), any());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void retryAfterHeaderIsHonoredAndCapped() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        OpenAiCompatibleLlmClient client = retryingClient(httpClient, sleeps,
                response(429, "rate limited", "120"),
                response(200, chatResponse(
                        "{\"summary\":\"Recovered.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), null));

        client.summarize("Title", "content");

        // 120s requested, capped at 30s; recorded, not actually slept.
        assertThat(sleeps).containsExactly(30_000L);
    }

    @Test
    void retriesOnlyConnectionEstablishmentFailure() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        OpenAiCompatibleLlmClient client = retryingClient(httpClient, sleeps,
                new java.net.ConnectException("connection refused"),
                response(200, chatResponse(
                        "{\"summary\":\"Recovered.\",\"tags\":[\"ai\",\"testing\",\"news\"]}"), null));

        assertThat(client.summarize("Title", "content").summary()).isEqualTo("Recovered.");
        verify(httpClient, times(2)).send(any(HttpRequest.class), any());
    }

    @Test
    void doesNotRetryOther4xx() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        OpenAiCompatibleLlmClient client = retryingClient(httpClient, sleeps,
                response(400, "bad request " + FAKE_KEY, null));

        assertThatThrownBy(() -> client.summarize("Title", "content"))
                .isInstanceOf(LlmException.class)
                .hasMessageContaining("400")
                .hasMessageNotContaining(FAKE_KEY);
        verify(httpClient, times(1)).send(any(HttpRequest.class), any());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void doesNotRetryInvalidJson() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        OpenAiCompatibleLlmClient client = retryingClient(httpClient, sleeps,
                response(200, chatResponse("Sorry, I cannot do that."), null));

        assertThatThrownBy(() -> client.summarize("Title", "content"))
                .isInstanceOf(LlmException.class);
        verify(httpClient, times(1)).send(any(HttpRequest.class), any());
        assertThat(sleeps).isEmpty();
    }

    @Test
    void retriesRateLimitOnlyUntilExhausted() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        List<Long> sleeps = new ArrayList<>();
        var client = retryingClient(httpClient, sleeps, response(429,"rate",null), response(429,"rate",null), response(429,"rate",null));
        assertThatThrownBy(() -> client.summarize("Title", "content")).isInstanceOf(LlmException.class).hasMessageContaining("429");
        verify(httpClient,times(3)).send(any(HttpRequest.class),any());
        assertThat(sleeps).containsExactly(500L,1000L);
    }

    @Test void ambiguousNetworkFailureAndReadTimeoutDoNotRetry() throws Exception {
        for (var error : List.of(new IOException("connection reset"), new java.net.http.HttpTimeoutException("read timed out"))) {
            HttpClient httpClient = mock(HttpClient.class);
            List<Long> sleeps = new ArrayList<>();
            var client = retryingClient(httpClient, sleeps, error);
            assertThatThrownBy(() -> client.summarize("Title", "content")).isInstanceOf(LlmOutcomeUnknownException.class);
            verify(httpClient,times(1)).send(any(HttpRequest.class),any());
            assertThat(sleeps).isEmpty();
        }
    }

    /** Drains a request body publisher into a string for assertions. */
    private String requestBody(HttpRequest request) throws Exception {
        StringBuilder body = new StringBuilder();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(ByteBuffer item) {
                body.append(StandardCharsets.UTF_8.decode(item));
            }

            @Override
            public void onError(Throwable throwable) {
                throw new AssertionError(throwable);
            }

            @Override
            public void onComplete() {
            }
        });
        return body.toString();
    }
    @Test void rejectsInvalidSummaryAndTagShapes() {
        var client = new OpenAiCompatibleLlmClient(properties(), objectMapper, mock(HttpClient.class));
        assertThatThrownBy(()->client.parseSummaryJson("{\"summary\":123,\"tags\":[\"one\",\"two\",\"three\"]}"))
            .isInstanceOf(LlmException.class);
        assertThatThrownBy(()->client.parseSummaryJson("{\"summary\":\"S\",\"tags\":[\"one\",\"one\",\"two\"]}"))
            .isInstanceOf(LlmException.class);
        assertThatThrownBy(()->client.parseSummaryJson("{\"summary\":\"S\",\"tags\":[\"one\",\"two\"]}"))
            .isInstanceOf(LlmException.class);
    }
    @Test void rejectsPlaintextCredentialAndEmbeddedUrlSecrets() {
        assertThatThrownBy(()->new LlmProperties(true,"fake","http://example.invalid","mock",1000,false,1,0,0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new LlmProperties(true,"fake","https://example.invalid/v1?q=x","mock",1000,false,1,0,0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new LlmProperties(false,"","http://127.0.0.1:12345","local",1000,false,1,0,0).isConfigured()).isFalse();
    }
    @Test void oversizedProviderReplyDoesNotRetry() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        when(httpClient.send(any(HttpRequest.class), any()))
                .thenThrow(new java.io.IOException(new BoundedLlmBodyHandler.ResponseTooLarge()));
        var client = new OpenAiCompatibleLlmClient(properties(),objectMapper,httpClient);
        assertThatThrownBy(()->client.summarize("Title","content")).isInstanceOf(LlmException.class)
                .hasMessageContaining("byte limit");
        verify(httpClient,times(1)).send(any(HttpRequest.class),any());
    }
}
