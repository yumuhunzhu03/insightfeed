package com.yumu.insightfeed.service;

import com.rometools.rome.feed.synd.SyndEntry;
import com.rometools.rome.feed.synd.SyndFeed;
import com.rometools.rome.io.SyndFeedInput;
import com.rometools.rome.io.XmlReader;
import com.yumu.insightfeed.dto.FetchResultResponse;
import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Date;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Fetches RSS feeds and stores new articles.
 *
 * <p>Flow per source: download the feed XML (via {@link FeedContentFetcher},
 * with timeouts), parse it with ROME, map entries to {@link Article}s and
 * save the ones we have not seen before. Deduplication checks both the
 * article URL and a SHA-256 content hash, mirroring the unique constraints
 * on the article table.
 *
 * <p>Deliberately not {@code @Transactional} at the method level: the HTTP
 * download must not hold a database transaction open, and each article is
 * saved in its own repository transaction, so one bad entry cannot roll
 * back the rest of the batch. A failing source is logged and reported in
 * its {@link FetchResultResponse} instead of aborting the whole run.
 *
 * <p>After storing, newly saved articles are handed to
 * {@link SummaryService#enrichNewArticles} for LLM summarization. The
 * batch limit is a global budget per fetch run: fetch-all enriches at
 * most {@code insightfeed.llm.batch-limit} articles across all sources
 * combined (in deterministic fetch order: sources by id, then feed
 * entry order), not that many per source. Enrichment is a no-op
 * without an API key and can never fail the fetch itself.
 */
@Service
public class RssFetchService {

    private static final Logger log = LoggerFactory.getLogger(RssFetchService.class);

    private final FeedSourceRepository sourceRepository;
    private final ArticleRepository articleRepository;
    private final FeedContentFetcher contentFetcher;
    private final SummaryService summaryService;
    private final Clock clock;
    private final java.util.concurrent.Semaphore concurrentFetches = new java.util.concurrent.Semaphore(2);
    private static final int MAX_ENTRIES_PER_FEED = 500;
    private static final long MAX_RUN_SECONDS = 120;

    public RssFetchService(FeedSourceRepository sourceRepository,
                           ArticleRepository articleRepository,
                           FeedContentFetcher contentFetcher,
                           SummaryService summaryService,
                           Clock clock) {
        this.sourceRepository = sourceRepository;
        this.articleRepository = articleRepository;
        this.contentFetcher = contentFetcher;
        this.summaryService = summaryService;
        this.clock = clock;
    }

    /** Fetches one source by id (manual trigger). 404 if it does not exist. */
    public FetchResultResponse fetchSource(Long sourceId) {
        FeedSource source = sourceRepository.findById(sourceId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Feed source not found: " + sourceId));
        return fetchSource(source);
    }

    /**
     * Fetches every enabled source; disabled sources are skipped
     * entirely. Sources run in id order so the run is deterministic.
     *
     * <p>LLM enrichment happens once, after all sources are fetched,
     * over the combined list of new articles — so the batch limit is
     * a global budget for the whole run (manual and scheduled alike),
     * not a per-source allowance. Fetch results and counts are
     * unaffected by enrichment outcomes.
     */
    public List<FetchResultResponse> fetchAllEnabled() {
        List<FeedSource> sources = sourceRepository.findDueSources();
        List<FetchResultResponse> results = new ArrayList<>();
        List<Article> allSaved = new ArrayList<>();
        long stopAt = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(MAX_RUN_SECONDS);
        for (FeedSource source : sources) {
            if (System.nanoTime() >= stopAt) break;
            FetchOutcome outcome = fetchInternal(source);
            results.add(outcome.result());
            // Preserve counts for all stored articles while bounding the auto-enrichment candidate list.
            int remaining = Math.max(0, 100 - allSaved.size());
            if (remaining > 0)
                allSaved.addAll(outcome.savedArticles().subList(0, Math.min(remaining, outcome.savedArticles().size())));
        }
        enrichQuietly(allSaved);
        return results;
    }

    /**
     * Fetches a single source (manual trigger), enriching up to the
     * batch limit of its new articles. Never throws for feed/network
     * problems — they are returned as an error result.
     */
    public FetchResultResponse fetchSource(FeedSource source) {
        FetchOutcome outcome = fetchInternal(source);
        enrichQuietly(outcome.savedArticles());
        return outcome.result();
    }

    /** One source's fetch result plus the articles it newly stored. */
    private record FetchOutcome(FetchResultResponse result, List<Article> savedArticles) {
    }

    private FetchOutcome fetchInternal(FeedSource source) {
        if (!concurrentFetches.tryAcquire()) return unavailable(source);
        String claim = java.util.UUID.randomUUID().toString();
        boolean claimed = false;
        try {
            java.time.Instant now = clock.instant();
            claimed = sourceRepository.claim(source.getId(), claim, now, now.plusSeconds(900)) == 1;
            if (!claimed) return unavailable(source);
            try (InputStream input = contentFetcher.fetch(source.getUrl())) {
            SyndFeedInput parser = new SyndFeedInput();
            parser.setAllowDoctypes(false);
            SyndFeed feed = parser.build(new XmlReader(input));
            return storeEntries(source, feed.getEntries());
            }
        } catch (Exception e) {
            // Source id only: the stored URL is not echoed into logs.
            log.warn("Failed to fetch feed source {}: {}", source.getId(), e.getClass().getSimpleName());
            return new FetchOutcome(
                    FetchResultResponse.failure(source.getId(), source.getName(),
                            e.getClass().getSimpleName() + ": feed unavailable"), List.of());
        } finally {
            try { if (claimed) sourceRepository.release(source.getId(), claim, clock.instant()); }
            finally { concurrentFetches.release(); }
        }
    }

    private static FetchOutcome unavailable(FeedSource source) {
        return new FetchOutcome(FetchResultResponse.failure(source.getId(), source.getName(),
                "Source disabled, already fetching, or concurrency limit reached"), List.of());
    }

    private FetchOutcome storeEntries(FeedSource source, List<SyndEntry> entries) {
        int skippedCount = 0;
        List<Article> saved = new ArrayList<>();
        // Also dedupe within this batch: a feed can list the same story twice.
        Set<String> seenUrls = new HashSet<>();
        Set<String> seenHashes = new HashSet<>();

        int processed = 0, errors = 0;
        for (SyndEntry entry : entries) {
            if (processed++ >= MAX_ENTRIES_PER_FEED) { skippedCount++; continue; }
            Article article;
            try { article = toArticle(source, entry); }
            catch (RuntimeException badEntry) { errors++; continue; }
            if (article == null
                    || !seenUrls.add(article.getUrl())
                    || !seenHashes.add(article.getContentHash())
                    || articleRepository.existsByUrl(article.getUrl())
                    || articleRepository.existsByContentHash(article.getContentHash())) {
                skippedCount++;
                continue;
            }
            try {
                saved.add(articleRepository.saveAndFlush(article));
            } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
                if (articleRepository.existsByUrl(article.getUrl()) ||
                        articleRepository.existsByContentHash(article.getContentHash())) skippedCount++;
                else errors++;
            } catch (RuntimeException badEntry) {
                errors++;
                log.warn("Article storage failed for source {}", source.getId());
            }
        }

        log.info("Fetched source {} ({}): {} entries, {} new, {} skipped",
                source.getId(), source.getName(), entries.size(), saved.size(), skippedCount);
        return new FetchOutcome(new FetchResultResponse(source.getId(), source.getName(),
                entries.size(), saved.size(), skippedCount,
                errors > 0 ? errors + " entries failed; other valid entries were retained" : null), saved);
    }

    /** LLM enrichment must never fail a fetch that already stored articles. */
    private void enrichQuietly(List<Article> saved) {
        try {
            summaryService.enrichNewArticles(saved);
        } catch (RuntimeException e) {
            log.warn("Post-fetch enrichment failed: {}", e.getMessage());
        }
    }

    /** Maps one feed entry to an Article, or returns null if it is unusable. */
    private Article toArticle(FeedSource source, SyndEntry entry) {
        String title = trimToNull(entry.getTitle());
        String url = trimToNull(entry.getLink());
        if (title == null || url == null || url.length() > 1024) {
            return null;
        }
        try {
            java.net.URI link = java.net.URI.create(url);
            if (!("http".equalsIgnoreCase(link.getScheme()) || "https".equalsIgnoreCase(link.getScheme()))
                    || link.getHost() == null || link.getUserInfo() != null) return null;
        } catch (IllegalArgumentException invalid) { return null; }
        Article article = new Article(source, truncate(title, 512), url, contentHash(url, title));
        if (entry.getDescription() != null) {
            article.setContent(cleanText(entry.getDescription().getValue()));
        }
        Date published = entry.getPublishedDate() != null
                ? entry.getPublishedDate() : entry.getUpdatedDate();
        if (published != null) {
            // ROME already resolved the feed's timezone into a Date;
            // store the absolute instant (UTC), no local frame involved.
            article.setPublishedAt(published.toInstant());
        }
        article.setFetchedAt(clock.instant());
        return article;
    }

    /**
     * SHA-256 of the normalized URL + title. Normalizing (trim, lowercase,
     * collapsed whitespace) means the same story with slightly different
     * casing or spacing still hashes identically.
     */
    static String contentHash(String url, String title) {
        String normalized = normalize(url) + "\n" + normalize(title);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 is guaranteed to exist on every JVM.
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String normalize(String value) {
        return value.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /** Strips HTML tags from feed descriptions, keeping plain readable text. */
    private static String cleanText(String html) {
        if (html == null) {
            return null;
        }
        String text = truncate(html, 50_000).replaceAll("<[^<>]*>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replaceAll("\\s+", " ")
                .trim();
        return text.isEmpty() ? null : truncate(text, 10_000);
    }

    private static String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
