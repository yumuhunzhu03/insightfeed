package com.yumu.insightfeed.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Bounds successful OR error response bytes, including a slow body after headers. */
final class BoundedLlmBodyHandler implements HttpResponse.BodyHandler<String> {
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    private static final ScheduledThreadPoolExecutor TIMER = new ScheduledThreadPoolExecutor(1, task -> {
        var t = new Thread(task, "llm-body-deadline"); t.setDaemon(true); return t;
    });
    static { TIMER.setRemoveOnCancelPolicy(true); }
    static final class ResponseTooLarge extends IOException {
        ResponseTooLarge() { super("LLM response exceeds byte limit"); }
    }
    private final long deadlineNanos;
    BoundedLlmBodyHandler(long deadlineNanos) { this.deadlineNanos = deadlineNanos; }
    @Override public HttpResponse.BodySubscriber<String> apply(HttpResponse.ResponseInfo info) {
        var subscriber = new Subscriber(deadlineNanos);
        if (info.headers().firstValueAsLong("Content-Length").orElse(0) > MAX_RESPONSE_BYTES)
            subscriber.fail(new ResponseTooLarge());
        return subscriber;
    }

    static final class Subscriber implements HttpResponse.BodySubscriber<String> {
        private final CompletableFuture<String> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final long deadlineNanos;
        private Flow.Subscription subscription;
        private ScheduledFuture<?> timeout;
        private boolean ended;
        Subscriber(long deadlineNanos) { this.deadlineNanos = deadlineNanos; }
        @Override public CompletionStage<String> getBody() { return result; }
        @Override public synchronized void onSubscribe(Flow.Subscription s) {
            if (subscription != null || result.isDone()) { s.cancel(); return; }
            subscription = s;
            long remaining = deadlineNanos - System.nanoTime();
            if (remaining <= 0) { fail(new HttpTimeoutException("LLM body deadline exceeded")); return; }
            timeout = TIMER.schedule(() -> fail(new HttpTimeoutException("LLM body deadline exceeded")),
                    remaining, TimeUnit.NANOSECONDS);
            s.request(1);
        }
        @Override public synchronized void onNext(List<ByteBuffer> parts) {
            if (result.isDone()) return;
            if (System.nanoTime() >= deadlineNanos) {
                fail(new HttpTimeoutException("LLM body deadline exceeded")); return;
            }
            for (var part : parts) {
                if (part.remaining() > MAX_RESPONSE_BYTES - bytes.size()) {
                    fail(new ResponseTooLarge()); return;
                }
                byte[] chunk = new byte[part.remaining()];
                part.get(chunk); bytes.writeBytes(chunk);
            }
            subscription.request(1);
        }
        @Override public synchronized void onError(Throwable error) { fail(error); }
        @Override public synchronized void onComplete() {
            if (System.nanoTime() >= deadlineNanos) {
                fail(new HttpTimeoutException("LLM body deadline exceeded")); return;
            }
            if (ended) return;
            ended = true;
            if (timeout != null) timeout.cancel(false);
            result.complete(bytes.toString(StandardCharsets.UTF_8));
        }
        synchronized void fail(Throwable error) {
            if (ended) return;
            ended = true;
            if (timeout != null) timeout.cancel(false);
            try { if (subscription != null) subscription.cancel(); }
            finally { result.completeExceptionally(error); }
        }
    }
}
