package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.SummaryStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ArticleRepository extends JpaRepository<Article, Long> {

    boolean existsByUrl(String url);

    boolean existsByContentHash(String contentHash);
    boolean existsBySourceId(Long sourceId);

    /**
     * Paged article search. Both filters are optional:
     * {@code keyword} matches title/content (substring), {@code tag}
     * matches a whole tag in {@code article_tag} exactly
     * (case-insensitive) — searching "ai" no longer matches articles
     * tagged "said" or "available" the way the old comma-separated
     * {@code LIKE '%ai%'} did. The tag join can fan out to one row per
     * tag, so the query is DISTINCT with a matching count query to
     * keep page contents and totals duplicate-free.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "source")
    @Query(value = """
            SELECT DISTINCT a FROM Article a
            LEFT JOIN a.tags t
            WHERE (:keyword IS NULL
                   OR LOWER(a.title) LIKE LOWER(CONCAT('%', :keyword, '%')) ESCAPE '!'
                   OR LOWER(a.content) LIKE LOWER(CONCAT('%', :keyword, '%')) ESCAPE '!')
              AND (:tag IS NULL
                   OR LOWER(t) = LOWER(:tag))
            """,
            countQuery = """
            SELECT COUNT(DISTINCT a) FROM Article a
            LEFT JOIN a.tags t
            WHERE (:keyword IS NULL
                   OR LOWER(a.title) LIKE LOWER(CONCAT('%', :keyword, '%')) ESCAPE '!'
                   OR LOWER(a.content) LIKE LOWER(CONCAT('%', :keyword, '%')) ESCAPE '!')
              AND (:tag IS NULL
                   OR LOWER(t) = LOWER(:tag))
            """)
    Page<Article> search(@Param("keyword") String keyword,
                         @Param("tag") String tag,
                         Pageable pageable);

    /**
     * Articles still waiting for an LLM summary, oldest fetched first.
     * FAILED articles have no summary, so they are naturally retried.
     */
    @Query("""
            SELECT a FROM Article a
            WHERE a.aiSummary IS NULL OR a.aiSummary = ''
            ORDER BY a.fetchedAt ASC, a.id ASC
            """)
    List<Article> findMissingSummaries(Pageable pageable);

    @Query("""
            SELECT a FROM Article a
            WHERE (a.aiSummary IS NULL OR a.aiSummary = '')
              AND a.summaryAttempts < :maxAttempts
              AND (a.summaryNextRetryAt IS NULL OR a.summaryNextRetryAt <= :now)
              AND (a.summaryClaimUntil IS NULL OR a.summaryClaimUntil <= :now)
            ORDER BY a.fetchedAt ASC, a.id ASC
            """)
    List<Article> findEligibleSummaries(@Param("now") Instant now,
            @Param("maxAttempts") int maxAttempts, Pageable pageable);

    @org.springframework.data.jpa.repository.Modifying(clearAutomatically = true, flushAutomatically = true)
    @org.springframework.transaction.annotation.Transactional
    @Query("""
            UPDATE Article a SET a.summaryClaimUntil = :until,
                   a.summaryAttempts = a.summaryAttempts + 1,
                   a.rowVersion = a.rowVersion + 1
            WHERE a.id = :id AND (a.aiSummary IS NULL OR a.aiSummary = '')
              AND a.summaryAttempts < :maxAttempts
              AND (a.summaryNextRetryAt IS NULL OR a.summaryNextRetryAt <= :now)
              AND (a.summaryClaimUntil IS NULL OR a.summaryClaimUntil <= :now)
            """)
    int claimSummary(@Param("id") Long id, @Param("now") Instant now,
                     @Param("until") Instant until, @Param("maxAttempts") int maxAttempts);


    /**
     * Articles whose effective time (publishedAt, falling back to
     * fetchedAt for undated entries) lies in {@code [start, end)}, with
     * source and tags eagerly loaded for digest aggregation / DTO
     * mapping. DISTINCT collapses the tag join fan-out.
     */
    @Query("""
            SELECT DISTINCT a FROM Article a
            JOIN FETCH a.source
            LEFT JOIN FETCH a.tags
            WHERE COALESCE(a.publishedAt, a.fetchedAt) >= :start
              AND COALESCE(a.publishedAt, a.fetchedAt) < :end
            """)
    List<Article> findByEffectiveTimeRange(@Param("start") Instant start,
                                           @Param("end") Instant end);

    /**
     * Article with its source and tags eagerly loaded, for DTO mapping
     * outside a transaction.
     */
    @Query("""
            SELECT DISTINCT a FROM Article a
            JOIN FETCH a.source
            LEFT JOIN FETCH a.tags
            WHERE a.id = :id
            """)
    Optional<Article> findWithSourceById(@Param("id") Long id);

    String RANGE = "((a.publishedAt >= :start AND a.publishedAt < :end) "
            + "OR (a.publishedAt IS NULL AND a.fetchedAt >= :start AND a.fetchedAt < :end))";

    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "source")
    @Query("SELECT a FROM Article a WHERE " + RANGE
            + " ORDER BY CASE WHEN a.aiSummary IS NULL OR TRIM(a.aiSummary) = '' THEN 1 ELSE 0 END,"
            + " COALESCE(a.publishedAt,a.fetchedAt) DESC,a.id DESC")
    List<Article> topDigest(@Param("start") Instant start, @Param("end") Instant end, Pageable pageable);

    @Query("SELECT COUNT(a) FROM Article a WHERE " + RANGE)
    long countDigest(@Param("start") Instant start, @Param("end") Instant end);

    @Query("SELECT LOWER(TRIM(t)) AS label, COUNT(DISTINCT a.id) AS count FROM Article a JOIN a.tags t WHERE "
            + RANGE + " AND TRIM(t) <> '' GROUP BY LOWER(TRIM(t)) ORDER BY COUNT(DISTINCT a.id) DESC, LOWER(TRIM(t)) ASC")
    List<DigestCount> digestTags(@Param("start") Instant start, @Param("end") Instant end, Pageable pageable);

    @Query("SELECT a.source.name AS label, COUNT(a) AS count FROM Article a WHERE " + RANGE
            + " GROUP BY a.source.name ORDER BY COUNT(a) DESC, a.source.name ASC")
    List<DigestCount> digestSources(@Param("start") Instant start, @Param("end") Instant end, Pageable pageable);

    interface DigestCount {
        String getLabel();
        long getCount();
    }


    /** Enrichment counts grouped by lifecycle status (stats endpoint). */
    @Query("""
            SELECT a.summaryStatus AS status, COUNT(a) AS count
            FROM Article a
            GROUP BY a.summaryStatus
            """)
    List<StatusCount> countBySummaryStatus();

    /** Token/attempt totals and latest summary time (stats endpoint). */
    @Query("""
            SELECT COALESCE(SUM(a.summaryAttempts), 0) AS totalAttempts,
                   COALESCE(SUM(a.promptTokens), 0) AS totalPromptTokens,
                   COALESCE(SUM(a.completionTokens), 0) AS totalCompletionTokens,
                   MAX(a.summarizedAt) AS lastSummarizedAt
            FROM Article a
            """)
    EnrichmentTotals enrichmentTotals();

    interface StatusCount {
        SummaryStatus getStatus();

        long getCount();
    }

    interface EnrichmentTotals {
        long getTotalAttempts();

        long getTotalPromptTokens();

        long getTotalCompletionTokens();

        Instant getLastSummarizedAt();
    }
}
