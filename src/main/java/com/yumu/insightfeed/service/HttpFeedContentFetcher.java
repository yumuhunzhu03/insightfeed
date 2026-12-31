package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.FetchProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

/**
 * Downloads RSS feeds over HTTP with strict timeouts, so one slow or
 * broken feed can never hang the whole fetching run.
 *
 * <p>SSRF hardening: every URL — the stored source URL and each
 * redirect target — passes {@link FeedUrlValidator#validateForFetch}
 * (http/https only, no credentials, host must resolve exclusively to
 * public addresses) immediately before it is requested. Redirects are
 * followed manually (at most {@code insightfeed.fetch.max-redirects},
 * default 3) precisely so each hop can be re-validated; the JDK
 * client's automatic redirect following would skip that check.
 *
 * <p>The body is streamed and aborted as soon as it exceeds
 * {@code insightfeed.fetch.max-feed-bytes} (default 5 MB) — an
 * oversized or endless body is never fully materialized first.
 *
 * <p>Error messages identify the target by scheme and host only, never
 * by full URL, so credentials or query strings cannot leak into logs.
 */
@Component
public class HttpFeedContentFetcher implements FeedContentFetcher {

    private final FetchProperties properties;
    private final FeedUrlValidator urlValidator;
    private final HttpClient httpClient;

    @Autowired
    public HttpFeedContentFetcher(FetchProperties properties, FeedUrlValidator urlValidator) {
        this(properties, urlValidator, null);
    }

    /** Package-private so tests can inject a stubbed HttpClient. */
    HttpFeedContentFetcher(FetchProperties properties, FeedUrlValidator urlValidator,
                           HttpClient httpClient) {
        this.properties = properties;
        this.urlValidator = urlValidator;
        this.httpClient = httpClient;
    }

    @Override
    public InputStream fetch(String url) throws IOException {
        return fetch(url, Long.MAX_VALUE);
    }

    @Override public InputStream fetch(String url, long runDeadlineNanos) throws IOException {
        long deadline = Math.min(runDeadlineNanos, System.nanoTime() + Duration.ofMillis(properties.readTimeoutMs()).toNanos());
        URI current = httpClient == null ? urlValidator.validateForStorage(url) : urlValidator.validateForFetch(url);
        Set<String> visited = new HashSet<>();
        int redirects = 0;
        while (true) {
            if (System.nanoTime() >= deadline) throw new IOException("Feed download deadline exceeded");
            if (!visited.add(current.toString())) {
                throw new IOException("Feed redirect loop detected at " + describe(current));
            }
            PinnedFeedTransport.Response response = send(current, deadline);
            int status = response.status();
            if (isRedirect(status)) {
                String location = response.location();
                closeQuietly(response.body());
                if (location == null || location.isBlank()) {
                    throw new IOException("Feed redirect without a Location header from "
                            + describe(current));
                }
                if (redirects >= properties.maxRedirects()) {
                    throw new IOException("Feed redirected more than "
                            + properties.maxRedirects() + " times from " + describe(current));
                }
                redirects++;
                // Resolve relative redirects, then re-validate the target
                // from scratch: a public feed must not bounce us inside.
                URI next = current.resolve(location.trim());
                current = httpClient == null ? urlValidator.validateForStorage(next.toString())
                        : urlValidator.validateForFetch(next);
                continue;
            }
            if (status != 200) {
                closeQuietly(response.body());
                throw new IOException("Feed request failed with HTTP " + status
                        + " from " + describe(current));
            }
            return new ByteArrayInputStream(readCapped(response.body(), current));
        }
    }

    private PinnedFeedTransport.Response send(URI uri, long deadline) throws IOException {
        if (httpClient == null) {
            long remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            var validated = urlValidator.resolveTarget(uri, remaining);
            remaining = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) throw new IOException("Feed download deadline exceeded");
            return PinnedFeedTransport.get(validated, properties, remaining);
        }
        // Existing unit test seam; real traffic always uses the pinned transport.
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(properties.readTimeoutMs()))
                .header("User-Agent", properties.userAgent())
                .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml")
                .GET()
                .build();
        try {
            var response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            return new PinnedFeedTransport.Response(response.statusCode(),
                    response.headers().firstValue("Location").orElse(null), response.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching feed from " + describe(uri), e);
        }
    }

    /**
     * Reads the body as a stream, aborting the moment it grows past the
     * configured cap. At most {@code cap + 1} bytes are ever read.
     */
    private byte[] readCapped(InputStream body, URI uri) throws IOException {
        long cap = properties.maxFeedBytes();
        try (InputStream in = body) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            long total = 0;
            while (true) {
                // Never ask for more than cap+1 bytes in total, so an
                // oversized body is detected without buffering it all.
                int chunkSize = (int) Math.min(8192, cap - total + 1);
                byte[] buffer = new byte[chunkSize];
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                total += read;
                if (total > cap) {
                    throw new IOException("Feed is larger than " + cap
                            + " bytes from " + describe(uri));
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303
                || status == 307 || status == 308;
    }

    /** Scheme + host (+port) only: safe for logs and API error strings. */
    private static String describe(URI uri) {
        StringBuilder description = new StringBuilder()
                .append(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() != -1) {
            description.append(':').append(uri.getPort());
        }
        return description.toString();
    }

    private static void closeQuietly(InputStream body) {
        if (body != null) {
            try {
                body.close();
            } catch (IOException ignored) {
                // Best effort: we are already handling a redirect/error.
            }
        }
    }
}
