SET NAMES utf8mb4;
INSERT INTO feed_source(id,name,url,category,enabled,created_at,updated_at)
VALUES (1,'历史来源','https://example.com/test.xml','qa',TRUE,UTC_TIMESTAMP(),UTC_TIMESTAMP());
INSERT INTO article(id,source_id,title,url,ai_summary,content_hash,fetched_at,published_at,summary_status,summary_attempts)
VALUES(1,1,'中文新闻','https://example.com/test-article','历史摘要','qa-hash',UTC_TIMESTAMP(),UTC_TIMESTAMP(),'SUCCEEDED',1);
INSERT INTO article_tag(article_id,tag) VALUES (1,'中文'),(1,'科技'),(1,'经济');
INSERT INTO llm_daily_budget VALUES(CURRENT_DATE,1,100);
INSERT INTO llm_request_usage(request_id,budget_date,started_at,reserved_tokens,outcome)
VALUES('qa',CURRENT_DATE,UTC_TIMESTAMP(),100,'RESERVED');
