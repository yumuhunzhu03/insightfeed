package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.dto.EnrichmentStatsResponse;
import com.yumu.insightfeed.dto.EnrichResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.SummaryStatus;
import com.yumu.insightfeed.repository.ArticleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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
 *       batch; only eligible definite failures can be retried. Unknown outcomes are parked.</li>
 * </ul>
 *
 * <p><b>Observability.</b> Every enrichment call records its outcome on
 * the article (Flyway V4): {@code summaryStatus}
 * (PENDING/SUCCEEDED/FAILED), {@code summaryAttempts} (one per enrich
 * call for that article — HTTP retries inside the client do not count),
 * the last sanitized error, model, prompt version, provider token
 * usage and {@code summarizedAt}. The disabled/no-key path and
 * already-summarized skips never touch this metadata.
 * {@link #enrichmentStats()} aggregates it for the stats endpoint.
 *
 * <p>Not {@code @Transactional} at the method level: LLM HTTP calls must
 * not hold a database transaction open. Each article is saved in its
 * own repository transaction.
 */
@Service
public class SummaryService {

    private static final Logger log = LoggerFactory.getLogger(SummaryService.class);

    /** Cap for the stored last-error message. */
    static final int MAX_LAST_ERROR_LENGTH = 512;
    static final int MAX_ARTICLE_ATTEMPTS = 3;

    private final ArticleRepository articleRepository;
    private final LlmClient llmClient;
    private final LlmProperties properties;
    private final Clock clock;
    private final AtomicBoolean disabledWarningLogged = new AtomicBoolean();

    public SummaryService(ArticleRepository articleRepository,
                          LlmClient llmClient,
                          LlmProperties properties,
                          Clock clock) {
        this.articleRepository = articleRepository;
        this.llmClient = llmClient;
        this.properties = properties;
        this.clock = clock;
    }

    public boolean isEnabled() {
        return properties.isConfigured();
    }
    public boolean isAutoEnrichEnabled() { return isEnabled() && properties.autoEnrich(); }

    /**
     * Enriches up to {@code batch-limit} articles that have no summary
     * yet, oldest fetched first. Manual-trigger entry point.
     */
    public EnrichResultResponse enrichMissing() {
        if (!isEnabled()) {
            logDisabledOnce();
            return EnrichResultResponse.disabledResult();
        }
        articleRepository.reconcileExpiredClaims(clock.instant(), SummaryStatus.UNCERTAIN);
        List<Article> missing = articleRepository.findEligibleSummaries(clock.instant(), MAX_ARTICLE_ATTEMPTS,
                SummaryStatus.PENDING, SummaryStatus.FAILED, PageRequest.of(0, properties.batchLimit()));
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
        return articleRepository.findWithSourceById(articleId).orElseThrow();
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
            Outcome outcome = enrichOne(article);
            if (outcome == Outcome.SKIPPED) skipped++;
            else {
                attempted++;
                if (outcome == Outcome.SUCCESS) succeeded++; else failed++;
            }
        }
        return new EnrichResultResponse(attempted, succeeded, failed, skipped, false);
    }

    /**
     * Aggregate enrichment observability: counts by status, attempt and
     * token totals, and the most recent successful summary time.
     */
    public EnrichmentStatsResponse enrichmentStats() {
        long pending = 0;
        long succeeded = 0;
        long failed = 0;
        long exhausted = 0, uncertain = 0;
        for (ArticleRepository.StatusCount row : articleRepository.countBySummaryStatus()) {
            switch (row.getStatus()) {
                case PENDING -> pending = row.getCount();
                case SUCCEEDED -> succeeded = row.getCount();
                case FAILED -> failed = row.getCount();
                case EXHAUSTED -> exhausted = row.getCount();
                case UNCERTAIN -> uncertain = row.getCount();
            }
        }
        ArticleRepository.EnrichmentTotals totals = articleRepository.enrichmentTotals();
        return new EnrichmentStatsResponse(pending, succeeded, failed, exhausted, uncertain,
                totals.getTotalAttempts() + articleRepository.recoveredAttemptTotal(), totals.getTotalPromptTokens(),
                totals.getTotalCompletionTokens(), totals.getLastSummarizedAt());
    }

    /**
     * Enriches a single article and records the outcome metadata.
     * Returns false on any LLM failure, leaving the summary null (and
     * status FAILED) so a later batch retries it. Each call counts as
     * exactly one attempt, however many HTTP retries happened inside.
     */
    private enum Outcome { SUCCESS, FAILED, SKIPPED }

    private Outcome enrichOne(Article candidate) {
        if (hasSummary(candidate)) return Outcome.SKIPPED;
        java.time.Instant now = clock.instant();
        // Atomic conditional claim across callers and replicas, no DB transaction during HTTP.
        articleRepository.reconcileExpiredClaims(now, SummaryStatus.UNCERTAIN);
        String claimId = java.util.UUID.randomUUID().toString();
        if (articleRepository.claimSummary(candidate.getId(), now,
                now.plusSeconds(1800), MAX_ARTICLE_ATTEMPTS, claimId, SummaryStatus.PENDING,
                SummaryStatus.FAILED) != 1) return Outcome.SKIPPED;
        Article article;
        try { article = articleRepository.findWithSourceById(candidate.getId()).orElseThrow(); }
        catch (RuntimeException storageFailure) {
            log.warn("Could not reload article {} after claiming; lease reconciliation required", candidate.getId());
            return Outcome.FAILED;
        }
        if (!claimId.equals(article.getSummaryClaimId())) return Outcome.SKIPPED;
        try (var context = new LlmRequestContext(article.getId(), claimId)) {
            LlmClient.LlmSummary result = llmClient.summarize(article.getTitle(), article.getContent());
            article.setAiSummary(result.summary());
            article.setTags(normalizeTags(result.tags()));
            article.setSummaryStatus(SummaryStatus.SUCCEEDED);
            article.setSummaryLastError(null);
            String model = result.model() != null ? result.model() : properties.model();
            article.setSummaryModel(model.substring(0, Math.min(model.length(), 128)));
            article.setSummaryPromptVersion(result.promptVersion() != null
                    ? result.promptVersion() : LlmClient.PROMPT_VERSION);
            article.setPromptTokens(result.promptTokens());
            article.setCompletionTokens(result.completionTokens());
            article.setSummarizedAt(clock.instant());
            article.setSummaryClaimUntil(null);
            article.setSummaryNextRetryAt(null);
        } catch (LlmBudgetUnavailableException limit) {
            // Local budget/concurrency refusal is not a provider attempt. Prevent queue starvation.
            article.setSummaryAttempts(Math.max(0, article.getSummaryAttempts() - 1));
            article.setSummaryClaimUntil(null);
            article.setSummaryNextRetryAt(clock.instant().plusSeconds(300));
            try { articleRepository.save(article); }
            catch (RuntimeException stale) { log.warn("Failed to release summary claim for {}", article.getId()); }
            return Outcome.SKIPPED;
        } catch (LlmOutcomeUnknownException e) {
            article.setAiSummary(null);
            article.setTags(Set.of());
            article.setSummaryStatus(SummaryStatus.UNCERTAIN);
            article.setSummaryClaimUntil(null);
            article.setSummaryNextRetryAt(null);
            article.setSummaryLastError("LLM request outcome not confirmed; check request ledger");
            try { articleRepository.save(article); }
            catch (RuntimeException storageFailure) { log.warn("Failed to park uncertain article {}", article.getId()); }
            return Outcome.FAILED;
        } catch (RuntimeException e) {
            article.setAiSummary(null);
            article.setTags(Set.of());
            article.setSummaryStatus(article.getSummaryAttempts() >= MAX_ARTICLE_ATTEMPTS
                    ? SummaryStatus.EXHAUSTED : SummaryStatus.FAILED);
            article.setSummaryLastError(sanitizeError(e));
            article.setSummaryModel(properties.model().substring(0, Math.min(properties.model().length(), 128)));
            article.setSummaryPromptVersion(LlmClient.PROMPT_VERSION);
            article.setSummaryClaimUntil(null);
            article.setSummaryNextRetryAt(article.getSummaryStatus() == SummaryStatus.EXHAUSTED ? null :
                    clock.instant().plusSeconds(300L << Math.min(6, article.getSummaryAttempts()-1)));
            try { articleRepository.save(article); }
            catch (RuntimeException stale) { log.warn("Failed to record summary failure for {}", article.getId()); }
            log.warn("Failed to summarize article {}: {}", article.getId(), article.getSummaryLastError());
            return Outcome.FAILED;
        }
        try {
            articleRepository.save(article);
            return Outcome.SUCCESS;
        } catch (RuntimeException staleOrDatabaseFailure) {
            // Optimistic version prevents an expired claim from overwriting another result.
            // If storage fails, reconciliation parks the expired lease as UNCERTAIN.
            // The administrator must acknowledge unknown charges before requeueing.
            log.warn("Failed to store LLM outcome for article {}", article.getId());
            return Outcome.FAILED;
        }
    }

    /** Trim/lowercase/dedupe tags before storing them as a set. */
    private static Set<String> normalizeTags(List<String> tags) {
        Set<String> normalized = new LinkedHashSet<>();
        if (tags != null) {
            for (String tag : tags) {
                if (tag == null) {
                    continue;
                }
                String clean = tag.trim().toLowerCase(Locale.ROOT);
                if (!clean.isEmpty()) {
                    normalized.add(clean);
                }
            }
        }
        return normalized;
    }

    /**
     * Makes an error message safe to store: strips the configured API
     * key and anything key-shaped, collapses whitespace, caps length.
     * LlmException messages are key-free by construction; this is
     * defense in depth for unexpected runtime exceptions.
     */
    private String sanitizeError(RuntimeException e) {
        String message = e.getMessage();
        if (message == null || message.isBlank()) {
            message = e.getClass().getSimpleName();
        }
        String apiKey = properties.apiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            message = message.replace(apiKey, "[redacted]");
        }
        message = message
                .replaceAll("(?i)bearer\\s+\\S+", "Bearer [redacted]")
                .replaceAll("sk-[A-Za-z0-9_-]+", "[redacted]")
                .replaceAll("\\s+", " ")
                .trim();
        if (message.length() > MAX_LAST_ERROR_LENGTH) {
            message = message.substring(0, MAX_LAST_ERROR_LENGTH).trim();
        }
        return message;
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
