package com.yumu.insightfeed;

import com.yumu.insightfeed.config.DigestProperties;
import com.yumu.insightfeed.config.FetchProperties;
import com.yumu.insightfeed.config.LlmProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({LlmProperties.class, DigestProperties.class, FetchProperties.class})
public class InsightFeedApplication {

    public static void main(String[] args) {
        SpringApplication.run(InsightFeedApplication.class, args);
    }
}
