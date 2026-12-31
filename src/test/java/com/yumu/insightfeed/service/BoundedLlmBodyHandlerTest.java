package com.yumu.insightfeed.service;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class BoundedLlmBodyHandlerTest {
    private static Flow.Subscription subscription(AtomicBoolean cancelled) {
        return new Flow.Subscription() {
            public void request(long n) {}
            public void cancel() { cancelled.set(true); }
        };
    }
    @Test void rejectsOversizedBodyBeforeAccumulatingIt() throws Exception {
        var body = new BoundedLlmBodyHandler.Subscriber(System.nanoTime()+TimeUnit.SECONDS.toNanos(3));
        var cancelled = new AtomicBoolean();
        body.onSubscribe(subscription(cancelled));
        body.onNext(List.of(ByteBuffer.allocate(BoundedLlmBodyHandler.MAX_RESPONSE_BYTES+1)));
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().get(1,TimeUnit.SECONDS))
                .hasCauseInstanceOf(java.io.IOException.class);
        assertThat(cancelled).isTrue();
    }
    @Test void cancelsBodyThatStallsAfterHeadersWithoutMoreBytes() {
        var body = new BoundedLlmBodyHandler.Subscriber(System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(60));
        var cancelled = new AtomicBoolean();
        body.onSubscribe(subscription(cancelled));
        body.onNext(List.of(ByteBuffer.wrap(new byte[]{1})));
        assertThatThrownBy(() -> body.getBody().toCompletableFuture().get(2,TimeUnit.SECONDS))
                .hasCauseInstanceOf(java.net.http.HttpTimeoutException.class);
        assertThat(cancelled).isTrue();
    }
    @Test void completesSmallUtf8Body() throws Exception {
        var body = new BoundedLlmBodyHandler.Subscriber(System.nanoTime()+TimeUnit.SECONDS.toNanos(3));
        body.onSubscribe(subscription(new AtomicBoolean()));
        body.onNext(List.of(ByteBuffer.wrap("ok".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        body.onComplete();
        assertThat(body.getBody().toCompletableFuture().get()).isEqualTo("ok");
    }
}
