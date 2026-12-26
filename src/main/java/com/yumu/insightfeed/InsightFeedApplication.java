package com.yumu.insightfeed;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class InsightFeedApplication {

    public static void main(String[] args) {
        SpringApplication.run(InsightFeedApplication.class, args);
    }
}
