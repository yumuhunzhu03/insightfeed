package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.FeedSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FeedSourceRepository extends JpaRepository<FeedSource, Long> {

    boolean existsByUrl(String url);

    List<FeedSource> findByEnabledTrue();

    @org.springframework.data.jpa.repository.Query(value = """
        SELECT * FROM feed_source WHERE enabled = TRUE
        ORDER BY CASE WHEN last_fetch_at IS NULL THEN 0 ELSE 1 END, last_fetch_at, id LIMIT 20
        """, nativeQuery = true)
    List<FeedSource> findDueSources();

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query(value = """
        UPDATE feed_source SET fetch_claim_token=:token, fetch_claim_until=:until
        WHERE id=:id AND enabled=TRUE AND (fetch_claim_until IS NULL OR fetch_claim_until<=:now)
        """, nativeQuery = true)
    int claim(@org.springframework.data.repository.query.Param("id") Long id,
              @org.springframework.data.repository.query.Param("token") String token,
              @org.springframework.data.repository.query.Param("now") java.time.Instant now,
              @org.springframework.data.repository.query.Param("until") java.time.Instant until);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Query(value = """
        UPDATE feed_source SET fetch_claim_token=NULL, fetch_claim_until=NULL,last_fetch_at=:now
        WHERE id=:id AND fetch_claim_token=:token
        """, nativeQuery = true)
    int release(@org.springframework.data.repository.query.Param("id") Long id,
                @org.springframework.data.repository.query.Param("token") String token,
                @org.springframework.data.repository.query.Param("now") java.time.Instant now);

}
