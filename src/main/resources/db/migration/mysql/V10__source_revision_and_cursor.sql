
ALTER TABLE feed_source ADD COLUMN source_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE feed_source ADD COLUMN fetch_cursor BIGINT NOT NULL DEFAULT 0;
CREATE INDEX idx_article_claim_expiry ON article(summary_claim_until);
ALTER TABLE feed_source MODIFY url VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL;
