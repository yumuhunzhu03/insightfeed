package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.DigestProperties;
import com.yumu.insightfeed.dto.DailyDigestResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Daily digest logic. Digest timezone is Asia/Shanghai (the configured
 * default); stored timestamps are UTC instants, so fixtures use absolute
 * instants and the tests are independent of the machine timezone.
 */
@SpringBootTest
class DigestServiceTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 27);

    @Autowired
    private DigestService digestService;

    @Autowired
    private ArticleRepository articleRepository;

    @Autowired
    private FeedSourceRepository sourceRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private FeedSource sourceA;
    private FeedSource sourceB;
    private int sequence;

    @BeforeEach
    void setUp() {
        articleRepository.deleteAll();
        sourceRepository.deleteAll();
        sourceA = sourceRepository.save(
                new FeedSource("Feed A", "https://a.example.com/rss.xml", "tech"));
        sourceB = sourceRepository.save(
                new FeedSource("Feed B", "https://b.example.com/rss.xml", "tech"));
    }

    private static Instant stored(String instant) {
        return Instant.parse(instant);
    }

    private Article save(FeedSource source, String title, String publishedInstant,
                         String summary, String tags) {
        sequence++;
        Article article = new Article(source, title,
                "https://example.com/articles/" + sequence, "hash-" + sequence);
        if (publishedInstant != null) {
            article.setPublishedAt(stored(publishedInstant));
        }
        article.setAiSummary(summary);
        if (tags != null) {
            article.setTags(java.util.Arrays.stream(tags.split(","))
                    .map(String::trim)
                    .filter(t -> !t.isEmpty())
                    .collect(java.util.stream.Collectors.toSet()));
        }
        return articleRepository.save(article);
    }

    @Test
    void dayBoundaryFollowsDigestTimezone() {
        // 2026-12-27 in Asia/Shanghai == [2026-12-26T16:00Z, 2026-12-27T16:00Z)
        save(sourceA, "Just after Shanghai midnight", "2026-12-26T16:30:00Z", null, null);
        save(sourceA, "Just before Shanghai midnight", "2026-12-26T15:30:00Z", null, null);
        save(sourceA, "Exactly next Shanghai midnight", "2026-12-27T16:00:00Z", null, null);
        save(sourceA, "Shanghai noon", "2026-12-27T04:00:00Z", null, null);

        DailyDigestResponse digest = digestService.dailyDigest(DAY, null);

        assertThat(digest.date()).isEqualTo(DAY);
        assertThat(digest.totalCount()).isEqualTo(2);
        assertThat(digest.articles())
                .extracting(a -> a.title())
                .containsExactlyInAnyOrder(
                        "Just after Shanghai midnight", "Shanghai noon");
    }

    @Test
    void undatedArticleFallsBackToFetchedAt() throws Exception {
        Article undated = save(sourceA, "Undated entry", null, null, null);
        // fetched_at is updatable=false in JPA, so pin it directly in
        // the database: 10:00 Shanghai on DAY.
        jdbcTemplate.update("UPDATE article SET fetched_at = ? WHERE id = ?",
                java.time.OffsetDateTime.ofInstant(
                        stored("2026-12-27T02:00:00Z"), java.time.ZoneOffset.UTC),
                undated.getId());

        DailyDigestResponse digest = digestService.dailyDigest(DAY, null);

        assertThat(digest.totalCount()).isEqualTo(1);
        assertThat(digest.articles().get(0).title()).isEqualTo("Undated entry");
    }

    @Test
    void rankingPutsSummarizedFirstThenNewest() {
        save(sourceA, "Newest, no summary", "2026-12-27T10:00:00Z", null, null);
        save(sourceA, "Older, summarized", "2026-12-27T01:00:00Z", "Summary.", "ai");
        save(sourceA, "Newer, summarized", "2026-12-27T05:00:00Z", "Summary.", "ai");
        save(sourceA, "Oldest, no summary", "2026-12-26T17:00:00Z", null, null);

        DailyDigestResponse digest = digestService.dailyDigest(DAY, null);

        assertThat(digest.articles())
                .extracting(a -> a.title())
                .containsExactly(
                        "Newer, summarized",
                        "Older, summarized",
                        "Newest, no summary",
                        "Oldest, no summary");
    }

    @Test
    void aggregatesTagsAndSourcesOverWholeDay() {
        save(sourceA, "One", "2026-12-27T01:00:00Z", "S.", "ai,llm,agents");
        save(sourceA, "Two", "2026-12-27T02:00:00Z", "S.", "ai,java");
        save(sourceB, "Three", "2026-12-27T03:00:00Z", null, "AI, backend");
        save(sourceB, "Four", "2026-12-27T04:00:00Z", null, null);

        // limit=1: aggregation must still cover all 4 articles of the day.
        DailyDigestResponse digest = digestService.dailyDigest(DAY, 1);

        assertThat(digest.totalCount()).isEqualTo(4);
        assertThat(digest.articles()).hasSize(1);
        assertThat(digest.topTags())
                .extracting(DailyDigestResponse.TagCount::tag)
                .containsExactly("ai", "agents", "backend", "java", "llm");
        assertThat(digest.topTags().get(0).count()).isEqualTo(3);
        assertThat(digest.sources())
                .extracting(DailyDigestResponse.SourceCount::sourceName)
                .containsExactly("Feed A", "Feed B");
        assertThat(digest.sources())
                .extracting(DailyDigestResponse.SourceCount::count)
                .containsExactly(2L, 2L);
    }

    @Test
    void emptyDayReturnsZeroCounts() {
        DailyDigestResponse digest =
                digestService.dailyDigest(LocalDate.of(2026, 1, 1), null);

        assertThat(digest.totalCount()).isZero();
        assertThat(digest.articles()).isEmpty();
        assertThat(digest.topTags()).isEmpty();
        assertThat(digest.sources()).isEmpty();
    }

    @Test
    void limitIsCappedAtFifty() {
        for (int i = 0; i < 55; i++) {
            save(sourceA, "Article " + i, "2026-12-27T01:00:00Z", null, null);
        }

        DailyDigestResponse digest = digestService.dailyDigest(DAY, 100);

        assertThat(digest.totalCount()).isEqualTo(55);
        assertThat(digest.articles()).hasSize(50);
    }

    @Test
    void defaultDateIsTodayInDigestTimezone() {
        ArticleRepository emptyRepo = mock(ArticleRepository.class);
        when(emptyRepo.findByEffectiveTimeRange(any(), any())).thenReturn(List.of());
        // 2026-12-27T17:00Z is already 2026-12-28 01:00 in Shanghai.
        Clock fixed = Clock.fixed(
                Instant.parse("2026-12-27T17:00:00Z"), ZoneId.of("UTC"));
        DigestService service = new DigestService(
                emptyRepo, new DigestProperties("Asia/Shanghai"), fixed);

        DailyDigestResponse digest = service.dailyDigest(null, null);

        assertThat(digest.date()).isEqualTo(LocalDate.of(2026, 12, 28));
    }
}
