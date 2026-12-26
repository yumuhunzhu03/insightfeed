package com.yumu.insightfeed.config;

import com.yumu.insightfeed.model.FeedSource;
import com.yumu.insightfeed.repository.FeedSourceRepository;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Seeds a few default RSS sources in the dev profile only, so the API has
 * something to show before the fetching service lands.
 */
@Configuration
@Profile("dev")
public class DevDataSeeder {

    @Bean
    CommandLineRunner seedSources(FeedSourceRepository repository) {
        return args -> {
            if (repository.count() > 0) {
                return;
            }
            repository.save(new FeedSource("Hacker News", "https://hnrss.org/frontpage", "tech"));
            repository.save(new FeedSource("BBC Technology", "https://feeds.bbci.co.uk/news/technology/rss.xml", "tech"));
            repository.save(new FeedSource("arXiv CS.AI", "https://rss.arxiv.org/rss/cs.AI", "ai"));
        };
    }
}
