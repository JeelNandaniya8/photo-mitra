#!/bin/sh
# Manual, local image build only. Run in project root after installDist.
set -eu
printf '%s\n' "${NODE_IMAGE:?}" | grep -Exq 'node:22-bookworm-slim@sha256:[0-9a-f]{64}'
printf '%s\n' "${JAVA_IMAGE:?}" | grep -Exq 'eclipse-temurin:17-jre-jammy@sha256:[0-9a-f]{64}'
test -s tools/device-attestation/build/install/device-attestation/lib/device-attestation.jar
for target in registration refresh; do
  docker build --platform linux/amd64 --file hosting/Dockerfile --target "$target" \
    --build-arg NODE_IMAGE="$NODE_IMAGE" --build-arg JAVA_IMAGE="$JAVA_IMAGE" \
    --tag "pm-private-$target:review" .
done
