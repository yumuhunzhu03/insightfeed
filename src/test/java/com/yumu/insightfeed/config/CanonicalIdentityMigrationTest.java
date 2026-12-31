package com.yumu.insightfeed.config;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

class CanonicalIdentityMigrationTest {
    @Test void conflictFailsBeforeDdlAndRetainsBothHistoricalRows() {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:canonical-conflict;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE", "sa", "");
        var jdbc = new JdbcTemplate(ds);
        Flyway.configure().dataSource(ds).locations("classpath:db/migration/h2").target("10").load().migrate();
        jdbc.update("INSERT INTO feed_source(id,name,url,enabled,created_at,updated_at) VALUES(1,'Fixture','https://example.com/feed',true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO article(source_id,title,url,content_hash,fetched_at) VALUES(1,'A','https://example.com/News','a',CURRENT_TIMESTAMP)");
        jdbc.update("INSERT INTO article(source_id,title,url,content_hash,fetched_at) VALUES(1,'B','https://EXAMPLE.com/News','b',CURRENT_TIMESTAMP)");
        assertThatThrownBy(() -> Flyway.configure().dataSource(ds).locations("classpath:db/migration/h2").load().migrate())
                .hasStackTraceContaining("canonical article identity conflict");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM article",Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_name='ARTICLE' AND column_name='CANONICAL_URL_SHA256'",Long.class)).isZero();
    }
}
