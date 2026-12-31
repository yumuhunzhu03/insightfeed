package com.yumu.insightfeed.controller;

import com.yumu.insightfeed.model.Article;
import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import com.yumu.insightfeed.service.LlmClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Enrich endpoints with the LLM stubbed out and a fake key configured,
 * so the whole flow runs offline.
 */
@SpringBootTest(properties = {
        "insightfeed.admin.token=test-only-admin-token-0000000000000000",
        "insightfeed.llm.enabled=true",
        "insightfeed.llm.api-key=sk-test-fake-key"
})
@AutoConfigureMockMvc
class ArticleEnrichControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private FeedSourceRepository sourceRepository;

    @Autowired
    private ArticleRepository articleRepository;

    @MockitoBean
    private LlmClient llmClient;

    private Article article;

    @BeforeEach
    void setUp() {
        articleRepository.deleteAll();
        sourceRepository.deleteAll();
        FeedSource source = sourceRepository.save(
                new FeedSource("Sample Tech Feed", "https://example.com/rss.xml", "tech"));
        article = new Article(source, "AI agents get better at browsing",
                "https://example.com/ai-agents", "hash-ai-agents");
        article.setContent("Agents can now browse the web more reliably.");
        article = articleRepository.save(article);
        when(llmClient.summarize(anyString(), anyString()))
                .thenReturn(new LlmClient.LlmSummary(
                        "Agents browse more reliably now.",
                        List.of("ai", "agents", "browsing"),
                        "deepseek-chat", "v1", 90, 30));
    }

    @Test
    void enrichBatchReturnsCounts() throws Exception {
        mockMvc.perform(post("/api/articles/enrich").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attempted").value(1))
                .andExpect(jsonPath("$.succeeded").value(1))
                .andExpect(jsonPath("$.failed").value(0))
                .andExpect(jsonPath("$.disabled").value(false));
    }

    @Test
    void enrichSingleReturnsArticleWithSummaryAndTags() throws Exception {
        mockMvc.perform(post("/api/articles/{id}/enrich", article.getId()).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.aiSummary").value("Agents browse more reliably now."))
                // Tags are a stored set, exposed sorted.
                .andExpect(jsonPath("$.tags[0]").value("agents"))
                .andExpect(jsonPath("$.tags[1]").value("ai"))
                .andExpect(jsonPath("$.tags[2]").value("browsing"))
                .andExpect(jsonPath("$.sourceName").value("Sample Tech Feed"));
    }

    @Test
    void enrichmentStatsAggregatesWithoutErrorDetails() throws Exception {
        mockMvc.perform(post("/api/articles/enrich").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/articles/enrichment-stats").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pending").value(0))
                .andExpect(jsonPath("$.succeeded").value(1))
                .andExpect(jsonPath("$.failed").value(0))
                .andExpect(jsonPath("$.totalAttempts").value(1))
                .andExpect(jsonPath("$.totalPromptTokens").value(90))
                .andExpect(jsonPath("$.totalCompletionTokens").value(30))
                .andExpect(jsonPath("$.lastSummarizedAt").exists())
                .andExpect(jsonPath("$.summaryLastError").doesNotExist());
    }

    @Test
    void enrichMissingArticleReturns404() throws Exception {
        mockMvc.perform(post("/api/articles/{id}/enrich", 999999).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
    }
    @Test void summaryRecoveryIsAdministrativeAndRequiresExplicitChargeAcknowledgement() throws Exception {
        mockMvc.perform(get("/api/articles/summary-recovery")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/articles/{id}/summary-recovery", article.getId())
                .contentType("application/json").content("{\"acknowledgePotentialDuplicateCharge\":true}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/articles/{id}/summary-recovery", article.getId())
                .header("Authorization","Bearer test-only-admin-token-0000000000000000")
                .contentType("application/json").content("{\"acknowledgePotentialDuplicateCharge\":false}"))
                .andExpect(status().isBadRequest());
    }
}
