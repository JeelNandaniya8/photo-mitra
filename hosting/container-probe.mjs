// Read-only test mount only. No credentials or network. Never included in either image.
import assert from "node:assert/strict";
import fs from "node:fs";
import { createHash } from "node:crypto";
import cp from "node:child_process";
import { syncBuiltinESMExports } from "node:module";

const sha = value => createHash("sha256").update(value).digest("hex");
const project = "fictional-stage", appId = "1:123456:android:abcdef";
const der = process.env.FICTIONAL_ROOT;
const refresh = process.env.K_SERVICE === "pm-trust-refresh";
const account = role => role + "@" + project + ".iam.gserviceaccount.com";
const policy = Buffer.from(JSON.stringify({ reviewed: true, environment: "staging", project, appId,
  roots: [{ der, fingerprint: sha(Buffer.from(der, "base64")) }],
  policy: { packageName: "org.jeelunbound.photofriends.staging", signingDigests: [sha("fictional")],
    appVersion: 3, osVersion: 120000, osPatch: 202601, bootPatch: 20260101, vendorPatch: 20260101 } }));
const identity = account(refresh ? "pm-refresh" : "pm-register");
Object.assign(process.env, { PM_PRIVATE_ENABLED: "true", FIREBASE_CONFIG: JSON.stringify({ projectId: project }),
  K_REVISION: "test", PM_ENVIRONMENT: "staging", PM_STAGING_PROJECT: project, PM_PRODUCTION_PROJECT: "fictional-production",
  PM_ANDROID_APP_ID: appId, PM_CALLER_SERVICE_ACCOUNT: account("pm-friend-api"),
  PM_MAINTENANCE_SERVICE_ACCOUNT: account("pm-friend-maintenance"), PM_TRUST_SHA256: sha(policy) });

if (process.argv[1] === "/app/hosted.js") {
  const read = fs.readFileSync;
  fs.readFileSync = (path, ...args) => path === "/etc/pm/policy.json" ? policy : read(path, ...args);
  syncBuiltinESMExports();
  globalThis.fetch = async url => {
    assert.equal(url, "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/email");
    return new Response(identity, { headers: { "Metadata-Flavor": "Google" } });
  };
} else {
  const read = name => fs.readFileSync("/sys/fs/cgroup/" + name, "utf8").trim();
  assert.equal(read("memory.max"), String((refresh ? 512 : 1024) * 1024 ** 2));
  assert.equal(read("pids.max"), "96");
  const [quota, period] = read("cpu.max").split(" ");
  assert.equal(quota, period);
  assert.notEqual(process.getuid(), 0);
  const base = "http://127.0.0.1:8080";
  for (let n = 0; n < 50; n++) {
    if ((await fetch(base + "/healthz").catch(() => null))?.status === 204) break;
    await new Promise(resolve => setTimeout(resolve, 200));
  }
  assert.equal((await fetch(base + "/healthz")).status, 204);
  const response = await fetch(base, { method: "POST", headers: { "content-type": "application/json" }, body: "{}" });
  assert.equal(response.status, refresh ? 503 : 403);
  assert.equal(await response.text(), "");
  const { approval, runtime } = await import("/app/hosted.js");
  const { publishTrust, currentTrust } = await import("/app/attestation-trust.js");
  const config = runtime(process.env, identity);
  const approved = approval(config, policy);
  assert.throws(() => approval(config, Buffer.concat([policy, Buffer.from(" ")])));
  const row = { attemptedAt: 0 };
  const db = { runTransaction: f => f({ get: async () => ({ data: () => row }), update: (_, v) => Object.assign(row, v) }) };
  await publishTrust(db, "test", () => approved, async () => ({
    json: JSON.stringify({ entries: { ab: { status: "REVOKED" } } }), maxAgeMs: 3600000 }), true);
  const trust = currentTrust(row, Date.now(), approved);
  assert.deepEqual(trust.denied, ["ab"]);
  assert.equal(currentTrust(row, row.freshUntil, approved), null);
  console.log(process.env.K_SERVICE, process.version, "limits, health, malformed/unauthenticated denial, stale trust OK");
  if (!refresh) {
    const { verifyHosted } = await import("/app/attestation-verifier.js");
    const verify = () => verifyHosted({ uid: "owner", epoch: 1, signingId: sha("s"), encryptionId: sha("e") },
      { expiresAt: { toMillis: () => Date.now() + 60000 }, signingNonce: sha("a"), agreementNonce: sha("b") },
      trust, [2, der, der], [2, der, der]);
    await assert.rejects(verify(), { code: "permission-denied" });
    // Substitute only the child workload to exercise the packaged timeout and single-flight guard.
    const exec = cp.execFile;
    cp.execFile = (_, args, options, cb) => exec("/bin/sleep", ["30"], options, cb);
    syncBuiltinESMExports();
    const start = Date.now();
    const timeout = assert.rejects(verify(), { code: "unavailable" });
    await assert.rejects(verify(), { code: "unavailable" });
    await timeout;
    const elapsed = Date.now() - start;
    assert.ok(elapsed >= 4900 && elapsed < 8500);
    cp.execFile = exec;
    syncBuiltinESMExports();
    await assert.rejects(verify(), { code: "permission-denied" });
    console.log("JVM denial, concurrency guard, timeout ms", elapsed, "and recovery OK");
  }
}
