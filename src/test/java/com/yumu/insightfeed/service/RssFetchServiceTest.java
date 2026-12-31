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
import java.time.Clock;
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
        return new RssFetchService(sourceRepository, articleRepository, stub, disabledSummaryService(), Clock.systemUTC());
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
                new RssFetchService(sourceRepository, articleRepository, countingStub, disabledSummaryService(), Clock.systemUTC());

        List<FetchResultResponse> results = service.fetchAllEnabled();

        assertThat(results).hasSize(1);
        assertThat(results.get(0).sourceId()).isEqualTo(source.getId());
        assertThat(results.get(0).newCount()).isEqualTo(3);
        // The disabled source's URL is never even requested.
        assertThat(fetchCalls.get()).isEqualTo(1);
    }

    @Test
    void fetchAllEnrichmentBudgetIsGlobalAcrossSources() {
        // A second enabled source with its own distinct articles.
        sourceRepository.save(new FeedSource(
                "Second Feed", "https://example.com/second.xml", "tech"));
        FeedContentFetcher stub = url -> url.endsWith("second.xml")
                ? new ByteArrayInputStream(secondFeedXml().getBytes(StandardCharsets.UTF_8))
                : new ClassPathResource("sample-feed.xml").getInputStream();

        AtomicInteger llmCalls = new AtomicInteger();
        LlmClient counting = (title, content) -> {
            llmCalls.incrementAndGet();
            return new LlmClient.LlmSummary("Summary.", List.of("ai"));
        };
        // Batch limit 2: previously this meant 2 per source (4 total).
        LlmProperties properties = new LlmProperties(true, "sk-fake",
                "https://api.deepseek.com", "deepseek-chat", 30_000, true, 2, 2, 500);
        SummaryService summaryService =
                new SummaryService(articleRepository, counting, properties, java.time.Clock.systemUTC());
        RssFetchService service =
                new RssFetchService(sourceRepository, articleRepository, stub, summaryService, Clock.systemUTC());

        List<FetchResultResponse> results = service.fetchAllEnabled();

        assertThat(results).hasSize(2);
        assertThat(results).allSatisfy(r -> assertThat(r.error()).isNull());
        assertThat(articleRepository.count()).isEqualTo(6);
        // Global budget: at most batchLimit enrichments for the whole run.
        assertThat(llmCalls.get()).isEqualTo(2);
        assertThat(articleRepository.findAll().stream()
                .filter(a -> a.getAiSummary() != null).count()).isEqualTo(2);
    }

    private String secondFeedXml() {
        StringBuilder items = new StringBuilder();
        for (int i = 1; i <= 3; i++) {
            items.append("<item><title>Second story ").append(i).append("</title>")
                    .append("<link>https://example.com/second-").append(i).append("</link>")
                    .append("<description>Body ").append(i).append("</description>")
                    .append("<pubDate>Sun, 27 Dec 2026 0").append(i)
                    .append(":00:00 GMT</pubDate></item>");
        }
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<rss version=\"2.0\"><channel><title>Second</title>"
                + "<link>https://example.com/</link><description>d</description>"
                + items + "</channel></rss>";
    }

    @Test
    void invalidFeedReturnsErrorInsteadOfThrowing() {
        FeedContentFetcher brokenStub = url -> new ByteArrayInputStream(
                "this is not xml".getBytes(StandardCharsets.UTF_8));
        RssFetchService service =
                new RssFetchService(sourceRepository, articleRepository, brokenStub, disabledSummaryService(), Clock.systemUTC());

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
                new RssFetchService(sourceRepository, articleRepository, failingStub, disabledSummaryService(), Clock.systemUTC());

        FetchResultResponse result = service.fetchSource(source);

        assertThat(result.error()).contains("feed unavailable");
        assertThat(articleRepository.count()).isZero();
    }

    @Test
    void contentHashPreservesUrlPathCaseButNormalizesHostAndTitle() {
        String a = RssFetchService.contentHash(
                "https://example.com/ai-agents", "AI Agents  Get Better");
        String b = RssFetchService.contentHash(
                " https://example.com/AI-AGENTS ", "ai agents get better");
        assertThat(a).isNotEqualTo(b);
        assertThat(a).isEqualTo(RssFetchService.contentHash("HTTPS://EXAMPLE.COM/ai-agents", "ai agents get better"));
        assertThat(RssFetchService.contentHash("https://example.com/?q=A", "same"))
                .isNotEqualTo(RssFetchService.contentHash("https://example.com/?q=a", "same"));
    }

    @Test void largeFeedEventuallyProcessesTheDeferredWindowAndCountsAccurately() {
        StringBuilder xml=new StringBuilder("<rss version='2.0'><channel><title>Fixture</title><link>https://example.invalid/</link><description>Fixture</description>");
        for(int i=0;i<501;i++) xml.append("<item><title>Item ").append(i).append("</title><link>https://example.invalid/item/").append(i).append("</link></item>");
        xml.append("</channel></rss>");
        FeedContentFetcher stub=url->new java.io.ByteArrayInputStream(xml.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var service=new RssFetchService(sourceRepository, articleRepository, stub, disabledSummaryService(), Clock.systemUTC());
        var first=service.fetchSource(source.getId());
        assertThat(first.newCount()).isEqualTo(500);
        assertThat(first.truncatedCount()).isEqualTo(1);
        assertThat(first.duplicateCount()).isZero();
        var second=service.fetchSource(source.getId());
        assertThat(second.newCount()).isEqualTo(1);
        assertThat(second.duplicateCount()).isEqualTo(499);
        assertThat(second.truncatedCount()).isEqualTo(1);
        assertThat(articleRepository.count()).isEqualTo(501);
    }

    @Test void legacyHashDoesNotConflateDifferentCaseSensitivePaths() {
        String upper = "https://example.invalid/News", lower = "https://example.invalid/news";
        articleRepository.save(new Article(source,"Release",upper,RssFetchService.legacyHash(upper,"Release")));
        String xml="<rss version='2.0'><channel><title>Fixture</title><link>https://example.invalid/</link><description>Fixture</description>"
                +"<item><title>Release</title><link>"+lower+"</link></item>"
                +"<item><title>Release</title><link>"+upper+"</link></item></channel></rss>";
        var service=new RssFetchService(sourceRepository,articleRepository,
                url->new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                disabledSummaryService(),Clock.systemUTC());
        var result=service.fetchSource(source.getId());
        assertThat(result.newCount()).isEqualTo(1);
        assertThat(result.duplicateCount()).isEqualTo(1);
        assertThat(articleRepository.count()).isEqualTo(2);
    }

    @Test void canonicalUrlIdentitySurvivesHostCaseAndChangedHeadline() {
        articleRepository.save(new Article(source,"Original title","https://example.com/News?q=A","original"));
        String xml = "<rss version='2.0'><channel><title>Fixture</title><link>https://example.com/</link><description>d</description>"
                + "<item><title>Changed title</title><link>https://EXAMPLE.com/News?q=A</link></item>"
                + "<item><title>Other title</title><link>https://example.com/News?q=a</link></item></channel></rss>";
        var service=new RssFetchService(sourceRepository,articleRepository,
                url -> new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)),disabledSummaryService(),Clock.systemUTC());
        var result=service.fetchSource(source.getId());
        assertThat(result.newCount()).isEqualTo(1);
        assertThat(result.duplicateCount()).isEqualTo(1);
        assertThat(articleRepository.count()).isEqualTo(2);
    }

    @Test void lookupFailureDoesNotHidePreviouslyCommittedArticle() {
        var faulty = org.mockito.Mockito.mock(ArticleRepository.class, org.mockito.AdditionalAnswers.delegatesTo(articleRepository));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataAccessResourceFailureException("synthetic"))
                .when(faulty).existsByCanonicalUrlSha256(org.mockito.AdditionalMatchers.aryEq(com.yumu.insightfeed.model.CanonicalArticleUrl.digest("https://example.com/second-2")));
        var candidates = new java.util.ArrayList<Article>();
        var service=new RssFetchService(sourceRepository,faulty,
                url -> new ByteArrayInputStream(secondFeedXml().getBytes(StandardCharsets.UTF_8)),
                candidates::addAll, Clock.systemUTC(), System::nanoTime);
        var result=service.fetchSource(source.getId());
        assertThat(result.newCount()).isEqualTo(2);
        assertThat(result.failedCount()).isEqualTo(1);
        assertThat(result.sourceStatus()).isEqualTo("PARTIAL");
        assertThat(articleRepository.count()).isEqualTo(2);
        assertThat(candidates).hasSize(2);
    }

    @Test void leasedSourceIsDeferredAndDoesNotConsumeRunSlot() {
        var now=java.time.Instant.now();
        assertThat(sourceRepository.claim(source.getId(), "fixture", now, now.plusSeconds(60), source.getSourceVersion())).isEqualTo(1);
        var other=sourceRepository.save(new FeedSource("Other", "https://example.com/other-feed", "test"));
        var results=serviceServingSampleFeed().fetchAllEnabledRun();
        assertThat(results.remainingSources()).isEqualTo(1);
        assertThat(results.results()).hasSize(1);
        assertThat(results.results().getFirst().sourceId()).isEqualTo(other.getId());
    }

    @Test void runDeadlineDefersUnprocessedEntriesAndResumesCursor() {
        var ticks = new java.util.concurrent.atomic.AtomicLong();
        var faulty = org.mockito.Mockito.mock(ArticleRepository.class, org.mockito.AdditionalAnswers.delegatesTo(articleRepository));
        org.mockito.Mockito.doAnswer(call -> { ticks.set(java.util.concurrent.TimeUnit.SECONDS.toNanos(121)); return false; })
                .when(faulty).existsByCanonicalUrlSha256(org.mockito.AdditionalMatchers.aryEq(com.yumu.insightfeed.model.CanonicalArticleUrl.digest("https://example.com/second-2")));
        var service = new RssFetchService(sourceRepository, faulty, url -> new ByteArrayInputStream(secondFeedXml().getBytes(StandardCharsets.UTF_8)),
                ignored -> {}, Clock.systemUTC(), ticks::get);
        var result = service.fetchSource(source.getId());
        assertThat(result.sourceStatus()).isEqualTo("PARTIAL");
        assertThat(result.newCount()).isEqualTo(1);
        assertThat(result.truncatedCount()).isEqualTo(2);
        assertThat(sourceRepository.findById(source.getId()).orElseThrow().getFetchCursor()).isEqualTo(1);
        var normal = new RssFetchService(sourceRepository,articleRepository,url -> new ByteArrayInputStream(secondFeedXml().getBytes(StandardCharsets.UTF_8)),disabledSummaryService(),Clock.systemUTC());
        assertThat(normal.fetchSource(source.getId()).newCount()).isEqualTo(2);
    }

    /** Enrichment disabled (no API key), so fetch tests stay offline. */
    private SummaryService disabledSummaryService() {
        LlmProperties properties = new LlmProperties(
                true, "", "https://api.deepseek.com", "deepseek-chat", 30_000, true, 20, 2, 500);
        LlmClient neverCalled = (title, content) -> {
            throw new AssertionError("LLM must not be called without an API key");
        };
        return new SummaryService(articleRepository, neverCalled, properties, java.time.Clock.systemUTC());
    }
}
