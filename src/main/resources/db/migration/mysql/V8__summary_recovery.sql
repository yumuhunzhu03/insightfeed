ALTER TABLE article ADD COLUMN summary_claim_id VARCHAR(36) NULL;
ALTER TABLE llm_request_usage ADD COLUMN article_id BIGINT NULL;
ALTER TABLE llm_request_usage ADD COLUMN claim_id VARCHAR(36) NULL;
CREATE INDEX idx_llm_usage_claim ON llm_request_usage (article_id, claim_id);
CREATE TABLE summary_recovery_event (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    article_id BIGINT NOT NULL,
    previous_status VARCHAR(16) NOT NULL,
    previous_attempts INT NOT NULL,
    previous_claim_id VARCHAR(36) NULL,
    recovered_at DATETIME(6) NOT NULL
);
UPDATE article SET summary_status='EXHAUSTED'
 WHERE (ai_summary IS NULL OR ai_summary='')
   AND summary_attempts >= 3 AND summary_claim_until IS NULL;
