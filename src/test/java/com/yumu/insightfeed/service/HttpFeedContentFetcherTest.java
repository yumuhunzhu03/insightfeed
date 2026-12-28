package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.FetchProperties;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Feed downloader tests, fully offline: HttpClient is mocked and DNS
 * is a fake resolver, so redirects, SSRF blocking and the streaming
 * size cap are exercised without any network.
 */
class HttpFeedContentFetcherTest {

    private static FetchProperties properties(long maxFeedBytes, int maxRedirects) {
        return new FetchProperties(5_000, 10_000, "test-agent", false,
                maxRedirects, maxFeedBytes);
    }

    private static FeedUrlValidator validator() {
        Map<String, String> dns = Map.of(
                "feeds.example.com", "93.184.216.34",
                "cdn.example.com", "93.184.216.35");
        return new FeedUrlValidator(properties(5_242_880, 3), host -> {
            String ip = dns.get(host);
            if (ip == null) {
                throw new java.net.UnknownHostException(host);
            }
            return new InetAddress[]{InetAddress.getByName(ip)};
        });
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<InputStream> response(int status, String location,
                                                      InputStream body) {
        HttpResponse<InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        Map<String, List<String>> headers = location == null
                ? Map.of() : Map.of("Location", List.of(location));
        when(response.headers()).thenReturn(HttpHeaders.of(headers, (name, value) -> true));
        return response;
    }

    private static InputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static HttpFeedContentFetcher fetcher(HttpClient httpClient,
                                                  FetchProperties properties) {
        return new HttpFeedContentFetcher(properties, validator(), httpClient);
    }

    @Test
    @SuppressWarnings("unchecked")
    void fetchesPublicFeed() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> ok = response(200, null, stream("<rss/>"));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(ok);

        try (InputStream in = fetcher(httpClient, properties(5_242_880, 3))
                .fetch("https://feeds.example.com/rss.xml")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("<rss/>");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void followsRedirectToAnotherPublicHost() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> redirect =
                response(302, "https://cdn.example.com/rss.xml", stream(""));
        HttpResponse<InputStream> ok = response(200, null, stream("<rss>ok</rss>"));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(redirect, ok);

        try (InputStream in = fetcher(httpClient, properties(5_242_880, 3))
                .fetch("https://feeds.example.com/rss.xml")) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("<rss>ok</rss>");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void redirectToPrivateAddressIsBlocked() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> redirect = response(
                302, "http://169.254.169.254/latest/meta-data/", stream(""));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(redirect);

        assertThatThrownBy(() -> fetcher(httpClient, properties(5_242_880, 3))
                .fetch("https://feeds.example.com/rss.xml"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("non-public");
        // The metadata endpoint itself was never requested: only the
        // initial public URL went out.
        verify(httpClient).send(any(HttpRequest.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void tooManyRedirectsAreRejected() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> r1 = response(302, "https://cdn.example.com/a.xml", stream(""));
        HttpResponse<InputStream> r2 = response(302, "https://feeds.example.com/b.xml", stream(""));
        HttpResponse<InputStream> r3 = response(302, "https://cdn.example.com/c.xml", stream(""));
        HttpResponse<InputStream> r4 = response(302, "https://feeds.example.com/d.xml", stream(""));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(r1, r2, r3, r4);

        assertThatThrownBy(() -> fetcher(httpClient, properties(5_242_880, 3))
                .fetch("https://feeds.example.com/rss.xml"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("redirected more than 3 times");
    }

    @Test
    @SuppressWarnings("unchecked")
    void privateSourceUrlNeverReachesTheNetwork() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);

        assertThatThrownBy(() -> fetcher(httpClient, properties(5_242_880, 3))
                .fetch("http://127.0.0.1:8080/admin"))
                .isInstanceOf(IOException.class);
        verify(httpClient, never()).send(any(HttpRequest.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void oversizeBodyIsAbortedWhileStreaming() throws Exception {
        long cap = 1024;
        AtomicLong bytesRead = new AtomicLong();
        InputStream endless = new InputStream() {
            @Override
            public int read() {
                bytesRead.incrementAndGet();
                return 'x';
            }

            @Override
            public int read(byte[] buffer, int offset, int length) {
                bytesRead.addAndGet(length);
                java.util.Arrays.fill(buffer, offset, offset + length, (byte) 'x');
                return length;
            }
        };
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> ok = response(200, null, endless);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(ok);

        assertThatThrownBy(() -> fetcher(httpClient, properties(cap, 3))
                .fetch("https://feeds.example.com/huge.xml"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("larger than 1024 bytes");
        // Aborted as soon as the cap was crossed, not after buffering
        // the whole (endless) body.
        assertThat(bytesRead.get()).isLessThanOrEqualTo(cap + 1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void httpErrorIsReportedWithHostOnly() throws Exception {
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<InputStream> error = response(503, null, stream("down"));
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenReturn(error);

        assertThatThrownBy(() -> fetcher(httpClient, properties(5_242_880, 3))
                .fetch("https://feeds.example.com/rss.xml?token=secret"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("HTTP 503")
                .hasMessageNotContaining("secret");
    }
}
