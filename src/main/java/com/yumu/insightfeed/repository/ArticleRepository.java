package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.Article;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
}
