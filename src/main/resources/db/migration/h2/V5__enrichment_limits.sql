ALTER TABLE article ADD COLUMN row_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE article ADD COLUMN summary_claim_until TIMESTAMP(6) WITH TIME ZONE NULL;
ALTER TABLE article ADD COLUMN summary_next_retry_at TIMESTAMP(6) WITH TIME ZONE NULL;
CREATE INDEX idx_article_summary_queue ON article (summary_status, summary_next_retry_at, summary_claim_until, fetched_at);
CREATE TABLE llm_daily_budget (
    budget_date DATE PRIMARY KEY,
    reserved_requests INT NOT NULL,
    reserved_tokens BIGINT NOT NULL
);
CREATE TABLE llm_request_usage (
    request_id VARCHAR(36) PRIMARY KEY,
    budget_date DATE NOT NULL,
    started_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    finished_at TIMESTAMP(6) WITH TIME ZONE NULL,
    reserved_tokens INT NOT NULL,
    outcome VARCHAR(24) NOT NULL,
    prompt_tokens INT NULL,
    completion_tokens INT NULL
);
CREATE INDEX idx_llm_usage_day ON llm_request_usage (budget_date);
