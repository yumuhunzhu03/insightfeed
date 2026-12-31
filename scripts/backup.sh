#!/bin/sh
# Run during a maintenance window; do not transmit the backup or print credentials.
set -eu
cd "$(dirname "$0")/.."
umask 077
dir="backups/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$dir"
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump --default-character-set=utf8mb4 -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE"' > "$dir/database.sql"
test -s "$dir/database.sql"
(cd "$dir"; if command -v sha256sum >/dev/null; then sha256sum database.sql > SHA256SUMS; else shasum -a 256 database.sql > SHA256SUMS; fi)
echo "Backup complete: $dir"
