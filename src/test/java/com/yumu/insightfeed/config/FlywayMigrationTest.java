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
 * V1 + V2 applied, and the article indexes from V1 exist.
 */
@SpringBootTest
class FlywayMigrationTest {

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void baselineAndUtcMigrationsApplied() {
        List<String> versions = java.util.Arrays.stream(flyway.info().applied())
                .map(info -> info.getVersion().getVersion())
                .toList();
        assertThat(versions).containsExactly("1", "2");
        assertThat(flyway.info().current().getVersion().getVersion())
                .isEqualTo("2");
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
                "IDX_ARTICLE_FETCHED_AT");
    }
}
