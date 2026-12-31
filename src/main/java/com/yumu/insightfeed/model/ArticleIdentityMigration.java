package com.yumu.insightfeed.model;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** V11 preflight completes before the first DDL, including on MySQL's implicit-commit DDL. */
public final class ArticleIdentityMigration {
    private ArticleIdentityMigration() {}
    private record Row(long id, byte[] digest, String sourceName) {}
    public static void migrate(Connection connection, boolean mysql) throws SQLException {
        Map<String, Long> seen = new HashMap<>();
        List<Row> rows = new ArrayList<>();
        try (var query = connection.prepareStatement("SELECT a.id,a.url,s.name FROM article a JOIN feed_source s ON s.id=a.source_id ORDER BY a.id");
             var result = query.executeQuery()) {
            while (result.next()) {
                long id = result.getLong(1);
                byte[] digest;
                try { digest = CanonicalArticleUrl.digest(result.getString(2)); }
                catch (RuntimeException invalid) {
                    throw new SQLException("V11 invalid historical article URL; reconcile article ID " + id + " on a restored copy");
                }
                Long existing = seen.putIfAbsent(HexFormat.of().formatHex(digest), id);
                if (existing != null) throw new SQLException("V11 canonical article identity conflict between IDs "
                        + existing + " and " + id + "; explicitly reconcile restored copy, no data removed");
                rows.add(new Row(id, digest, result.getString(3)));
            }
        }
        try (var statement = connection.createStatement()) {
            statement.execute("ALTER TABLE article ADD COLUMN canonical_url_sha256 BINARY(32)");
            statement.execute("ALTER TABLE article ADD COLUMN source_name_at_fetch VARCHAR(100)" + (mysql ? " CHARACTER SET utf8mb4" : ""));
        }
        try (var update = connection.prepareStatement("UPDATE article SET canonical_url_sha256=?,source_name_at_fetch=? WHERE id=?")) {
            int pending = 0;
            for (Row row : rows) {
                update.setBytes(1, row.digest()); update.setString(2, row.sourceName()); update.setLong(3, row.id()); update.addBatch();
                if (++pending == 500) { update.executeBatch(); pending = 0; }
            }
            if (pending != 0) update.executeBatch();
        }
        try (var statement = connection.createStatement()) {
            // Do not silently accept rows inserted by another application while migrating.
            if (mysql) {
                statement.execute("ALTER TABLE article MODIFY canonical_url_sha256 BINARY(32) NOT NULL, MODIFY source_name_at_fetch VARCHAR(100) CHARACTER SET utf8mb4 NOT NULL");
            } else {
                statement.execute("ALTER TABLE article ALTER COLUMN canonical_url_sha256 SET NOT NULL");
                statement.execute("ALTER TABLE article ALTER COLUMN source_name_at_fetch SET NOT NULL");
            }
            statement.execute("CREATE UNIQUE INDEX uk_article_canonical_url_sha256 ON article(canonical_url_sha256)");
        }
    }
}
