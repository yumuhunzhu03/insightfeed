-- Fresh-install baseline only. V7 creates exact URL SHA-256 uniqueness. V1 remains unchanged for existing history.
-- V1 baseline: schema as previously created by Hibernate (ddl-auto: update)
-- on MySQL 8. Existing databases are baselined at this version
-- (spring.flyway.baseline-on-migrate=true) and then upgraded by V2+;
-- fresh databases run this script for real.
--
-- Timestamps here are still the pre-V2 wall-clock columns
-- (datetime(6), server-local). V2 redefines article timestamps as UTC.

CREATE TABLE feed_source (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    name       VARCHAR(100) NOT NULL,
    url        VARCHAR(512) NOT NULL,
    category   VARCHAR(50)  NULL,
    enabled    BIT(1)       NOT NULL,
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_feed_source_url (url)
) ENGINE = InnoDB;

CREATE TABLE article (
    id           BIGINT        NOT NULL AUTO_INCREMENT,
    source_id    BIGINT        NOT NULL,
    title        VARCHAR(512)  NOT NULL,
    url          VARCHAR(1024) NOT NULL,
    content      TEXT          NULL,
    ai_summary   TEXT          NULL,
    tags         VARCHAR(512)  NULL,
    content_hash VARCHAR(64)   NOT NULL,
    published_at DATETIME(6)   NULL,
    fetched_at   DATETIME(6)   NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_article_content_hash (content_hash),
    KEY idx_article_source_id (source_id),
    KEY idx_article_published_at (published_at),
    KEY idx_article_fetched_at (fetched_at),
    CONSTRAINT fk_article_source
        FOREIGN KEY (source_id) REFERENCES feed_source (id)
) ENGINE = InnoDB;
