#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
out="${D:?Set D to the durable cache directory}/sbom"
mkdir -p "$out"
for target in registration refresh; do
  id=$(docker image inspect -f '{{.Id}}' "pm-private-${target}:review")
  docker run --rm --pull never --platform linux/amd64 --network none --read-only \
    --cap-drop ALL --security-opt no-new-privileges --memory 512m --pids-limit 96 \
    --entrypoint node -i "$id" <scripts/sbom/container.cjs >"$out/$target.json"
  echo "$id" >"$out/$target.id"
done
