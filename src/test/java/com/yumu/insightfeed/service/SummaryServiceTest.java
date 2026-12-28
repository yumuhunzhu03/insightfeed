package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.dto.EnrichmentStatsResponse;
import com.yumu.insightfeed.dto.EnrichResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.SummaryStatus;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Enrichment logic against H2 with a stubbed {@link LlmClient} —
 * no network, no real API key.
 */
@SpringBootTest
class SummaryServiceTest {

    @Autowired
    private FeedSourceRepository sourceRepository;

    @Autowired
    private ArticleRepository articleRepository;

    private FeedSource source;

    @BeforeEach
    void setUp() {
        articleRepository.deleteAll();
        sourceRepository.deleteAll();
        source = sourceRepository.save(
                new FeedSource("Sample Tech Feed", "https://example.com/rss.xml", "tech"));
    }

    private Article saveArticle(String slug, String aiSummary) {
        Article article = new Article(source, "Title " + slug,
                "https://example.com/" + slug, "hash-" + slug);
        article.setContent("Content about " + slug);
        article.setAiSummary(aiSummary);
        return articleRepository.save(article);
    }

    private LlmProperties properties(String apiKey, boolean autoEnrich, int batchLimit) {
        return new LlmProperties(true, apiKey, "https://api.deepseek.com",
                "deepseek-chat", 30_000, autoEnrich, batchLimit, 2, 500);
    }

    private static final Instant NOW = Instant.parse("2026-12-28T09:00:00Z");

    private SummaryService service(LlmClient client, LlmProperties properties) {
        return new SummaryService(articleRepository, client, properties,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void enrichMissingSavesSummaryAndTags() {
        saveArticle("a", null);
        saveArticle("b", null);
        LlmClient stub = (title, content) ->
                new LlmClient.LlmSummary("Summary of " + title, List.of("ai", "tech", "news"));

        EnrichResultResponse result =
                service(stub, properties("sk-fake", true, 20)).enrichMissing();

        assertThat(result.disabled()).isFalse();
        assertThat(result.attempted()).isEqualTo(2);
        assertThat(result.succeeded()).isEqualTo(2);
        assertThat(result.failed()).isZero();
        // Tags are a lazy collection: load them via the fetch query.
        assertThat(articleRepository.findAll().stream()
                .map(a -> articleRepository.findWithSourceById(a.getId()).orElseThrow())
                .toList())
                .allSatisfy(article -> {
                    assertThat(article.getAiSummary()).startsWith("Summary of Title");
                    assertThat(article.getTags()).containsExactlyInAnyOrder("ai", "tech", "news");
                });
    }

    @Test
    void alreadyEnrichedArticlesAreSkipped() {
        saveArticle("done", "Existing summary.");
        saveArticle("todo", null);
        AtomicInteger calls = new AtomicInteger();
        LlmClient stub = (title, content) -> {
            calls.incrementAndGet();
            return new LlmClient.LlmSummary("New summary.", List.of("ai"));
        };

        EnrichResultResponse result =
                service(stub, properties("sk-fake", true, 20)).enrichMissing();

        assertThat(result.attempted()).isEqualTo(1);
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(articleRepository.findAll().stream()
                .filter(a -> a.getUrl().endsWith("/done"))
                .findFirst().orElseThrow().getAiSummary())
                .isEqualTo("Existing summary.");
    }

    @Test
    void batchLimitIsRespected() {
        saveArticle("a", null);
        saveArticle("b", null);
        saveArticle("c", null);
        LlmClient stub = (title, content) ->
                new LlmClient.LlmSummary("Summary.", List.of("ai"));

        EnrichResultResponse result =
                service(stub, properties("sk-fake", true, 2)).enrichMissing();

        assertThat(result.attempted()).isEqualTo(2);
        assertThat(articleRepository.findAll().stream()
                .filter(a -> a.getAiSummary() == null).count()).isEqualTo(1);
    }

    @Test
    void withoutApiKeyEnrichmentIsDisabledNoOp() {
        saveArticle("a", null);
        LlmClient neverCalled = (title, content) -> {
            throw new AssertionError("LLM must not be called without an API key");
        };

        EnrichResultResponse result =
                service(neverCalled, properties("", true, 20)).enrichMissing();

        assertThat(result.disabled()).isTrue();
        assertThat(result.attempted()).isZero();
        Article untouched = articleRepository.findAll().get(0);
        assertThat(untouched.getAiSummary()).isNull();
        // Disabled path must not mark failures or count attempts.
        assertThat(untouched.getSummaryStatus()).isEqualTo(SummaryStatus.PENDING);
        assertThat(untouched.getSummaryAttempts()).isZero();
        assertThat(untouched.getSummaryLastError()).isNull();
    }

    @Test
    void oneFailureDoesNotAbortTheBatch() {
        saveArticle("bad", null);
        saveArticle("good", null);
        LlmClient flaky = (title, content) -> {
            if (title.contains("bad")) {
                throw new LlmException("LLM request failed with HTTP 500");
            }
            return new LlmClient.LlmSummary("Good summary.", List.of("ai"));
        };

        EnrichResultResponse result =
                service(flaky, properties("sk-fake", true, 20)).enrichMissing();

        assertThat(result.attempted()).isEqualTo(2);
        assertThat(result.succeeded()).isEqualTo(1);
        assertThat(result.failed()).isEqualTo(1);
        // The failed article stays summary-less so a later batch retries it.
        assertThat(articleRepository.findAll().stream()
                .filter(a -> a.getUrl().endsWith("/bad"))
                .findFirst().orElseThrow().getAiSummary()).isNull();
    }

    @Test
    void autoEnrichRespectsFlagAndBatchLimit() {
        List<Article> fresh = List.of(
                saveArticle("a", null), saveArticle("b", null), saveArticle("c", null));
        LlmClient stub = (title, content) ->
                new LlmClient.LlmSummary("Summary.", List.of("ai"));

        EnrichResultResponse off =
                service(stub, properties("sk-fake", false, 20)).enrichNewArticles(fresh);
        assertThat(off.attempted()).isZero();

        EnrichResultResponse on =
                service(stub, properties("sk-fake", true, 2)).enrichNewArticles(fresh);
        assertThat(on.attempted()).isEqualTo(2);
        assertThat(on.succeeded()).isEqualTo(2);
    }

    @Test
    void enrichByIdReturnsEnrichedArticleAndSkipsWhenDone() {
        Article article = saveArticle("a", null);
        AtomicInteger calls = new AtomicInteger();
        LlmClient stub = (title, content) -> {
            calls.incrementAndGet();
            return new LlmClient.LlmSummary("One summary.", List.of("ai", "tech"));
        };
        SummaryService service = service(stub, properties("sk-fake", true, 20));

        Article enriched = service.enrichById(article.getId());
        assertThat(enriched.getAiSummary()).isEqualTo("One summary.");
        assertThat(enriched.getTags()).containsExactlyInAnyOrder("ai", "tech");
        assertThat(enriched.getSource().getName()).isEqualTo("Sample Tech Feed");

        service.enrichById(article.getId());
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void successRecordsObservabilityMetadata() {
        saveArticle("a", null);
        LlmClient stub = (title, content) -> new LlmClient.LlmSummary(
                "Summary.", List.of("AI", "tech"), "deepseek-chat", "v1", 120, 45);

        service(stub, properties("sk-fake", true, 20)).enrichMissing();

        Article article = articleRepository.findWithSourceById(
                articleRepository.findAll().get(0).getId()).orElseThrow();
        assertThat(article.getTags()).containsExactlyInAnyOrder("ai", "tech");
        assertThat(article.getSummaryStatus()).isEqualTo(SummaryStatus.SUCCEEDED);
        assertThat(article.getSummaryAttempts()).isEqualTo(1);
        assertThat(article.getSummaryLastError()).isNull();
        assertThat(article.getSummaryModel()).isEqualTo("deepseek-chat");
        assertThat(article.getSummaryPromptVersion()).isEqualTo("v1");
        assertThat(article.getPromptTokens()).isEqualTo(120);
        assertThat(article.getCompletionTokens()).isEqualTo(45);
        assertThat(article.getSummarizedAt()).isEqualTo(NOW);
    }

    @Test
    void failureRecordsStatusAttemptsAndSanitizedErrorThenRetries() {
        saveArticle("a", null);
        java.util.concurrent.atomic.AtomicBoolean fail =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        LlmClient flaky = (title, content) -> {
            if (fail.get()) {
                throw new LlmException(
                        "LLM request failed with HTTP 500 for Bearer sk-secret123");
            }
            return new LlmClient.LlmSummary("Recovered.", List.of("ai"));
        };
        SummaryService service = service(flaky, properties("sk-secret123", true, 20));

        EnrichResultResponse first = service.enrichMissing();
        assertThat(first.failed()).isEqualTo(1);
        Article failed = articleRepository.findAll().get(0);
        assertThat(failed.getAiSummary()).isNull();
        assertThat(failed.getSummaryStatus()).isEqualTo(SummaryStatus.FAILED);
        assertThat(failed.getSummaryAttempts()).isEqualTo(1);
        assertThat(failed.getSummaryLastError())
                .contains("HTTP 500")
                .doesNotContain("sk-secret123");
        assertThat(failed.getSummarizedAt()).isNull();

        // It cannot immediately retry, so it cannot starve newer work.
        fail.set(false);
        assertThat(service.enrichMissing().attempted()).isZero();
        SummaryService later = new SummaryService(articleRepository, flaky,
                properties("sk-secret123", true, 20),
                Clock.fixed(NOW.plusSeconds(301), ZoneOffset.UTC));
        EnrichResultResponse second = later.enrichMissing();
        assertThat(second.succeeded()).isEqualTo(1);
        Article recovered = articleRepository.findAll().get(0);
        assertThat(recovered.getSummaryStatus()).isEqualTo(SummaryStatus.SUCCEEDED);
        assertThat(recovered.getSummaryAttempts()).isEqualTo(2);
        assertThat(recovered.getSummaryLastError()).isNull();
        assertThat(recovered.getSummarizedAt()).isEqualTo(NOW.plusSeconds(301));
    }

    @Test
    void enrichmentStatsAggregatesStatusesAttemptsAndTokens() {
        saveArticle("pending", null);
        saveArticle("ok", null);
        saveArticle("bad", null);
        LlmClient stub = (title, content) -> {
            if (title.contains("bad")) {
                throw new LlmException("LLM request failed with HTTP 503");
            }
            return new LlmClient.LlmSummary(
                    "Summary.", List.of("ai"), "deepseek-chat", "v1", 100, 40);
        };
        SummaryService service = service(stub, properties("sk-fake", true, 1));

        // Batch limit 1: only the oldest article is attempted first,
        // leaving the rest PENDING for the stats snapshot below.
        service.enrichMissing();
        EnrichmentStatsResponse stats = service.enrichmentStats();
        assertThat(stats.succeeded() + stats.failed()).isEqualTo(1);
        assertThat(stats.pending()).isEqualTo(2);
        assertThat(stats.totalAttempts()).isEqualTo(1);

        // Drain the rest with a bigger batch via a fresh service.
        service(stub, properties("sk-fake", true, 20)).enrichMissing();
        stats = service.enrichmentStats();
        assertThat(stats.pending()).isZero();
        assertThat(stats.succeeded()).isEqualTo(2);
        assertThat(stats.failed()).isEqualTo(1);
        assertThat(stats.totalAttempts()).isEqualTo(3);
        assertThat(stats.totalPromptTokens()).isEqualTo(200);
        assertThat(stats.totalCompletionTokens()).isEqualTo(80);
        assertThat(stats.lastSummarizedAt()).isEqualTo(NOW);
    }
}
