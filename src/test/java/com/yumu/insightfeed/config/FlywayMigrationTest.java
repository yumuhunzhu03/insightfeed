package com.yumu.insightfeed.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The test database schema comes from Flyway migrations (Hibernate runs
 * in validate mode), so a green context already proves entities and
 * migrated schema agree. This test pins the migration state itself:
 * V1..V4 applied, and the article/article_tag indexes exist.
 */
@SpringBootTest
class FlywayMigrationTest {

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void allMigrationsApplied() {
        List<String> versions = java.util.Arrays.stream(flyway.info().applied())
                .map(info -> info.getVersion().getVersion())
                .toList();
        assertThat(versions).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11");
        assertThat(flyway.info().current().getVersion().getVersion())
                .isEqualTo("11");
    }

    @Test
    void articleIndexesExist() {
        List<String> indexes = jdbcTemplate.queryForList(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES "
                        + "WHERE TABLE_NAME = 'ARTICLE'",
                String.class);
        assertThat(indexes).contains(
                "IDX_ARTICLE_SOURCE_ID",
                "IDX_ARTICLE_PUBLISHED_AT",
                "IDX_ARTICLE_FETCHED_AT",
                "IDX_ARTICLE_URL_SHA256", "UK_ARTICLE_CANONICAL_URL_SHA256",
                "IDX_ARTICLE_SUMMARY_STATUS");

        List<String> tagIndexes = jdbcTemplate.queryForList(
                "SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES "
                        + "WHERE TABLE_NAME = 'ARTICLE_TAG'",
                String.class);
        assertThat(tagIndexes).contains("IDX_ARTICLE_TAG_TAG");

        // V3 dropped the old comma-separated column.
        List<String> articleColumns = jdbcTemplate.queryForList(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_NAME = 'ARTICLE'",
                String.class);
        assertThat(articleColumns)
                .doesNotContain("TAGS")
                .contains("SUMMARY_STATUS", "SUMMARY_ATTEMPTS",
                        "SUMMARY_LAST_ERROR", "SUMMARY_MODEL",
                        "SUMMARY_PROMPT_VERSION", "PROMPT_TOKENS",
                        "COMPLETION_TOKENS", "SUMMARIZED_AT", "CANONICAL_URL_SHA256", "SOURCE_NAME_AT_FETCH");
    }
}
