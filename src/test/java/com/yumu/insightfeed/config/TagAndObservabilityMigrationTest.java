package com.yumu.insightfeed.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Proves the V3/V4 data migrations on H2 with pre-migration rows:
 * migrate a scratch database to V2, seed articles with messy
 * comma-separated tags (and one pre-existing summary), then migrate
 * to latest and check the tag rows, the dropped CSV column, and the
 * summary-status backfill. The MySQL scripts mirror this logic but
 * cannot run here (no MySQL in the test environment).
 */
class TagAndObservabilityMigrationTest {

    @Test
    void csvTagsAndSummaryStatusMigrateFromV2() {
        String url = "jdbc:h2:mem:insightfeed-migration-test;"
                + "DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE";
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource(url, "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/h2")
                .target("2")
                .load()
                .migrate();

        jdbc.update("INSERT INTO feed_source "
                + "(name, url, category, enabled, created_at, updated_at) "
                + "VALUES ('Feed', 'https://example.com/rss.xml', 'tech', TRUE, "
                + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)");
        // Messy CSV: spaces, uppercase, duplicates, empty entries.
        jdbc.update("INSERT INTO article "
                + "(source_id, title, url, ai_summary, tags, content_hash, fetched_at) "
                + "VALUES (1, 'Summarized', 'https://example.com/a', 'Old summary.', "
                + "' AI, llm ,AI,, backend ,,available ', 'hash-a', CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO article "
                + "(source_id, title, url, ai_summary, tags, content_hash, fetched_at) "
                + "VALUES (1, 'No tags', 'https://example.com/b', NULL, "
                + "NULL, 'hash-b', CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO article "
                + "(source_id, title, url, ai_summary, tags, content_hash, fetched_at) "
                + "VALUES (1, 'Blank tags', 'https://example.com/c', NULL, "
                + "' , , ', 'hash-c', CURRENT_TIMESTAMP)");

        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration/h2")
                .load()
                .migrate();

        assertThat(jdbc.queryForList("SELECT source_name_at_fetch FROM article ORDER BY id", String.class))
                .containsExactly("Feed", "Feed", "Feed");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM article WHERE canonical_url_sha256 IS NOT NULL", Long.class)).isEqualTo(3);
        List<String> tags = jdbc.queryForList(
                "SELECT tag FROM article_tag WHERE article_id = 1 ORDER BY tag",
                String.class);
        assertThat(tags).containsExactly("ai", "available", "backend", "llm");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM article_tag WHERE article_id IN (2, 3)",
                Long.class)).isZero();

        List<String> articleColumns = jdbc.queryForList(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'ARTICLE'",
                String.class);
        assertThat(articleColumns).doesNotContain("TAGS");

        // V4 backfill: pre-summarized row is SUCCEEDED, others PENDING,
        // attempts default to 0, unknown usage/time stays NULL.
        assertThat(jdbc.queryForList(
                "SELECT summary_status FROM article ORDER BY id", String.class))
                .containsExactly("SUCCEEDED", "PENDING", "PENDING");
        assertThat(jdbc.queryForList(
                "SELECT summary_attempts FROM article ORDER BY id", Integer.class))
                .containsExactly(0, 0, 0);
        assertThat(jdbc.queryForObject(
                "SELECT summarized_at FROM article WHERE id = 1", Object.class))
                .isNull();
        assertThat(jdbc.queryForObject(
                "SELECT prompt_tokens FROM article WHERE id = 1", Object.class))
                .isNull();
    }
}
