#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
root=$(java -cp "${PM_ATTESTATION_FIXTURE_CP:?supply fictional fixture classpath}" org.jeelunbound.photofriends.attestation.FictionalAttestationCertificatesKt </dev/null)
test -n "$root"
cid=
trap 'if [ -n "$cid" ]; then docker rm -f "$cid" >/dev/null; fi' EXIT
if [ "${DRAIN_ONLY:-no}" = yes ]; then set -- registration; else set -- registration refresh; fi
drain=${DRAIN_ONLY:-no}
for target do
  service=pm-registration; limit=1g
  if [ "$target" = refresh ]; then service=pm-trust-refresh; limit=512m; fi
  cid=$(docker run -d --platform linux/amd64 --pull never --network none --read-only --cap-drop ALL \
    --security-opt no-new-privileges --pids-limit 96 --cpus 1 --memory "$limit" \
    --mount "type=bind,src=$PWD/hosting/container-probe.mjs,dst=/probe.mjs,readonly" \
    -e "K_SERVICE=$service" -e "FICTIONAL_ROOT=${root%% *}" --entrypoint node "pm-private-$target:review" \
    --max-old-space-size=224 --import /probe.mjs /app/hosted.js)
  if [ "$drain" = yes ]; then
    docker exec -i "$cid" node --input-type=module - <hosting/drain-probe.mjs | (
      read -r line && test "$line" = inflight || exit 1
      docker stop -t 10 "$cid" >/dev/null
    )
    docker logs "$cid" | grep '"status":403'
  else
    docker exec "$cid" node /probe.mjs || { docker logs "$cid"; exit 1; }
    docker stop -t 10 "$cid" >/dev/null
  fi
  test "$(docker wait "$cid")" = 0
  docker rm "$cid" >/dev/null
  cid=
  echo "$target SIGTERM exit 0"
done
