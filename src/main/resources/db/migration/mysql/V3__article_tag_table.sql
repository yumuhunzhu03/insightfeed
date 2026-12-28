-- V3 (MySQL): tags move from the comma-separated article.tags column to
-- a real article_tag table (JPA @ElementCollection), so tag filtering
-- is an exact, indexed equality instead of a LIKE '%tag%' substring
-- match (which matched e.g. tag "ai" inside "said"/"available").
--
-- Existing CSV values are split with a recursive CTE (MySQL 8),
-- trimmed, lowercased and deduplicated into article_tag, then the old
-- column is dropped. NULL/blank CSVs contribute no rows. Tags are
-- capped at 128 chars to fit the column (the LLM client already caps
-- new tags at 30). INSERT IGNORE plus the (article_id, tag) primary
-- key make duplicate CSV entries collapse to one row.
--
-- NOTE: this script is reviewed against MySQL 8 syntax but was not
-- executed against a live MySQL in development (no MySQL available);
-- the H2 twin is covered by tests. First Docker Compose startup is
-- the verification point — back up before upgrading, as always.

CREATE TABLE article_tag (
    article_id BIGINT       NOT NULL,
    tag        VARCHAR(128) NOT NULL,
    PRIMARY KEY (article_id, tag),
    KEY idx_article_tag_tag (tag),
    CONSTRAINT fk_article_tag_article
        FOREIGN KEY (article_id) REFERENCES article (id)
) ENGINE = InnoDB;

INSERT IGNORE INTO article_tag (article_id, tag)
WITH RECURSIVE split(article_id, tag, rest) AS (
    SELECT id,
           CAST(NULL AS CHAR(128)),
           CAST(CONCAT(tags, ',') AS CHAR(513))
    FROM article
    WHERE tags IS NOT NULL AND TRIM(tags) <> ''
    UNION ALL
    SELECT article_id,
           CAST(LEFT(LOWER(TRIM(SUBSTRING_INDEX(rest, ',', 1))), 128)
                AS CHAR(128)),
           CAST(SUBSTRING(rest, LOCATE(',', rest) + 1) AS CHAR(513))
    FROM split
    WHERE rest <> ''
)
SELECT article_id, tag
FROM split
WHERE tag IS NOT NULL AND tag <> '';

ALTER TABLE article DROP COLUMN tags;
