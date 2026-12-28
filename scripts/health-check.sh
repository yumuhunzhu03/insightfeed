#!/bin/sh
set -eu
base="${INSIGHTFEED_BASE_URL:-http://127.0.0.1:8080}"
curl -fsS --max-time 5 "$base/actuator/health" | grep -q '"status":"UP"'
curl -fsS --max-time 5 "$base/api/digest/daily" >/dev/null
echo "InsightFeed healthy"
