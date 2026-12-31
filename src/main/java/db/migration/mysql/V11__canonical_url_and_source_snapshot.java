package db.migration.mysql;

import com.yumu.insightfeed.model.ArticleIdentityMigration;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V11__canonical_url_and_source_snapshot extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 11012026; }
    @Override public boolean canExecuteInTransaction() { return false; }
    @Override public void migrate(Context context) throws Exception {
        ArticleIdentityMigration.migrate(context.getConnection(), true);
    }
}
