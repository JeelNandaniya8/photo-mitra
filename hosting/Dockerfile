# Supply reviewed immutable node:22-bookworm-slim and eclipse-temurin:17-jre-jammy references.
ARG NODE_IMAGE
ARG JAVA_IMAGE
FROM ${JAVA_IMAGE} AS java
FROM ${NODE_IMAGE} AS dependencies
WORKDIR /app
COPY local-friend-network/package*.json ./
RUN npm ci --engine-strict --omit=dev --ignore-scripts --no-audit --no-fund
FROM ${NODE_IMAGE} AS runtime
WORKDIR /app
COPY --from=dependencies /app/ ./
COPY local-friend-network/*.js ./
USER node
ENTRYPOINT ["node","--max-old-space-size=224","hosted.js"]
FROM runtime AS refresh
FROM runtime AS registration
COPY --from=java /opt/java/openjdk /opt/java/openjdk
COPY tools/device-attestation/build/install/device-attestation/lib/*.jar /opt/verifier/lib/
RUN /opt/java/openjdk/bin/java -version && \
    test "$( /opt/java/openjdk/bin/java -Xmx128m -cp '/opt/verifier/lib/*' org.jeelunbound.photofriends.attestation.VerifyDeviceMainKt </dev/null )" = DENIED
