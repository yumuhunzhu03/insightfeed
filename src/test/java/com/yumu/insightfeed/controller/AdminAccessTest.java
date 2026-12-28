package com.yumu.insightfeed.controller;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class AdminAccessTest {
    @Autowired MockMvc mvc;
    @Test void publicReadButAllManagementRequiresToken() throws Exception {
        mvc.perform(get("/api/articles")).andExpect(status().isOk());
        mvc.perform(get("/api/digest/daily")).andExpect(status().isOk());
        mvc.perform(get("/api/sources")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/sources/fetch-all")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/articles/enrich")).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/sources/1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/articles/enrichment-stats")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/articles/request-usage")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/sources").param("token", "test-only-admin-token-0000000000000000"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/sources").header("Authorization","Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk());
    }
}
