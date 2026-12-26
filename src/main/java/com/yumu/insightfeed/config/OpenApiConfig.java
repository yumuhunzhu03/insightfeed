package com.yumu.insightfeed.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI insightFeedOpenApi() {
        return new OpenAPI().info(new Info()
                .title("InsightFeed API")
                .description("AI-powered news aggregation backend with LLM summaries")
                .version("0.1.0"));
    }
}
