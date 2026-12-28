package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.dto.EnrichResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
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

    private SummaryService service(LlmClient client, LlmProperties properties) {
        return new SummaryService(articleRepository, client, properties);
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
        assertThat(articleRepository.findAll())
                .allSatisfy(article -> {
                    assertThat(article.getAiSummary()).startsWith("Summary of Title");
                    assertThat(article.getTags()).isEqualTo("ai,tech,news");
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
        assertThat(articleRepository.findAll().get(0).getAiSummary()).isNull();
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
        assertThat(enriched.getTags()).isEqualTo("ai,tech");
        assertThat(enriched.getSource().getName()).isEqualTo("Sample Tech Feed");

        service.enrichById(article.getId());
        assertThat(calls.get()).isEqualTo(1);
    }
}
