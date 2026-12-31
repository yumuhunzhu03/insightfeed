#!/usr/bin/env bash
# Run under the shared QA lock on a trusted, locally built application image.
# No host port, mounted files, external network, production secrets or database.
set -euo pipefail
image=${1:?Pass a local image ID}
[[ "$image" =~ ^sha256:[0-9a-f]{64}$ ]] || exit 2
[[ $(docker image inspect "$image" --format '{{json .Config.Entrypoint}}') == '["java","-jar","app.jar"]' ]]
cid=$(docker run --pull never -d --network none --read-only --cap-drop ALL \
    --security-opt no-new-privileges:true --tmpfs /tmp:rw,nosuid,nodev,mode=1777 \
    --memory 768m -e SPRING_PROFILES_ACTIVE=dev -e FETCH_SCHEDULING_ENABLED=false \
    -e INSIGHTFEED_ADMIN_TOKEN="synthetic-qa-$(openssl rand -hex 24)" \
    -e LLM_ENABLED=false -e LLM_AUTO_ENRICH=false -e LLM_QUEUE_ENABLED=false \
    -e LLM_DAILY_MAX_REQUESTS=0 -e LLM_DAILY_MAX_RESERVED_TOKENS=0 -e LLM_API_KEY= "$image")
trap 'docker rm -fv "$cid" >/dev/null' EXIT
docker exec "$cid" bash -ec '
  [[ $EUID != 0 && ! -e /usr/bin/pebble && -r "$JAVA_HOME/lib/security/cacerts" ]]
  java -version 2>&1 | grep -q "version \"21\."
'
for n in {1..90}; do
    [[ $(docker inspect "$cid" --format '{{.State.Running}}') == true ]] || exit 1
    if docker exec "$cid" bash -ec '
      exec 3<>/dev/tcp/127.0.0.1/8080
      printf "GET /actuator/health HTTP/1.0\r\nHost: localhost\r\n\r\n" >&3
      grep -q "\"status\":\"UP\"" <&3
    ' 2>/dev/null; then
        echo "Java 21, non-root, truststore, supervisor absence and H2 health passed"
        exit 0
    fi
    sleep 1
done
echo "Health timeout" >&2
exit 1
