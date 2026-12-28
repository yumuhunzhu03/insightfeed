-- V3 (H2): tags move from the comma-separated article.tags column to a
-- real article_tag table (JPA @ElementCollection), so tag filtering is
-- an exact, indexed equality instead of a LIKE '%tag%' substring match
-- (which matched e.g. tag "ai" inside "said"/"available").
--
-- Existing CSV values are split, trimmed, lowercased and deduplicated
-- into article_tag, then the old column is dropped. NULL/blank CSVs
-- contribute no rows. Tags are capped at 128 chars to fit the column
-- (the LLM client already caps new tags at 30).

CREATE TABLE article_tag (
    article_id BIGINT       NOT NULL,
    tag        VARCHAR(128) NOT NULL,
    PRIMARY KEY (article_id, tag),
    CONSTRAINT fk_article_tag_article
        FOREIGN KEY (article_id) REFERENCES article (id)
);

CREATE INDEX idx_article_tag_tag ON article_tag (tag);

INSERT INTO article_tag (article_id, tag)
SELECT DISTINCT article_id, LEFT(LOWER(TRIM(tag)), 128)
FROM (
    WITH RECURSIVE split(article_id, tag, rest) AS (
        SELECT id, NULL, tags || ','
        FROM article
        WHERE tags IS NOT NULL AND TRIM(tags) <> ''
        UNION ALL
        SELECT article_id,
               SUBSTRING(rest, 1, LOCATE(',', rest) - 1),
               SUBSTRING(rest, LOCATE(',', rest) + 1)
        FROM split
        WHERE rest <> ''
    )
    SELECT article_id, tag FROM split WHERE tag IS NOT NULL
)
WHERE TRIM(tag) <> '';

ALTER TABLE article DROP COLUMN tags;
