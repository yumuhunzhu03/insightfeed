package com.yumu.insightfeed.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.hasKey;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Actuator exposure is deliberately minimal: health (no details) and
 * info are reachable, everything else (metrics, env, ...) is not.
 */
@SpringBootTest(properties = "insightfeed.admin.token=test-only-admin-token-0000000000000000")
@AutoConfigureMockMvc
class ActuatorEndpointsTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthIsUpWithoutDetails() throws Exception {
        mockMvc.perform(get("/actuator/health").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$", not(hasKey("components"))))
                .andExpect(jsonPath("$", not(hasKey("details"))));
    }

    @Test
    void infoShowsAppNameAndVersion() throws Exception {
        mockMvc.perform(get("/actuator/info").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.app.name").value("InsightFeed"))
                .andExpect(jsonPath("$.app.version").exists());
    }

    @Test
    void metricsAndEnvAreNotExposed() throws Exception {
        mockMvc.perform(get("/actuator/metrics").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/actuator/env").header("Authorization", "Bearer test-only-admin-token-0000000000000000"))
                .andExpect(status().isNotFound());
    }
}
