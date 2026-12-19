import test from "node:test";
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { execFileSync } from "node:child_process";
import { readFileSync } from "node:fs";
import { Readable } from "node:stream";
import { plan } from "./plan.mjs";
import { approval, caller, handle, runtime } from "../local-friend-network/hosted.js";
import { currentTrust, readAndroidStatus } from "../local-friend-network/attestation-trust.js";
import { javaArgs } from "../local-friend-network/attestation-verifier.js";
import { registerHosted } from "../local-friend-network/index.js";

const sha = value => createHash("sha256").update(value).digest("hex");
const project = "fictional-stage";
const appId = "1:123456:android:abcdef";
const url = "https://pm-trust-refresh-123456.us-central1.run.app";
const images = Object.fromEntries(["pm-registration", "pm-trust-refresh"].map(name =>
  [name, "us-central1-docker.pkg.dev/fictional-stage/pm-authority/" + name + "@sha256:" + sha(name)]));
const input = { stage: "staging", staging: project, production: "fictional-production", number: "123456",
  appId, trustVersion: 1, approval: sha("test"), images, refreshUrl: url };
const { services, iam, scheduler, alert } = plan(input);
const service = services["pm-registration"];
const spec = service.spec.template.spec;
const env = { ...Object.fromEntries(spec.containers[0].env.map(e => [e.name, e.value])),
  K_SERVICE: "pm-registration", K_REVISION: "rev" };

test("only pinned private templates render, no implicit rollout", () => {
  for (const patch of [{ refreshUrl: url + "/other" }, { images: {} }, { approval: null },
    { trustVersion: "latest" }, { production: project }, { number: "999999" }])
    assert.throws(() => plan({ ...input, ...patch }));
  assert.equal(plan({ ...input, refreshUrl: null }).scheduler, null);
  assert.equal(scheduler.httpTarget.oidcToken.audience, url);
  assert.equal(scheduler.retryConfig.retryCount, 2);
  assert.equal(alert.enabled, false);
  for (const [name, svc] of Object.entries(services)) {
    assert.equal(svc.metadata.annotations["run.googleapis.com/invoker-iam-disabled"], "false");
    assert.equal(svc.spec.template.metadata.annotations["autoscaling.knative.dev/minScale"], "0");
    assert.equal(svc.spec.template.spec.containerConcurrency, 1);
    assert.deepEqual(iam.invokers[name].members, ["serviceAccount:" +
      (name === "pm-registration" ? "pm-friend-api" : "pm-refresh-trigger") + "@" + project + ".iam.gserviceaccount.com"]);
  }
  assert.deepEqual(iam.dbRoles["pm-refresh"].customRole.includedPermissions,
    ["datastore.databases.get", "datastore.entities.get", "datastore.entities.update"]);
  assert.deepEqual(iam.authLookup.customRole.includedPermissions, ["firebaseauth.users.get"]);
});

test("disabled, mixed identities, emulator or wrong service denied", () => {
  const id = spec.serviceAccountName;
  const enabled = { ...env, PM_PRIVATE_ENABLED: "true" };
  assert.equal(runtime(enabled, id).project, project);
  assert.throws(() => runtime(env, id));
  assert.throws(() => runtime(enabled, "other"));
  for (const patch of [{ FIRESTORE_EMULATOR_HOST: "localhost" }, { PM_LOCAL_ATTESTATION: "true" },
    { K_SERVICE: "pm-trust-refresh" }, { PM_ENVIRONMENT: "production" }, { GOOGLE_APPLICATION_CREDENTIALS: "file" }])
    assert.throws(() => runtime({ ...enabled, ...patch }, id));
});

const token = { uid: "fictional", aud: project, email_verified: true,
  auth_time: Math.floor(Date.now()/1000), firebase: { sign_in_provider: "password" } };
const headers = { authorization: "Bearer test", "x-firebase-appcheck": "test" };
const auth = { verifyIdToken: async (_, revoked) => { assert.equal(revoked, true); return token; } };
const check = { verifyToken: async () => ({ appId }) };

test("requires App Check, live email and registration-only operations", async () => {
  assert.equal(await caller({ project, appId }, headers, auth, check), token);
  for (const config of [{ project }, { appId }, { project, appId: "wrong" }])
    await assert.rejects(caller(config, headers, auth, check));
  await assert.rejects(caller({ project, appId }, headers, { verifyIdToken: async () => { throw Error(); } }, check));
  for (const op of ["prove", "challenge", "relayUpload", "deleteBegin"])
    await assert.rejects(registerHosted(null, token, { data: { op, body: {} }, rawRequest: {} }, {}), { code: "permission-denied" });
});

test("hosted refresh closes on bad status and control switch blocks reservations", async t => {
  const der = execFileSync("java", ["-cp", process.env.PM_ATTESTATION_FIXTURE_CP,
    "org.jeelunbound.photofriends.attestation.FictionalAttestationCertificatesKt"], { input: "", timeout: 5000 }).toString().trim().split(" ")[0];
  const policy = { reviewed: true, environment: "staging", project, appId,
    roots: [{ der, fingerprint: sha(Buffer.from(der, "base64")) }],
    policy: { packageName: "org.jeelunbound.photofriends.staging", signingDigests: [sha("fictional")],
      appVersion: 3, osVersion: 120000, osPatch: 202601, bootPatch: 20260101, vendorPatch: 20260101 } };
  const bytes = Buffer.from(JSON.stringify(policy));
  const config = { project, stage: "staging", appId, refresh: true, approval: sha(bytes) };
  const approved = approval(config, bytes);
  assert.throws(() => approval(config, Buffer.concat([bytes, Buffer.from(" ")])));
  assert.throws(() => approval({ ...config, stage: "production" }, bytes));
  const relabelled = Buffer.from(JSON.stringify({ ...policy, environment: "production",
    policy: { ...policy.policy, packageName: "org.jeelunbound.photofriends" } }));
  assert.throws(() => approval({ ...config, stage: "production", approval: sha(relabelled) }, relabelled));
  const key = "control/hostedAttestation";
  const rows = { [key]: { attemptedAt: 0, blocked: true }, "pilotMembers/fictional": { active: true },
    "accounts/fictional": { status: "active", deviceEpoch: 0 }, "control/connected": { registration: false, trustApproval: config.approval } };
  const db = { collection: name => ({ doc: id => name + "/" + id }), runTransaction: fn => fn({
    get: async k => ({ data: () => rows[k], exists: !!rows[k] }), update: (k,v) => Object.assign(rows[k],v),
    set: (k,v) => { rows[k] = v; }
  }) };
  const request = () => Object.assign(Readable.from([]), { method: "POST", url: "/", headers: {} });
  const deps = { db, readPolicy: () => bytes };
  let data = '{"entries":{"ab":{"status":"REVOKED"}}}';
  t.mock.method(globalThis, "fetch", async (url, opts) => {
    assert.equal(url, "https://android.googleapis.com/attestation/status");
    assert.equal(opts.redirect, "error");
    return new Response(data, { headers: { "cache-control": "max-age=86400", age: "2" } });
  });
  await assert.rejects(handle(config, Object.assign(request(), { method: "GET" }), deps));
  await handle(config, request(), deps);
  const snapshot = rows[key];
  assert.deepEqual(currentTrust(snapshot, Date.now(), approved).denied, ["ab"]);
  assert.equal(snapshot.freshUntil - snapshot.attemptedAt, 21600000);
  assert.equal(currentTrust(snapshot, Date.now()), null);
  assert.equal(currentTrust(snapshot, snapshot.freshUntil, approved), null);
  assert.equal(currentTrust(snapshot, Date.now(), { ...approved, approval: sha("rotated") }), null);
  const reserve = () => registerHosted(db, token, { rawRequest: {}, data: { op: "attestReserve", body: { replace: false } } },
    { approved, project, deadline: Date.now()+10000 });
  await assert.rejects(reserve(), { code: "permission-denied" });
  rows["control/connected"].registration = true;
  rows["accounts/fictional"].deviceEpoch = 1;
  await assert.rejects(registerHosted(db, token,
    { rawRequest: {}, data: { op: "attestReserve", body: { replace: true } } },
    { approved, project, deadline: Date.now()+10000 }), { code: "failed-precondition" });
  rows["accounts/fictional"].deviceEpoch = 0;
  assert.equal((await reserve()).epoch, 1);
  const last = snapshot.fetchedAt;
  data = "{}";
  await new Promise(resolve => setTimeout(resolve, 3));
  await assert.rejects(handle(config, request(), deps));
  assert.equal(rows[key].blocked, true);
  assert.equal(rows[key].fetchedAt, last);
  assert.equal(currentTrust(rows[key], Date.now(), approved), null);
});

test("revocation response freshness and transport limits", async t => {
  let cache = "max-age=10";
  t.mock.method(globalThis, "fetch", async () => new Response("{}", { headers: { "cache-control": cache, age: "3" } }));
  assert.equal((await readAndroidStatus()).maxAgeMs, 7000);
  for (cache of ["max-age=3", "no-store, max-age=10", "max-age=8, max-age=10", ""]) {
    await assert.rejects(readAndroidStatus());
  }
});

test("bounded Java launch from installDist and restricted Docker context", () => {
  const args = javaArgs.map(arg => arg === "/opt/verifier/lib/*" ? "tools/device-attestation/build/install/device-attestation/lib/*" : arg);
  assert.equal(execFileSync("java", args, { input: "", timeout: 5000, maxBuffer: 4096 }).toString().trim(), "DENIED");
  const allow = readFileSync("hosting/Dockerfile.dockerignore","utf8").trim().split("\n");
  assert.equal(allow[0], "**");
  assert(!allow.some(rule => rule.endsWith("/")));
  for (const name of allow.filter(line => line.startsWith("!local-friend-network/")))
    readFileSync(name.slice(1));
  assert(!allow.some(line => /test\.js|\.env|node_modules|\.apk/.test(line)));
});
