-- V4 (H2): LLM enrichment observability columns on article.
--
-- summary_status tracks the enrichment lifecycle (PENDING / SUCCEEDED
-- / FAILED, stored as a string); summary_attempts counts enrichment
-- calls (one per article per enrich run, HTTP retries inside a call
-- do not increment it); summary_last_error holds a sanitized,
-- length-capped failure message (never the API key or provider body);
-- summary_model / summary_prompt_version record what produced the
-- summary; prompt_tokens / completion_tokens record provider-reported
-- usage when available; summarized_at is when the summary was stored.
--
-- Backfill: articles that already have a summary are SUCCEEDED.
-- Their summarized_at / token usage are unknown (never recorded) and
-- stay NULL rather than being fabricated.

ALTER TABLE article ADD COLUMN summary_status VARCHAR(16) NOT NULL DEFAULT 'PENDING';
ALTER TABLE article ADD COLUMN summary_attempts INT NOT NULL DEFAULT 0;
ALTER TABLE article ADD COLUMN summary_last_error VARCHAR(512);
ALTER TABLE article ADD COLUMN summary_model VARCHAR(128);
ALTER TABLE article ADD COLUMN summary_prompt_version VARCHAR(32);
ALTER TABLE article ADD COLUMN prompt_tokens INT;
ALTER TABLE article ADD COLUMN completion_tokens INT;
ALTER TABLE article ADD COLUMN summarized_at TIMESTAMP(6) WITH TIME ZONE;

UPDATE article
SET summary_status = 'SUCCEEDED'
WHERE ai_summary IS NOT NULL AND TRIM(ai_summary) <> '';

CREATE INDEX idx_article_summary_status ON article (summary_status);
