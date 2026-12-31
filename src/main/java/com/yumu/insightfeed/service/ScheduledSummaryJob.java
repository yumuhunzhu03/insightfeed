package com.yumu.insightfeed.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** A separate backlog consumer: never depends on newly fetched articles. */
@Component
@ConditionalOnProperty(name = "insightfeed.llm.scheduling-enabled", havingValue = "true")
public class ScheduledSummaryJob {
    private static final Logger log = LoggerFactory.getLogger(ScheduledSummaryJob.class);
    private final SummaryService summaryService;
    public ScheduledSummaryJob(SummaryService summaryService) {
        this.summaryService = summaryService;
    }
    @Scheduled(fixedDelayString = "${insightfeed.llm.queue-delay-ms:60000}")
    public void enrichBacklog() {
        var result = summaryService.enrichMissing();
        log.info("Summary backlog: attempted={}, succeeded={}, failed={}, skipped={}",
                result.attempted(), result.succeeded(), result.failed(), result.skipped());
    }
}
