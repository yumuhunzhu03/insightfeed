package com.yumu.insightfeed.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yumu.insightfeed.dto.FeedSourceRequest;
import com.yumu.insightfeed.repository.ArticleRepository;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "insightfeed.admin.token=test-only-admin-token-0000000000000000")
@AutoConfigureMockMvc
class FeedSourceControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FeedSourceRepository repository;

    @Autowired
    private ArticleRepository articleRepository;

    @BeforeEach
    void cleanUp() {
        // Articles reference sources; delete them first so cleanup does
        // not depend on test class execution order (shared test DB).
        articleRepository.deleteAll();
        repository.deleteAll();
    }

    @Test
    void createThenListAndGet() throws Exception {
        String body = objectMapper.writeValueAsString(
                new FeedSourceRequest("Hacker News", "https://hnrss.org/frontpage", "tech", true));

        String response = mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Hacker News"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andReturn().getResponse().getContentAsString();

        long id = objectMapper.readTree(response).get("id").asLong();

        mockMvc.perform(get("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));

        mockMvc.perform(get("/api/sources/{id}", id).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("https://hnrss.org/frontpage"));
    }

    @Test
    void createWithInvalidUrlReturns400() throws Exception {
        String body = objectMapper.writeValueAsString(
                new FeedSourceRequest("Bad", "not-a-url", "tech", true));

        mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createWithPrivateOrNonHttpUrlReturns400() throws Exception {
        for (String url : List.of(
                "http://127.0.0.1:8080/admin",
                "http://169.254.169.254/latest/meta-data/",
                "http://localhost/feed",
                "ftp://example.com/feed",
                "https://user:secret@example.com/feed")) {
            String body = objectMapper.writeValueAsString(
                    new FeedSourceRequest("Bad", url, "tech", true));
            mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
        assertThat(repository.count()).isZero();
    }

    @Test
    void createDuplicateUrlReturns409() throws Exception {
        String body = objectMapper.writeValueAsString(
                new FeedSourceRequest("HN", "https://hnrss.org/frontpage", "tech", true));

        mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict());
    }

    @Test
    void updateAndDelete() throws Exception {
        String createBody = objectMapper.writeValueAsString(
                new FeedSourceRequest("HN", "https://hnrss.org/frontpage", "tech", true));
        String response = mockMvc.perform(post("/api/sources").header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = objectMapper.readTree(response).get("id").asLong();

        String updateBody = objectMapper.writeValueAsString(
                new FeedSourceRequest("Hacker News", "https://hnrss.org/frontpage", "news", false));
        mockMvc.perform(put("/api/sources/{id}", id).header("Authorization", "Bearer test-only-admin-token-0000000000000000")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Hacker News"))
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(delete("/api/sources/{id}", id).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/sources/{id}", id).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
    }

    @Test
    void getMissingReturns404() throws Exception {
        mockMvc.perform(get("/api/sources/{id}", 999999).header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
    }
}
