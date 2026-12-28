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
    @Query(value = """
            SELECT DISTINCT a FROM Article a
            LEFT JOIN a.tags t
            WHERE (:keyword IS NULL
                   OR LOWER(a.title) LIKE LOWER(CONCAT('%', :keyword, '%'))
                   OR LOWER(a.content) LIKE LOWER(CONCAT('%', :keyword, '%')))
              AND (:tag IS NULL
                   OR LOWER(t) = LOWER(:tag))
            """,
            countQuery = """
            SELECT COUNT(DISTINCT a) FROM Article a
            LEFT JOIN a.tags t
            WHERE (:keyword IS NULL
                   OR LOWER(a.title) LIKE LOWER(CONCAT('%', :keyword, '%'))
                   OR LOWER(a.content) LIKE LOWER(CONCAT('%', :keyword, '%')))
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
