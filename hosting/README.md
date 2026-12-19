# Private image validation

Candidate references in candidates.env.example are Linux amd64 manifests from [Node](https://hub.docker.com/_/node) and [Temurin](https://hub.docker.com/_/eclipse-temurin). Require explicit approval for downloads. The reviewed compressed layer sums were 79,967,892 and 93,829,031 bytes. Budget extra space for npm, platform emulation and layers. Recheck source, signature/provenance, digests and security support before approval. Pins ensure content identity, not absence of vulnerabilities.

After approval, from the project root in a clean checkout run the following locally. Never mount Docker sockets, a project directory or credentials inside these services.

```sh
./gradlew :device-attestation:installDist
set -a
. ./hosting/candidates.env.example
set +a
sh hosting/build.sh
sh hosting/smoke.sh
```

The smoke uses disabled services and a separate missing-configuration process. Health means a listening process, not authorization or current trust. Enabled startup needs managed identity metadata and reviewed policy. Run `node --test hosting/runtime.test.mjs` for local process checks. For fixture-backed checks supply PM_ATTESTATION_FIXTURE_CP from the Gradle attestationFixtureClasspath task to hosting/plan.test.mjs. No local mock establishes the managed IAM boundary. See [runbook](../docs/PRODUCTION_PILOT.md).

For the enabled local probe set PM_ATTESTATION_FIXTURE_CP as above and run `sh hosting/container-probe.sh` from the project root. Only the test module is mounted read-only. It substitutes metadata and the policy read in the isolated test process. The probe also exercises expiry against an in-memory transaction and replaces the child workload for the timeout check. No published ports or external network. Never use the preload in a deployment.

For the separate in-flight shutdown check use `DRAIN_ONLY=yes sh hosting/container-probe.sh` with the same fixture. It sends SIGTERM to the disposable container after HTTP 100 Continue and checks the service logged denial before exit. No database commit is involved.
