package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.FetchProperties;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One request, one validated DNS snapshot. Host/SNI and TLS verification
 * remain the original URI host; other DNS lookups are forbidden. */
final class PinnedFeedTransport {
    private static final ScheduledExecutorService DEADLINES =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "feed-deadline"); t.setDaemon(true); return t;
            });

    record Response(int status, String location, InputStream body) {}

    static Response get(FeedUrlValidator.ValidatedTarget target, FetchProperties properties, long remainingMillis)
            throws IOException {
        String expected = canonical(target.uri().getHost());
        DnsResolver pinned = new DnsResolver() {
            @Override public InetAddress[] resolve(String host) throws UnknownHostException {
                if (!expected.equals(canonical(host))) throw new UnknownHostException("Unvalidated host");
                return target.addresses().clone();
            }
            @Override public String resolveCanonicalHostname(String host) throws UnknownHostException {
                if (!expected.equals(canonical(host))) throw new UnknownHostException("Unvalidated host");
                return host;
            }
        };
        var manager = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(pinned)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.ofMilliseconds(Math.min(remainingMillis, properties.connectTimeoutMs())))
                        .setSocketTimeout(Timeout.ofMilliseconds(Math.min(remainingMillis, properties.readTimeoutMs()))).build())
                .build();
        CloseableHttpClient client = HttpClients.custom().setConnectionManager(manager)
                .disableRedirectHandling().disableAutomaticRetries()
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.ofMilliseconds(Math.min(remainingMillis, properties.readTimeoutMs()))).build())
                .build();
        HttpGet request = new HttpGet(target.uri());
        request.setHeader("User-Agent", properties.userAgent());
        request.setHeader("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml");
        ScheduledFuture<?> deadline = DEADLINES.schedule(request::cancel,
                remainingMillis, TimeUnit.MILLISECONDS);
        try {
            CloseableHttpResponse response = client.execute(request);
            String location = response.getFirstHeader("Location") == null ? null :
                    response.getFirstHeader("Location").getValue();
            InputStream stream = response.getEntity() == null ? InputStream.nullInputStream() :
                    response.getEntity().getContent();
            return new Response(response.getCode(), location, new FilterInputStream(stream) {
                @Override public void close() throws IOException {
                    // Closing an Apache entity can consume its unread body.
                    // This transport never reuses the connection: cancel it first
                    // (also on cap/error/redirect), then close immediately.
                    try {
                        request.cancel();
                        try { response.close(org.apache.hc.core5.io.CloseMode.IMMEDIATE); }
                        finally { client.close(org.apache.hc.core5.io.CloseMode.IMMEDIATE); }
                    } finally { deadline.cancel(false); }
                }
            });
        } catch (IOException | RuntimeException e) {
            try {
                request.cancel();
                client.close(org.apache.hc.core5.io.CloseMode.IMMEDIATE);
            } finally { deadline.cancel(false); }
            throw e;
        }
    }
    private static String canonical(String host) {
        return host.toLowerCase(java.util.Locale.ROOT).replace("[", "").replace("]", "").replaceAll("[.]$", "");
    }
}
