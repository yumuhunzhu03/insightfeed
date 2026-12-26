package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.FeedSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface FeedSourceRepository extends JpaRepository<FeedSource, Long> {

    boolean existsByUrl(String url);

    List<FeedSource> findByEnabledTrue();
}
