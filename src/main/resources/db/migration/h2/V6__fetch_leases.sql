ALTER TABLE feed_source ADD COLUMN fetch_claim_token VARCHAR(36) NULL;
ALTER TABLE feed_source ADD COLUMN fetch_claim_until TIMESTAMP(6) WITH TIME ZONE NULL;
ALTER TABLE feed_source ADD COLUMN last_fetch_at TIMESTAMP(6) WITH TIME ZONE NULL;
CREATE INDEX idx_feed_source_queue ON feed_source (enabled, last_fetch_at);
