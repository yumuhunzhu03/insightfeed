#!/bin/sh
# Run during a maintenance window; do not transmit the backup or print credentials.
set -eu
cd "$(dirname "$0")/.."
umask 077
dir="backups/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$dir"
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE"' > "$dir/database.sql"
test -s "$dir/database.sql"
(cd "$dir" && sha256sum database.sql > SHA256SUMS)
echo "Backup complete: $dir"
