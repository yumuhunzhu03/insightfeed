#!/usr/bin/env bash
# Verification against a schema-only copy of a V4 database with synthetic rows.
# Usage: SOURCE_SCHEMA_CONTAINER=... CANDIDATE_IMAGE=... ./scripts/verify-mysql-upgrade.sh
set -euo pipefail
d="${DOCKER:-docker}"
source="${SOURCE_SCHEMA_CONTAINER:?Set the source container for read-only schema/history export}"
image="${CANDIDATE_IMAGE:?Set the built candidate image}"
suffix="$$"
net="insightfeed-qa-net-$suffix"; db="insightfeed-qa-mysql-$suffix"; app="insightfeed-qa-app-$suffix"; fresh="insightfeed-qa-fresh-$suffix"
port="${QA_PORT:-18081}"; freshport="$((port+1))"
rootpw=$(openssl rand -hex 20); apppw=$(openssl rand -hex 20); token=$(openssl rand -hex 24)
umask 077
scratch=$(mktemp -d)
cleanup(){ "$d" rm -fv "$fresh" "$app" "$db" >/dev/null 2>&1 || true; "$d" network rm "$net" >/dev/null 2>&1 || true; rm -f "$scratch/backup.sql" "$scratch/backup.sha256"; rmdir "$scratch" 2>/dev/null || true; }
trap cleanup EXIT
"$d" network create "$net" >/dev/null
"$d" run -d --name "$db" --network "$net" --memory 700m -e MYSQL_ROOT_PASSWORD="$rootpw" -e MYSQL_DATABASE=insightfeed_qa -e MYSQL_USER=qa -e MYSQL_PASSWORD="$apppw" mysql:8.4@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea --innodb-buffer-pool-size=96M >/dev/null
mysqlqa(){ "$d" exec -i -e MYSQL_PWD="$rootpw" "$db" mysql --default-character-set=utf8mb4 -uroot -N "$@"; }
n=0; until mysqlqa -e 'SELECT 1' >/dev/null 2>&1; do n=$((n+1)); [ "$n" -le 45 ] || { echo 'Scratch DB did not start'; exit 1; }; sleep 2; done
echo 'QA MySQL started'
"$d" exec "$source" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump --default-character-set=utf8mb4 -uroot --no-data --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE"' | mysqlqa insightfeed_qa
"$d" exec "$source" sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump --default-character-set=utf8mb4 -uroot --no-create-info --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE" flyway_schema_history' | mysqlqa insightfeed_qa
mysqlqa insightfeed_qa <<'SQL'
INSERT INTO feed_source(id,name,url,category,enabled,created_at,updated_at) VALUES (1,'Synthetic QA source','https://example.com/test.xml','qa',TRUE,UTC_TIMESTAMP(),UTC_TIMESTAMP());
INSERT INTO article(id,source_id,title,url,ai_summary,content_hash,fetched_at,published_at,summary_status,summary_attempts) VALUES(1,1,'Synthetic QA article','https://example.com/test-article','Synthetic existing summary','qa-hash',UTC_TIMESTAMP(),UTC_TIMESTAMP(),'SUCCEEDED',1);
INSERT INTO article_tag(article_id,tag) VALUES (1,'qa'),(1,'test'),(1,'example');
SQL
printf 'Baseline migrations: '; mysqlqa insightfeed_qa -e 'SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1'
start(){ local name="$1" database="$2" p="$3" n=0 statex
"$d" run -d --name "$name" --network "$net" --memory 650m -p "127.0.0.1:$p:8080" -e DB_HOST="$db" -e DB_NAME="$database" -e DB_USERNAME=qa -e DB_PASSWORD="$apppw" -e INSIGHTFEED_ADMIN_TOKEN="$token" -e LLM_ENABLED=false -e LLM_AUTO_ENRICH=false -e FETCH_SCHEDULING_ENABLED=false -e JAVA_TOOL_OPTIONS=-Xmx256m "$image" >/dev/null
until curl -fsS --max-time 2 "http://127.0.0.1:$p/actuator/health" 2>/dev/null | grep -q '"status":"UP"'; do n=$((n+1)); statex=$("$d" inspect --format '{{.State.Status}}' "$name"); if [ "$statex" = exited ] || [ "$n" -ge 45 ]; then echo "$name health failure"; "$d" logs --tail 65 "$name" 2>&1 | grep -E 'ERROR|Exception|Caused by|Migration|Message' | tail -22; exit 1; fi; sleep 2; done
echo "$name health UP"
}
start "$app" insightfeed_qa "$port"
printf 'Upgraded migrations: '; mysqlqa insightfeed_qa -e 'SELECT GROUP_CONCAT(version ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1'
printf 'Preserved article/summary/tag counts: '; mysqlqa insightfeed_qa -e 'SELECT COUNT(*),SUM(ai_summary IS NOT NULL) FROM article; SELECT COUNT(*) FROM article_tag'
check(){ local wanted="$1" actual; shift; actual=$(curl --max-time 8 -sS -o /dev/null -w '%{http_code}' "$@"); [ "$actual" = "$wanted" ] || { echo "Expected $wanted, got $actual"; exit 1; }; }
base="http://127.0.0.1:$port"
check 200 "$base/api/articles"
check 200 "$base/api/digest/daily"
check 401 "$base/api/sources"
check 401 -X POST "$base/api/articles/enrich"
check 200 -H "Authorization: Bearer $token" "$base/api/sources"
check 200 -H "Authorization: Bearer $token" "$base/api/articles/request-usage"
check 204 -X DELETE -H "Authorization: Bearer $token" "$base/api/sources/1"
[ "$(mysqlqa insightfeed_qa -e 'SELECT enabled+0 FROM feed_source WHERE id=1')" = 0 ]
[ "$(mysqlqa insightfeed_qa -e 'SELECT COUNT(*) FROM article')" = 1 ]
if mysqlqa insightfeed_qa -e "INSERT INTO article(source_id,title,url,content_hash,fetched_at,summary_status,summary_attempts,row_version) VALUES(1,'Duplicate','https://example.com/test-article','other-hash',UTC_TIMESTAMP(),'PENDING',0,0)" 2>/dev/null; then echo 'URL uniqueness failed'; exit 1; fi
echo 'Admin/public permissions, archive preservation, URL uniqueness PASS'
"$d" exec -e MYSQL_PWD="$rootpw" "$db" mysqldump --default-character-set=utf8mb4 -uroot --single-transaction --no-tablespaces --set-gtid-purged=OFF insightfeed_qa > "$scratch/backup.sql"
test -s "$scratch/backup.sql"
shasum -a 256 "$scratch/backup.sql" > "$scratch/backup.sha256"
shasum -c "$scratch/backup.sha256" >/dev/null
mysqlqa -e "CREATE DATABASE insightfeed_qa_restore; CREATE DATABASE insightfeed_qa_fresh; GRANT ALL ON insightfeed_qa_fresh.* TO 'qa'@'%';"
mysqlqa insightfeed_qa_restore < "$scratch/backup.sql"
[ "$(mysqlqa insightfeed_qa_restore -e 'SELECT COUNT(*) FROM article')" = 1 ]
echo 'Backup checksum + isolated restore PASS'
"$d" rm -f "$app" >/dev/null
start "$fresh" insightfeed_qa_fresh "$freshport"
printf 'Fresh migrations: '; mysqlqa insightfeed_qa_fresh -e 'SELECT GROUP_CONCAT(CONCAT(type,":",version) ORDER BY installed_rank) FROM flyway_schema_history WHERE success=1'
[ "$(mysqlqa insightfeed_qa_fresh -e 'SELECT COUNT(*) FROM article')" = 0 ]
check 200 "http://127.0.0.1:$freshport/api/digest/daily"
echo 'Fresh empty utf8mb4 schema PASS'
