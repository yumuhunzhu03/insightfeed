package com.yumu.insightfeed.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Downloads RSS feeds over HTTP with strict timeouts, so one slow or
 * broken feed can never hang the whole fetching run.
 *
 * <p>The body is read fully into memory (feeds are small) and capped at
 * {@link #MAX_FEED_BYTES}; anything larger is rejected instead of being
 * parsed. Timeouts and the User-Agent are configurable via
 * {@code insightfeed.fetch.*} in application.yml.
 */
@Component
public class HttpFeedContentFetcher implements FeedContentFetcher {

    /** Safety cap: real RSS feeds are far smaller than 5 MB. */
    static final int MAX_FEED_BYTES = 5 * 1024 * 1024;

    private final HttpClient httpClient;
    private final Duration requestTimeout;
    private final String userAgent;

    public HttpFeedContentFetcher(
            @Value("${insightfeed.fetch.connect-timeout-ms:5000}") long connectTimeoutMs,
            @Value("${insightfeed.fetch.read-timeout-ms:10000}") long readTimeoutMs,
            @Value("${insightfeed.fetch.user-agent:InsightFeed/0.1 (+https://github.com/yumuhunzhu03/insightfeed)}")
            String userAgent) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        this.requestTimeout = Duration.ofMillis(readTimeoutMs);
        this.userAgent = userAgent;
    }

    @Override
    public InputStream fetch(String url) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(requestTimeout)
                .header("User-Agent", userAgent)
                .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml")
                .GET()
                .build();
        HttpResponse<byte[]> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching feed: " + url, e);
        }
        if (response.statusCode() != 200) {
            throw new IOException("Feed request failed with HTTP " + response.statusCode() + ": " + url);
        }
        byte[] body = response.body();
        if (body.length > MAX_FEED_BYTES) {
            throw new IOException("Feed is too large (" + body.length + " bytes): " + url);
        }
        return new ByteArrayInputStream(body);
    }
}
