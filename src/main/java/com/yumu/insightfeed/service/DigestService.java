package com.yumu.insightfeed.service;

import com.yumu.insightfeed.config.DigestProperties;
import com.yumu.insightfeed.dto.ArticleResponse;
import com.yumu.insightfeed.dto.DailyDigestResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.repository.ArticleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the daily digest: one calendar day's articles, ranked and
 * summarized by tag and source.
 *
 * <p><b>Day boundaries.</b> The day is defined in the configured digest
 * timezone ({@code insightfeed.digest.timezone}, default
 * {@code Asia/Shanghai}): an article belongs to the digest of the date on
 * which it was published in that timezone, i.e. its effective timestamp
 * lies in {@code [date 00:00, next day 00:00)} there. Articles without a
 * {@code publishedAt} fall back to {@code fetchedAt}, so undated feed
 * entries still show up on the day they were collected.
 *
 * <p><b>Stored timestamps.</b> {@code publishedAt}/{@code fetchedAt} are
 * {@link LocalDateTime}s written in the server's system timezone (see
 * {@code RssFetchService}). To find a digest day, the day's start/end
 * instants in the digest timezone are converted back into that stored
 * wall-clock frame before querying, so the boundary stays correct even
 * when the server runs in a different timezone than the digest.
 *
 * <p><b>Ranking.</b> Articles with an AI summary rank first (they are the
 * ones a reader can scan fastest), then most recently published first;
 * ties break by id descending so the order is stable.
 */
@Service
public class DigestService {

    static final int DEFAULT_LIMIT = 10;
    static final int MAX_LIMIT = 50;
    static final int MAX_TOP_TAGS = 10;

    private final ArticleRepository articleRepository;
    private final DigestProperties properties;
    private final Clock clock;

    public DigestService(ArticleRepository articleRepository,
                         DigestProperties properties,
                         Clock clock) {
        this.articleRepository = articleRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Digest for {@code date} (today in the digest timezone when null),
     * with at most {@code limit} top articles (clamped to 1..50).
     */
    @Transactional(readOnly = true)
    public DailyDigestResponse dailyDigest(LocalDate date, Integer limit) {
        ZoneId digestZone = properties.zoneId();
        LocalDate digestDate = date != null
                ? date
                : LocalDate.ofInstant(clock.instant(), digestZone);
        int cappedLimit = limit == null
                ? DEFAULT_LIMIT
                : Math.max(1, Math.min(limit, MAX_LIMIT));

        // Day window [start, end) in the digest timezone, expressed in the
        // stored wall-clock frame (server system timezone) for the query.
        ZoneId storedZone = ZoneId.systemDefault();
        LocalDateTime start = digestDate.atStartOfDay(digestZone)
                .withZoneSameInstant(storedZone).toLocalDateTime();
        LocalDateTime end = digestDate.plusDays(1).atStartOfDay(digestZone)
                .withZoneSameInstant(storedZone).toLocalDateTime();

        List<Article> dayArticles =
                articleRepository.findByEffectiveTimeRange(start, end);

        List<ArticleResponse> top = dayArticles.stream()
                .sorted(RANKING)
                .limit(cappedLimit)
                .map(ArticleResponse::from)
                .toList();

        return new DailyDigestResponse(
                digestDate,
                dayArticles.size(),
                top,
                topTags(dayArticles),
                sourceBreakdown(dayArticles));
    }

    /** AI-summarized first, then newest effective time, then newest id. */
    private static final Comparator<Article> RANKING = Comparator
            .comparing((Article a) -> !hasSummary(a))
            .thenComparing(DigestService::effectiveTime,
                    Comparator.reverseOrder())
            .thenComparing(Article::getId,
                    Comparator.nullsLast(Comparator.reverseOrder()));

    private static boolean hasSummary(Article article) {
        return article.getAiSummary() != null && !article.getAiSummary().isBlank();
    }

    private static LocalDateTime effectiveTime(Article article) {
        return article.getPublishedAt() != null
                ? article.getPublishedAt() : article.getFetchedAt();
    }

    /** Tag frequencies over the whole day, most frequent first. */
    private List<DailyDigestResponse.TagCount> topTags(List<Article> articles) {
        Map<String, Long> counts = articles.stream()
                .flatMap(a -> tagsOf(a).stream())
                .collect(Collectors.groupingBy(Function.identity(),
                        Collectors.counting()));
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(MAX_TOP_TAGS)
                .map(e -> new DailyDigestResponse.TagCount(e.getKey(), e.getValue()))
                .toList();
    }

    private List<String> tagsOf(Article article) {
        if (article.getTags() == null || article.getTags().isBlank()) {
            return List.of();
        }
        return Arrays.stream(article.getTags().split(","))
                .map(t -> t.trim().toLowerCase())
                .filter(t -> !t.isEmpty())
                .distinct()
                .toList();
    }

    /** Articles per source over the whole day, busiest source first. */
    private List<DailyDigestResponse.SourceCount> sourceBreakdown(
            List<Article> articles) {
        Map<String, Long> counts = articles.stream()
                .collect(Collectors.groupingBy(a -> a.getSource().getName(),
                        Collectors.counting()));
        return counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(e -> new DailyDigestResponse.SourceCount(
                        e.getKey(), e.getValue()))
                .toList();
    }
}
