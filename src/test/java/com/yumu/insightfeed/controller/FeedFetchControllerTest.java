package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import com.yumu.insightfeed.service.FeedContentFetcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Manual fetch trigger endpoints, with the HTTP layer stubbed to serve
 * the sample feed so the test runs offline.
 */
@SpringBootTest(properties = "insightfeed.admin.token=test-only-admin-token-0000000000000000")
@AutoConfigureMockMvc
class FeedFetchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FeedSourceRepository sourceRepository;

    @Autowired
    private ArticleRepository articleRepository;

    @MockitoBean
    private FeedContentFetcher contentFetcher;

    private FeedSource source;

    @BeforeEach
    void setUp() throws Exception {
        articleRepository.deleteAll();
        sourceRepository.deleteAll();
        source = sourceRepository.save(
                new FeedSource("Sample Tech Feed", "https://example.com/rss.xml", "tech"));
        when(contentFetcher.fetch(anyString(), org.mockito.ArgumentMatchers.anyLong()))
                .thenAnswer(invocation -> new ClassPathResource("sample-feed.xml").getInputStream());
    }

    @Test
    void fetchSingleSourceReturnsSummary() throws Exception {
        mockMvc.perform(post("/api/sources/{id}/fetch", source.getId()).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sourceId").value(source.getId()))
                .andExpect(jsonPath("$.fetchedCount").value(4))
                .andExpect(jsonPath("$.newCount").value(3))
                .andExpect(jsonPath("$.skippedCount").value(1))
                .andExpect(jsonPath("$.error").value(nullValue()));
    }

    @Test
    void fetchAllReturnsSummaryPerEnabledSource() throws Exception {
        mockMvc.perform(post("/api/sources/fetch-all").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].newCount").value(3));
    }

    @Test
    void fetchMissingSourceReturns404() throws Exception {
        mockMvc.perform(post("/api/sources/{id}/fetch", 999999).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
    }
}
