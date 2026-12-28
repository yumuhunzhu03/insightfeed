package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class DigestControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ArticleRepository articleRepository;

    @Autowired
    private FeedSourceRepository sourceRepository;

    @BeforeEach
    void setUp() {
        articleRepository.deleteAll();
        sourceRepository.deleteAll();
        FeedSource source = sourceRepository.save(
                new FeedSource("Feed A", "https://a.example.com/rss.xml", "tech"));
        Article article = new Article(source, "Digest story",
                "https://example.com/digest-story", "hash-digest");
        // 2026-12-27 12:00 in Asia/Shanghai.
        article.setPublishedAt(Instant.parse("2026-12-27T04:00:00Z"));
        article.setAiSummary("A story for the digest.");
        article.setTags(java.util.Set.of("ai", "digest"));
        articleRepository.save(article);
    }

    @Test
    void dailyDigestReturnsShape() throws Exception {
        mockMvc.perform(get("/api/digest/daily").param("date", "2026-12-27"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value("2026-12-27"))
                .andExpect(jsonPath("$.totalCount").value(1))
                .andExpect(jsonPath("$.articles", hasSize(1)))
                .andExpect(jsonPath("$.articles[0].title").value("Digest story"))
                .andExpect(jsonPath("$.articles[0].publishedAt")
                        .value("2026-12-27T04:00:00Z"))
                .andExpect(jsonPath("$.topTags[0].tag").value("ai"))
                .andExpect(jsonPath("$.topTags[0].count").value(1))
                .andExpect(jsonPath("$.sources[0].sourceName").value("Feed A"))
                .andExpect(jsonPath("$.sources[0].count").value(1));
    }

    @Test
    void emptyDayIsOkWithZeroCounts() throws Exception {
        mockMvc.perform(get("/api/digest/daily").param("date", "2026-01-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCount").value(0))
                .andExpect(jsonPath("$.articles", hasSize(0)))
                .andExpect(jsonPath("$.topTags", hasSize(0)))
                .andExpect(jsonPath("$.sources", hasSize(0)));
    }

    @Test
    void invalidDateIsBadRequest() throws Exception {
        mockMvc.perform(get("/api/digest/daily").param("date", "27-12-2026"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/digest/daily").param("date", "not-a-date"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void limitParamIsHonored() throws Exception {
        mockMvc.perform(get("/api/digest/daily")
                        .param("date", "2026-12-27").param("limit", "0"))
                .andExpect(status().isOk())
                // limit is clamped to at least 1 rather than erroring.
                .andExpect(jsonPath("$.articles", hasSize(1)));
    }
}
