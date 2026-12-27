package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.LlmProperties;
import com.yumu.insightfeed.dto.FetchResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Fetch logic is tested fully offline: the HTTP layer is replaced with a
 * stub {@link FeedContentFetcher} serving a sample RSS file from the
 * classpath, while parsing, deduplication and persistence run for real
 * against H2.
 */
@SpringBootTest
class RssFetchServiceTest {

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

    /** A fetcher stub that serves the sample feed for any URL. */
    private RssFetchService serviceServingSampleFeed() {
        FeedContentFetcher stub = url -> new ClassPathResource("sample-feed.xml").getInputStream();
        return new RssFetchService(sourceRepository, articleRepository, stub, disabledSummaryService());
    }

    @Test
    void fetchParsesAndSavesNewArticles() {
        FetchResultResponse result = serviceServingSampleFeed().fetchSource(source);

        // 4 entries in the sample feed; the one without a link is skipped.
        assertThat(result.error()).isNull();
        assertThat(result.fetchedCount()).isEqualTo(4);
        assertThat(result.newCount()).isEqualTo(3);
        assertThat(result.skippedCount()).isEqualTo(1);

        List<Article> articles = articleRepository.findAll();
        assertThat(articles).hasSize(3);
        Article ai = articles.stream()
                .filter(a -> a.getUrl().equals("https://example.com/ai-agents"))
                .findFirst().orElseThrow();
        assertThat(ai.getTitle()).isEqualTo("AI agents get better at browsing");
        // HTML markup from the feed description is stripped to plain text.
        assertThat(ai.getContent()).isEqualTo("New research on LLM agents and web browsing.");
        assertThat(ai.getPublishedAt()).isNotNull();
        assertThat(ai.getContentHash()).hasSize(64); // SHA-256 hex
        assertThat(ai.getSource().getId()).isEqualTo(source.getId());
    }

    @Test
    void secondFetchDeduplicatesEverything() {
        RssFetchService service = serviceServingSampleFeed();
        service.fetchSource(source);

        FetchResultResponse second = service.fetchSource(source);

        assertThat(second.error()).isNull();
        assertThat(second.fetchedCount()).isEqualTo(4);
        assertThat(second.newCount()).isZero();
        assertThat(second.skippedCount()).isEqualTo(4);
        assertThat(articleRepository.count()).isEqualTo(3);
    }

    @Test
    void fetchAllSkipsDisabledSources() {
        FeedSource disabled = new FeedSource(
                "Disabled Feed", "https://example.com/disabled.xml", "tech");
        disabled.setEnabled(false);
        sourceRepository.save(disabled);

        AtomicInteger fetchCalls = new AtomicInteger();
        FeedContentFetcher countingStub = url -> {
            fetchCalls.incrementAndGet();
            return new ClassPathResource("sample-feed.xml").getInputStream();
        };
        RssFetchService service =
                new RssFetchService(sourceRepository, articleRepository, countingStub, disabledSummaryService());

        List<FetchResultResponse> results = service.fetchAllEnabled();

        assertThat(results).hasSize(1);
        assertThat(results.get(0).sourceId()).isEqualTo(source.getId());
        assertThat(results.get(0).newCount()).isEqualTo(3);
        // The disabled source's URL is never even requested.
        assertThat(fetchCalls.get()).isEqualTo(1);
    }

    @Test
    void invalidFeedReturnsErrorInsteadOfThrowing() {
        FeedContentFetcher brokenStub = url -> new ByteArrayInputStream(
                "this is not xml".getBytes(StandardCharsets.UTF_8));
        RssFetchService service =
                new RssFetchService(sourceRepository, articleRepository, brokenStub, disabledSummaryService());

        FetchResultResponse result = service.fetchSource(source);

        assertThat(result.error()).isNotNull();
        assertThat(result.newCount()).isZero();
        assertThat(articleRepository.count()).isZero();
    }

    @Test
    void networkFailureReturnsErrorInsteadOfThrowing() {
        FeedContentFetcher failingStub = url -> {
            throw new IOException("Connection timed out");
        };
        RssFetchService service =
                new RssFetchService(sourceRepository, articleRepository, failingStub, disabledSummaryService());

        FetchResultResponse result = service.fetchSource(source);

        assertThat(result.error()).contains("Connection timed out");
        assertThat(articleRepository.count()).isZero();
    }

    @Test
    void contentHashIgnoresCaseAndExtraWhitespace() {
        String a = RssFetchService.contentHash(
                "https://example.com/ai-agents", "AI Agents  Get Better");
        String b = RssFetchService.contentHash(
                " https://example.com/AI-AGENTS ", "ai agents get better");
        assertThat(a).isEqualTo(b);
    }

    /** Enrichment disabled (no API key), so fetch tests stay offline. */
    private SummaryService disabledSummaryService() {
        LlmProperties properties = new LlmProperties(
                true, "", "https://api.deepseek.com", "deepseek-chat", 30_000, true, 20);
        LlmClient neverCalled = (title, content) -> {
            throw new AssertionError("LLM must not be called without an API key");
        };
        return new SummaryService(articleRepository, neverCalled, properties);
    }
}
