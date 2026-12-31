package com.yumu.insightfeed.service;

import com.yumu.insightfeed.model.Article;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Keep optional LLM calls off the RSS fetch response path. Pending articles remain durable. */
@Component
public class SummaryAutoEnrichmentDispatcher {
    private static final Logger log = LoggerFactory.getLogger(SummaryAutoEnrichmentDispatcher.class);
    private final SummaryService summary;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), r -> new Thread(r, "auto-summary"), new ThreadPoolExecutor.AbortPolicy());
    public SummaryAutoEnrichmentDispatcher(SummaryService summary) { this.summary = summary; }
    public void dispatch(List<Article> candidates) {
        if (candidates.isEmpty() || !summary.isAutoEnrichEnabled()) return;
        List<Article> immutable = List.copyOf(candidates.subList(0, Math.min(100, candidates.size())));
        try { worker.execute(() -> {
            try { summary.enrichNewArticles(immutable); }
            catch (RuntimeException failure) { log.warn("Post-fetch auto-enrichment failed; pending articles retained"); }
        }); }
        catch (RejectedExecutionException busy) { log.warn("Auto-enrichment queue full; pending articles retained for explicit backlog processing"); }
    }
    @PreDestroy public void close() { worker.shutdownNow(); }
}
