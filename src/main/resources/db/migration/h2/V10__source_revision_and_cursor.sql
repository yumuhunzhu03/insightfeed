
ALTER TABLE feed_source ADD COLUMN source_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE feed_source ADD COLUMN fetch_cursor BIGINT NOT NULL DEFAULT 0;
CREATE INDEX idx_article_claim_expiry ON article(summary_claim_until);
