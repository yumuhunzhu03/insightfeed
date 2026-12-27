package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.Article;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ArticleRepository extends JpaRepository<Article, Long> {

    boolean existsByUrl(String url);

    boolean existsByContentHash(String contentHash);

    /**
     * Paged article search. Both filters are optional:
     * {@code keyword} matches title/content, {@code tag} matches the
     * comma-separated tags column.
     */
    @Query("""
            SELECT a FROM Article a
            WHERE (:keyword IS NULL
                   OR LOWER(a.title) LIKE LOWER(CONCAT('%', :keyword, '%'))
                   OR LOWER(a.content) LIKE LOWER(CONCAT('%', :keyword, '%')))
              AND (:tag IS NULL
                   OR LOWER(a.tags) LIKE LOWER(CONCAT('%', :tag, '%')))
            """)
    Page<Article> search(@Param("keyword") String keyword,
                         @Param("tag") String tag,
                         Pageable pageable);

    /** Articles still waiting for an LLM summary, oldest fetched first. */
    @Query("""
            SELECT a FROM Article a
            WHERE a.aiSummary IS NULL OR a.aiSummary = ''
            ORDER BY a.fetchedAt ASC, a.id ASC
            """)
    List<Article> findMissingSummaries(Pageable pageable);

    /**
     * Articles whose effective time (publishedAt, falling back to
     * fetchedAt for undated entries) lies in {@code [start, end)}, with
     * sources eagerly loaded for digest aggregation / DTO mapping.
     */
    @Query("""
            SELECT a FROM Article a JOIN FETCH a.source
            WHERE COALESCE(a.publishedAt, a.fetchedAt) >= :start
              AND COALESCE(a.publishedAt, a.fetchedAt) < :end
            """)
    List<Article> findByEffectiveTimeRange(@Param("start") LocalDateTime start,
                                           @Param("end") LocalDateTime end);

    /** Article with its source eagerly loaded, for DTO mapping outside a tx. */
    @Query("SELECT a FROM Article a JOIN FETCH a.source WHERE a.id = :id")
    Optional<Article> findWithSourceById(@Param("id") Long id);
}
