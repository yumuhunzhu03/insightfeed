package com.yumu.insightfeed.service;

import com.yumu.insightfeed.dto.FetchResultResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Hourly background fetching of all enabled sources.
 *
 * <p>The schedule is configurable via {@code insightfeed.fetch.cron}
 * (default: top of every hour) and the whole job can be switched off with
 * {@code insightfeed.fetch.scheduling-enabled=false} — tests do exactly
 * that, so no background fetching happens while they run.
 */
@Component
@ConditionalOnProperty(name = "insightfeed.fetch.scheduling-enabled",
        havingValue = "true", matchIfMissing = false)
public class ScheduledFetchJob {

    private static final Logger log = LoggerFactory.getLogger(ScheduledFetchJob.class);

    private final RssFetchService fetchService;

    public ScheduledFetchJob(RssFetchService fetchService) {
        this.fetchService = fetchService;
    }

    @Scheduled(cron = "${insightfeed.fetch.cron:0 0 * * * *}")
    public void fetchAllEnabledSources() {
        List<FetchResultResponse> results = fetchService.fetchAllEnabled();
        int newArticles = results.stream().mapToInt(FetchResultResponse::newCount).sum();
        long failures = results.stream().filter(r -> r.error() != null).count();
        log.info("Scheduled fetch finished: {} sources, {} new articles, {} failures",
                results.size(), newArticles, failures);
    }
}
