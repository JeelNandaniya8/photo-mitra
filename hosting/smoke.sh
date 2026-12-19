#!/bin/sh
set -eu
# No published ports, external network, privileged mounts or host credentials.
cid=
cleanup() { if [ -n "$cid" ]; then docker stop -t 10 "$cid" >/dev/null; fi; }
trap cleanup EXIT
for target in registration refresh; do
  image="pm-private-$target:review"
  test "$(docker image inspect --format '{{.Os}}/{{.Architecture}} {{.Config.User}}' "$image")" = "linux/amd64 node"
  run() {
    docker run --platform linux/amd64 --pull never --rm --network none --read-only \
      --cap-drop ALL --security-opt no-new-privileges --pids-limit 96 --cpus 1 --memory "$limit" "$@"
  }
  limit=512m
  if [ "$target" = registration ]; then limit=1g; fi
  run --entrypoint sh "$image" -ec '
    test "$(id -u)" != 0
    test "$(node -p "process.versions.node.split(String.fromCharCode(46))[0]")" = 22
    test ! -w /app
    test -z "$(find /app -path /app/node_modules -prune -o \( -name ".env*" -o -name "*.test.js" -o -name "*.pem" -o -name "*.apk" \) -print)"
  '
  if [ "$target" = registration ]; then
    test "$(run --entrypoint /opt/java/openjdk/bin/java "$image" -Xmx128m -cp '/opt/verifier/lib/*' org.jeelunbound.photofriends.attestation.VerifyDeviceMainKt)" = DENIED
  else
    run --entrypoint sh "$image" -ec 'test ! -e /opt/verifier && test ! -e /opt/java/openjdk'
  fi
  status=0
  run "$image" || status=$?
  test "$status" = 1
  cid=$(run -d -e PM_PRIVATE_ENABLED=false "$image")
  docker exec "$cid" node -e '
    (async () => {
      const url = "http://127.0.0.1:8080";
      for(let i=0;i<50;i++){
        if((await fetch(url+"/healthz").catch(()=>null))?.status===204) {
          if((await fetch(url,{method:"POST"})).status!==404) throw Error("unexpected admission");
          return;
        }
        await new Promise(r=>setTimeout(r,200));
      }
      throw Error("startup timeout");
    })()'
  cleanup
  cid=
  echo "$target disabled smoke OK"
done
