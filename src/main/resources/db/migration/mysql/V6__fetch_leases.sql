ALTER TABLE feed_source ADD COLUMN fetch_claim_token VARCHAR(36) NULL;
ALTER TABLE feed_source ADD COLUMN fetch_claim_until DATETIME(6) NULL;
ALTER TABLE feed_source ADD COLUMN last_fetch_at DATETIME(6) NULL;
CREATE INDEX idx_feed_source_queue ON feed_source (enabled, last_fetch_at);
