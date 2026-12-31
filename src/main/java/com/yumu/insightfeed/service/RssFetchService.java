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
    private final java.util.function.Consumer<List<Article>> dispatchSummaries;
    private final java.util.function.LongSupplier nanoTime;
    private final Clock clock;
    private final java.util.concurrent.Semaphore concurrentFetches = new java.util.concurrent.Semaphore(2);
    private static final int MAX_ENTRIES_PER_FEED = 500;
    private static final long MAX_RUN_SECONDS = 120;

    @org.springframework.beans.factory.annotation.Autowired
    public RssFetchService(FeedSourceRepository sourceRepository, ArticleRepository articleRepository,
                           FeedContentFetcher contentFetcher, SummaryAutoEnrichmentDispatcher dispatcher, Clock clock) {
        this(sourceRepository, articleRepository, contentFetcher, dispatcher::dispatch, clock, System::nanoTime);
    }
    /** Synchronous test seam only: production uses the bounded dispatcher. */
    RssFetchService(FeedSourceRepository sources, ArticleRepository articles, FeedContentFetcher fetcher,
                    SummaryService summary, Clock clock) {
        this(sources, articles, fetcher, summary::enrichNewArticles, clock, System::nanoTime);
    }
    RssFetchService(FeedSourceRepository sources, ArticleRepository articles, FeedContentFetcher fetcher,
                    java.util.function.Consumer<List<Article>> dispatcher, Clock clock,
                    java.util.function.LongSupplier nanoTime) {
        this.sourceRepository = sources; this.articleRepository = articles;
        this.contentFetcher = fetcher; this.dispatchSummaries = dispatcher;
        this.clock = clock; this.nanoTime = nanoTime;
    }
    private long deadline() { return nanoTime.getAsLong() + java.util.concurrent.TimeUnit.SECONDS.toNanos(MAX_RUN_SECONDS); }
    private boolean expired(long deadline) { return nanoTime.getAsLong() >= deadline; }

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
    public List<FetchResultResponse> fetchAllEnabled() { return fetchAllEnabledRun().results(); }

    public record FetchRun(List<FetchResultResponse> results, long remainingSources) {}
    public FetchRun fetchAllEnabledRun() {
        long stopAt = deadline();
        long enabled = sourceRepository.countByEnabledTrue();
        List<FeedSource> sources = sourceRepository.findDueSources(clock.instant());
        List<FetchResultResponse> results = new ArrayList<>();
        List<Article> allSaved = new ArrayList<>();
        long attemptedSources = 0;
        for (FeedSource source : sources) {
            if (expired(stopAt)) break;
            FetchOutcome outcome = fetchInternal(source, stopAt);
            if (!"DEFERRED".equals(outcome.result().sourceStatus())) attemptedSources++;
            results.add(outcome.result());
            // Preserve counts for all stored articles while bounding the auto-enrichment candidate list.
            int remaining = Math.max(0, 100 - allSaved.size());
            if (remaining > 0)
                allSaved.addAll(outcome.savedArticles().subList(0, Math.min(remaining, outcome.savedArticles().size())));
        }
        enrichQuietly(allSaved);
        return new FetchRun(results, Math.max(0, enabled - attemptedSources));
    }

    /**
     * Fetches a single source (manual trigger), enriching up to the
     * batch limit of its new articles. Never throws for feed/network
     * problems — they are returned as an error result.
     */
    public FetchResultResponse fetchSource(FeedSource source) {
        FetchOutcome outcome = fetchInternal(source, deadline());
        enrichQuietly(outcome.savedArticles());
        return outcome.result();
    }

    /** One source's fetch result plus the articles it newly stored. */
    private record FetchOutcome(FetchResultResponse result, List<Article> savedArticles, long nextCursor) {
    }

    private FetchOutcome fetchInternal(FeedSource source, long deadline) {
        if (expired(deadline) || !concurrentFetches.tryAcquire()) return unavailable(source);
        String claim = java.util.UUID.randomUUID().toString();
        boolean claimed = false;
        long nextCursor = -1;
        FetchOutcome stored = null;
        try {
            java.time.Instant now = clock.instant();
            claimed = sourceRepository.claim(source.getId(), claim, now, now.plusSeconds(900), source.getSourceVersion()) == 1;
            if (!claimed) return unavailable(source);
            FeedSource claimedSource = sourceRepository.findById(source.getId()).orElseThrow();
            if (!claim.equals(claimedSource.getFetchClaimToken())) return unavailable(source);
            if (expired(deadline)) return unavailable(source);
            try (InputStream input = contentFetcher.fetch(claimedSource.getUrl(), deadline)) {
            SyndFeedInput parser = new SyndFeedInput();
            parser.setAllowDoctypes(false);
            SyndFeed feed = parser.build(new XmlReader(input));
            stored = storeEntries(claimedSource, feed.getEntries(), claim, deadline);
            nextCursor = stored.nextCursor();
            return stored;
            }
        } catch (Exception e) {
            if (stored != null) return stored; // a stream-close failure cannot undo committed rows
            // Source id only: the stored URL is not echoed into logs.
            log.warn("Failed to fetch feed source {}: {}", source.getId(), e.getClass().getSimpleName());
            return new FetchOutcome(
                    FetchResultResponse.failure(source.getId(), source.getName(),
                            e.getClass().getSimpleName() + ": feed unavailable"), List.of(), -1);
        } finally {
            try { if (claimed) sourceRepository.release(source.getId(), claim, clock.instant(), nextCursor, source.getSourceVersion()); }
            catch (RuntimeException releaseFailure) { log.warn("Feed lease release failed for source {}", source.getId()); }
            finally { concurrentFetches.release(); }
        }
    }

    private static FetchOutcome unavailable(FeedSource source) {
        return new FetchOutcome(FetchResultResponse.deferred(source.getId(), source.getName(),
                "Source disabled, already fetching, run deadline or concurrency limit reached"), List.of(), -1);
    }

    private FetchOutcome storeEntries(FeedSource source, List<SyndEntry> entries, String claim, long deadline) {
        int duplicate = 0, invalid = 0, errors = 0, visited = 0;
        List<Article> saved = new ArrayList<>();
        Set<String> seenUrls = new HashSet<>(), seenHashes = new HashSet<>();
        int n = entries.size(), window = Math.min(n, MAX_ENTRIES_PER_FEED);
        int start = n == 0 ? 0 : (int)Math.floorMod(source.getFetchCursor(), n);
        for (int i = 0; i < window; i++) {
            if (expired(deadline)) break;
            visited++;
            SyndEntry entry = entries.get((start + i) % n);
            Article article;
            try { article = toArticle(source, entry); }
            catch (RuntimeException badEntry) { invalid++; continue; }
            if (article == null) { invalid++; continue; }
            String canonical = canonicalUrl(article.getUrl());
            try {
                if (seenUrls.contains(canonical) || seenHashes.contains(article.getContentHash()) || existsCanonicalUrl(article.getUrl())
                        || articleRepository.existsByContentHash(article.getContentHash()) || matchesLegacyIdentity(article.getUrl(), entry.getTitle())) {
                    seenUrls.add(canonical); seenHashes.add(article.getContentHash()); duplicate++; continue;
                }
                if (expired(deadline)) { visited--; break; }
                saved.add(articleRepository.saveClaimed(article, sourceRepository, claim, source.getSourceVersion(), clock.instant()));
                seenUrls.add(canonical); seenHashes.add(article.getContentHash());
            } catch (org.springframework.dao.DataIntegrityViolationException conflict) {
                try {
                    if (existsCanonicalUrl(article.getUrl()) || articleRepository.existsByContentHash(article.getContentHash())) {
                        seenUrls.add(canonical); seenHashes.add(article.getContentHash()); duplicate++;
                    } else errors++;
                } catch (RuntimeException lookupFailure) { errors++; }
            } catch (RuntimeException badEntry) {
                errors++;
                log.warn("Article lookup/storage failed for source {}", source.getId());
            }
        }
        long nextCursor = n == 0 ? 0 : (start + visited) % n;
        int truncated = n - visited;
        int skipped = duplicate + invalid + truncated;
        boolean timedOut = visited < window;
        log.info("Fetched source {}: {} entries, {} new, {} duplicate, {} invalid, {} deferred, {} failed",
                source.getId(), n, saved.size(), duplicate, invalid, truncated, errors);
        String error = errors > 0 ? errors + " entries failed; other valid entries were retained" : null;
        if (timedOut) error = (error == null ? "" : error + "; ") + "Run deadline reached; remaining entries deferred";
        return new FetchOutcome(new FetchResultResponse(source.getId(), source.getName(),
                n, saved.size(), skipped, duplicate, invalid, truncated, errors, error,
                timedOut || errors > 0 ? "PARTIAL" : "COMPLETED"), saved, nextCursor);
    }

    private boolean existsCanonicalUrl(String url) {
        return articleRepository.existsByCanonicalUrlSha256(com.yumu.insightfeed.model.CanonicalArticleUrl.digest(url));
    }
    private boolean matchesLegacyIdentity(String url, String title) {
        // V1 identity lowercased the whole URL. Only accept an old hash hit
        // if its real stored URL is equivalent (do not conflate path/query case).
        return articleRepository.findByContentHash(legacyHash(url, title))
                .map(a -> {
                    try { return canonicalUrl(a.getUrl()).equals(canonicalUrl(url)); }
                    catch (RuntimeException oldInvalidUrl) { return false; }
                }).orElse(false);
    }

    /** LLM enrichment must never fail a fetch that already stored articles. */
    private void enrichQuietly(List<Article> saved) {
        try {
            dispatchSummaries.accept(saved);
        } catch (RuntimeException e) {
            log.warn("Post-fetch enrichment failed; pending rows retained");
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
        Article article = new Article(source, truncate(title, 512), url, contentHash(url, truncate(title, 512)));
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
     * V2 identity: only scheme and hostname are case-insensitive. Path/query/
     * fragment bytes stay distinct. Cross-URL equal body text is not sufficient
     * to collapse separately published articles. Old hashes remain untouched.
     */
    static String contentHash(String url, String title) {
        return HexFormat.of().formatHex(sha256("v2\n" + canonicalUrl(url) + "\n" + normalizeTitle(title)));
    }
    static String legacyHash(String url, String title) {
        return HexFormat.of().formatHex(sha256(normalizeTitle(url) + "\n" + normalizeTitle(title)));
    }
    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static String canonicalUrl(String value) { return com.yumu.insightfeed.model.CanonicalArticleUrl.canonical(value); }
    private static String normalizeTitle(String value) {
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
