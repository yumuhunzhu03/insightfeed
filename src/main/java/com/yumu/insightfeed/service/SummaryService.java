package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.dto.EnrichResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.repository.ArticleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Fills in {@code aiSummary} + {@code tags} for articles via the LLM.
 *
 * <p>Cost and safety rules:
 * <ul>
 *   <li>Without an API key (or with {@code insightfeed.llm.enabled=false})
 *       every entry point is a no-op reporting {@code disabled}; the app
 *       runs fine and articles simply keep their excerpt.</li>
 *   <li>Articles that already have a summary are always skipped, so
 *       re-running enrichment never pays twice for the same article.</li>
 *   <li>Batch and post-fetch enrichment are capped at
 *       {@code insightfeed.llm.batch-limit} articles per run. For
 *       fetch-all the caller passes the whole run's new articles in
 *       one list, so the cap is a global budget across sources.</li>
 *   <li>One article failing (provider error, bad JSON) never aborts the
 *       batch; it stays summary-less and a later run can retry it.</li>
 * </ul>
 *
 * <p>Not {@code @Transactional} at the method level: LLM HTTP calls must
 * not hold a database transaction open. Each article is saved in its
 * own repository transaction.
 */
@Service
public class SummaryService {

    private static final Logger log = LoggerFactory.getLogger(SummaryService.class);

    private final ArticleRepository articleRepository;
    private final LlmClient llmClient;
    private final LlmProperties properties;
    private final AtomicBoolean disabledWarningLogged = new AtomicBoolean();

    public SummaryService(ArticleRepository articleRepository,
                          LlmClient llmClient,
                          LlmProperties properties) {
        this.articleRepository = articleRepository;
        this.llmClient = llmClient;
        this.properties = properties;
    }

    public boolean isEnabled() {
        return properties.isConfigured();
    }

    /**
     * Enriches up to {@code batch-limit} articles that have no summary
     * yet, oldest fetched first. Manual-trigger entry point.
     */
    public EnrichResultResponse enrichMissing() {
        if (!isEnabled()) {
            logDisabledOnce();
            return EnrichResultResponse.disabledResult();
        }
        List<Article> missing = articleRepository.findMissingSummaries(
                PageRequest.of(0, properties.batchLimit()));
        return enrichBatch(missing);
    }

    /**
     * Enriches newly fetched articles right after a fetch run, when
     * {@code auto-enrich} is on. At most {@code batch-limit} articles
     * from the given list are enriched, in list order — fetch-all
     * passes every source's new articles in one list, making the
     * limit a global per-run budget. Any remainder is picked up by
     * the next manual/scheduled enrichment.
     */
    public EnrichResultResponse enrichNewArticles(List<Article> newArticles) {
        if (!properties.autoEnrich() || newArticles.isEmpty()) {
            return new EnrichResultResponse(0, 0, 0, 0, !isEnabled());
        }
        if (!isEnabled()) {
            logDisabledOnce();
            return EnrichResultResponse.disabledResult();
        }
        List<Article> batch = newArticles.size() <= properties.batchLimit()
                ? newArticles
                : newArticles.subList(0, properties.batchLimit());
        EnrichResultResponse result = enrichBatch(batch);
        log.info("Auto-enrich after fetch: {} attempted, {} succeeded, {} failed",
                result.attempted(), result.succeeded(), result.failed());
        return result;
    }

    /**
     * Enriches one article by id and returns it (with its source loaded,
     * ready for DTO mapping). Already-enriched articles and the disabled
     * state return the article unchanged. 404 if it does not exist.
     */
    public Article enrichById(Long articleId) {
        Article article = articleRepository.findWithSourceById(articleId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Article not found: " + articleId));
        if (!isEnabled()) {
            logDisabledOnce();
            return article;
        }
        enrichOne(article);
        return article;
    }

    private EnrichResultResponse enrichBatch(List<Article> articles) {
        int attempted = 0;
        int succeeded = 0;
        int failed = 0;
        int skipped = 0;
        for (Article article : articles) {
            if (hasSummary(article)) {
                skipped++;
                continue;
            }
            attempted++;
            if (enrichOne(article)) {
                succeeded++;
            } else {
                failed++;
            }
        }
        return new EnrichResultResponse(attempted, succeeded, failed, skipped, false);
    }

    /**
     * Enriches a single article. Returns false on any LLM failure,
     * leaving the summary null so a later batch retries it.
     */
    private boolean enrichOne(Article article) {
        if (hasSummary(article)) {
            return true;
        }
        try {
            LlmClient.LlmSummary result =
                    llmClient.summarize(article.getTitle(), article.getContent());
            article.setAiSummary(result.summary());
            article.setTags(String.join(",", result.tags()));
            articleRepository.save(article);
            return true;
        } catch (RuntimeException e) {
            // Message is key-free by construction (see LlmException).
            log.warn("Failed to summarize article {}: {}", article.getId(), e.getMessage());
            return false;
        }
    }

    private boolean hasSummary(Article article) {
        return article.getAiSummary() != null && !article.getAiSummary().isBlank();
    }

    private void logDisabledOnce() {
        if (disabledWarningLogged.compareAndSet(false, true)) {
            log.info("LLM summarization disabled (no API key configured or "
                    + "insightfeed.llm.enabled=false); articles keep excerpts only");
        }
    }
}
