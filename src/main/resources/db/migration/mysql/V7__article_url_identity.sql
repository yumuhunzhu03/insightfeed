-- MySQL maximum index key is 3072 bytes; a 1024-character utf8mb4 URL
-- cannot be indexed uniquely in full. A fixed-width SHA-256 identity
-- enforces exact URL uniqueness without truncating or conflating paths.
-- Existing duplicates fail migration; first reconcile them explicitly.
ALTER TABLE article ADD COLUMN url_sha256 BINARY(32)
    GENERATED ALWAYS AS (UNHEX(SHA2(url,256))) STORED;
CREATE UNIQUE INDEX uk_article_url_sha256 ON article (url_sha256);

-- Older databases may have a full/prefix URL index with a generated name.
-- Drop single-column unique URL indexes only, preserving all others.
SET @old_url_indexes = (
 SELECT GROUP_CONCAT(CONCAT('DROP INDEX `', REPLACE(index_name,'`','``'), '`') SEPARATOR ', ')
 FROM (
   SELECT index_name FROM information_schema.statistics
   WHERE table_schema=DATABASE() AND table_name='article' AND non_unique=0
   GROUP BY index_name HAVING COUNT(*)=1 AND MAX(column_name)='url'
 ) AS url_indexes
);
SET @ddl = IF(@old_url_indexes IS NULL, 'SELECT 1', CONCAT('ALTER TABLE article ', @old_url_indexes));
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
ALTER TABLE article MODIFY url VARCHAR(1024) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL;

-- Some Hibernate-created baseline databases had no time indexes.
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='article' AND column_name='published_at' AND seq_in_index=1),
 'SELECT 1','CREATE INDEX idx_article_published_at ON article(published_at)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
SET @ddl=IF(EXISTS(SELECT 1 FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='article' AND column_name='fetched_at' AND seq_in_index=1),
 'SELECT 1','CREATE INDEX idx_article_fetched_at ON article(fetched_at)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
