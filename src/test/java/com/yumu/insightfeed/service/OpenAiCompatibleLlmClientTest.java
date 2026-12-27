package com.yumu.insightfeed.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumu.insightfeed.config.LlmProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
                "deepseek-chat", 30_000, true, 20);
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
    void summarizeToleratesCodeFencedJson() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        OpenAiCompatibleLlmClient client = clientReturning(200, chatResponse(
                "```json\n{\"summary\":\"A summary.\",\"tags\":[\"tech\"]}\n```"), httpClient);

        LlmClient.LlmSummary result = client.summarize("Title", null);

        assertThat(result.summary()).isEqualTo("A summary.");
        assertThat(result.tags()).containsExactly("tech");
    }

    @Test
    void parseNormalizesCapsAndDedupesTags() {
        OpenAiCompatibleLlmClient client =
                new OpenAiCompatibleLlmClient(properties(), objectMapper, mock(HttpClient.class));

        LlmClient.LlmSummary result = client.parseSummaryJson(
                "{\"summary\":\"  Spaced   summary.  \",\"tags\":"
                        + "[\"Machine Learning\",\"machine learning\",\"AI,Agents\",\"extra\",\"fourth\"]}");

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

        assertThatThrownBy(() -> client.parseSummaryJson("{\"tags\":[\"ai\"]}"))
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
}
