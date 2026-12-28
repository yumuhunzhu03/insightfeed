package com.yumu.insightfeed.repository;

import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import java.time.Instant;
import java.util.Set;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class ArticleRepositoryTest {

    @Autowired
    private ArticleRepository articleRepository;

    @Autowired
    private FeedSourceRepository sourceRepository;

    private FeedSource source;

    @BeforeEach
    void setUp() {
        source = sourceRepository.save(
                new FeedSource("Test Feed", "https://example.com/rss.xml", "tech"));

        Article ai = new Article(source, "AI agents get better at browsing",
                "https://example.com/ai-agents", "hash-ai");
        ai.setContent("New research on LLM agents.");
        ai.setAiSummary("LLM agents improve at web browsing.");
        ai.setTags(Set.of("ai", "llm", "agents"));
        ai.setPublishedAt(Instant.now().minus(1, ChronoUnit.HOURS));
        articleRepository.save(ai);

        Article java = new Article(source, "Java 21 virtual threads in practice",
                "https://example.com/java21", "hash-java");
        java.setContent("Virtual threads simplify concurrent backend code.");
        java.setTags(Set.of("java", "backend", "said", "available"));
        java.setPublishedAt(Instant.now().minus(2, ChronoUnit.HOURS));
        articleRepository.save(java);
    }

    @Test
    void searchWithoutFiltersReturnsAll() {
        Page<Article> page = articleRepository.search(null, null, PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(2);
    }

    @Test
    void searchByKeywordMatchesTitleAndContent() {
        Page<Article> page = articleRepository.search("virtual threads", null, PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getTitle()).contains("Java 21");
    }

    @Test
    void searchByTagFilters() {
        Page<Article> page = articleRepository.search(null, "llm", PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getTags()).contains("agents");
    }

    @Test
    void searchByTagIsExactNotSubstring() {
        // The Java article is tagged "said"/"available", which contain
        // "ai" as a substring; exact tag matching must not return it.
        Page<Article> page = articleRepository.search(null, "ai", PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(1);
        assertThat(page.getContent().get(0).getTitle()).contains("AI agents");

        // Case-insensitive, but still whole-tag.
        assertThat(articleRepository.search(null, "AI", PageRequest.of(0, 10))
                .getTotalElements()).isEqualTo(1);
        assertThat(articleRepository.search(null, "agent", PageRequest.of(0, 10))
                .getTotalElements()).isZero();
    }

    @Test
    void pagedSearchHasNoDuplicatesFromTagJoin() {
        // Each article has several tags; the join must not duplicate
        // rows in the page or inflate the total.
        Page<Article> page = articleRepository.search(null, null, PageRequest.of(0, 10));
        assertThat(page.getTotalElements()).isEqualTo(2);
        assertThat(page.getContent()).hasSize(2);
        assertThat(page.getContent().stream().map(Article::getId).distinct().count())
                .isEqualTo(2);
    }

    @Test
    void dedupChecksByUrlAndHash() {
        assertThat(articleRepository.existsByUrl("https://example.com/ai-agents")).isTrue();
        assertThat(articleRepository.existsByContentHash("hash-ai")).isTrue();
        assertThat(articleRepository.existsByUrl("https://example.com/new")).isFalse();
        assertThat(articleRepository.existsByContentHash("hash-new")).isFalse();
    }
}
