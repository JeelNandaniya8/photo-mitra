import assert from "node:assert/strict";
import test from "node:test";
import { DEMO, cloudAllows, cloudControlAllows, cloudRuntime, localRuntime, verifiedCloudCaller } from "./runtime-policy.js";

const approvedApp = "1:123456789:android:0123abcd";
const local = {
  FUNCTIONS_EMULATOR: "true",
  GCLOUD_PROJECT: DEMO,
  FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099",
  FIRESTORE_EMULATOR_HOST: "127.0.0.1:8080",
};

function cloud(environment = "staging", overrides = {}) {
  const staging = "pm-staging-test";
  const production = "pm-production-test";
  const project = environment === "production" ? production : staging;
  return {
    K_SERVICE: "friendnetworkhttps",
    PM_ENVIRONMENT: environment,
    PM_STAGING_PROJECT: staging,
    PM_PRODUCTION_PROJECT: production,
    PM_ANDROID_APP_ID: approvedApp,
    FIREBASE_CONFIG: JSON.stringify({ projectId: project }),
    GCLOUD_PROJECT: project,
    GOOGLE_CLOUD_PROJECT: project,
    PM_CALLER_SERVICE_ACCOUNT: `pm-friend-api@${project}.iam.gserviceaccount.com`,
    PM_MAINTENANCE_SERVICE_ACCOUNT: `pm-friend-maintenance@${project}.iam.gserviceaccount.com`,
    ...overrides,
  };
}

test("local runtime accepts the configured loopback emulators only", () => {
  assert.equal(localRuntime(local), true);
  const v2Emulator = { ...local, K_SERVICE: "friendNetwork", K_REVISION: "1",
    FUNCTION_TARGET: "friendNetwork", FIREBASE_DEBUG_MODE: "true" };
  assert.equal(localRuntime(v2Emulator), true);
  assert.equal(localRuntime({ ...v2Emulator, K_CONFIGURATION: "friendnetwork" }), false);
  assert.equal(localRuntime({ ...v2Emulator, K_REVISION: "friendnetwork-00001-a" }), false);
  for (const patch of [
    { FUNCTIONS_EMULATOR: "false" },
    { GCLOUD_PROJECT: "pm-production-test" },
    { PM_ENVIRONMENT: "production" },
    { K_SERVICE: "friendnetworkhttps" },
    { FIREBASE_AUTH_EMULATOR_HOST: "localhost:9099" },
    { FIRESTORE_EMULATOR_HOST: "127.0.0.1:0" },
    { FIRESTORE_EMULATOR_HOST: "127.0.0.1:65536" },
  ]) assert.equal(localRuntime({ ...local, ...patch }), false);
});

test("cloud runtime separates approved staging and production projects", () => {
  assert.equal(cloudRuntime(cloud("staging")).project, "pm-staging-test");
  assert.equal(cloudRuntime(cloud("production")).project, "pm-production-test");
  assert.equal(cloudRuntime(cloud("development")), null);
  assert.equal(cloudRuntime(local), null);
});

test("cloud runtime denies incomplete, mixed, and inconsistent settings", () => {
  for (const patch of [
    { K_SERVICE: "" },
    { FIREBASE_CONFIG: "not-json" },
    { FIREBASE_CONFIG: JSON.stringify({ projectId: "pm-production-test" }) },
    { GOOGLE_CLOUD_PROJECT: "pm-production-test" },
    { PM_STAGING_PROJECT: "pm-production-test" },
    { FUNCTIONS_EMULATOR: "true" },
    { FIREBASE_AUTH_EMULATOR_HOST: local.FIREBASE_AUTH_EMULATOR_HOST },
    { FIRESTORE_EMULATOR_HOST: local.FIRESTORE_EMULATOR_HOST },
    { FIREBASE_EMULATOR_HUB: "127.0.0.1:4400" },
    { GOOGLE_APPLICATION_CREDENTIALS: "/example/local-credentials.json" },
    { PM_CALLER_SERVICE_ACCOUNT: "" },
    { PM_MAINTENANCE_SERVICE_ACCOUNT: "" },
  ]) assert.equal(cloudRuntime(cloud("staging", patch)), null);
});

test("cloud operations default off and require the configured Android app", () => {
  assert.equal(cloudAllows(cloudRuntime(cloud()), "list", approvedApp), false);
  const enabled = { PM_METADATA_ENABLED: "true" };
  const runtime = cloudRuntime(cloud("staging", enabled));
  assert.equal(cloudAllows(runtime, "list", approvedApp), true);
  assert.equal(cloudAllows(runtime, "list", "1:999:android:deadbeef"), false);
  assert.equal(cloudAllows(runtime, "list", undefined), false);
  const invalidApp = cloudRuntime(cloud("staging", { ...enabled, PM_ANDROID_APP_ID: "invalid" }));
  assert.equal(cloudAllows(invalidApp, "list", approvedApp), false);
});

test("only declared metadata operations are admitted; reference exchange stays disabled", () => {
  const runtime = cloudRuntime(cloud("production", {
    PM_METADATA_ENABLED: "true", PM_DELETION_ENABLED: "true", PM_MAINTENANCE_ENABLED: "true",
  }));
  for (const op of ["profileSave", "find", "list", "change"]) assert.equal(cloudAllows(runtime, op, approvedApp), true);
  for (const op of ["trust", "challenge", "prove", "deviceRevoke", "deleteStep", "relayStatus", "unknown"]) {
    assert.equal(cloudAllows(runtime, op, approvedApp), false);
  }
});

test("deletion needs maintenance and is independent of the metadata switch", () => {
  const deletion = { PM_DELETION_ENABLED: "true" };
  const maintenance = { PM_MAINTENANCE_ENABLED: "true" };
  for (const flags of [{}, deletion, maintenance]) {
    assert.equal(cloudAllows(cloudRuntime(cloud("staging", flags)), "deleteBegin", approvedApp), false);
  }
  const runtime = cloudRuntime(cloud("staging", { ...deletion, ...maintenance }));
  assert.equal(cloudAllows(runtime, "deleteBegin", approvedApp), true);
  assert.equal(cloudAllows(runtime, "list", approvedApp), false);
});

test("cloud admission switches are independent and deny missing control records", () => {
  const member = { active: true };
  assert.equal(cloudControlAllows("list", undefined, member), false);
  assert.equal(cloudControlAllows("deleteBegin", undefined, member), false);
  assert.equal(cloudControlAllows("list", { metadata: true }, member), true);
  assert.equal(cloudControlAllows("list", { metadata: true }, { active: "true" }), false);
  assert.equal(cloudControlAllows("deleteBegin", { metadata: true }, member), false);
  assert.equal(cloudControlAllows("deleteBegin", { metadata: false, deletion: true }, undefined), true);
  assert.equal(cloudControlAllows("list", { deletion: true }, member), false);
  assert.equal(cloudControlAllows("deleteBegin", { deletion: "true" }, member), false);
  assert.equal(cloudControlAllows("relayStatus", { deletion: true, metadata: true }, member), false);
});

test("live hosted identity requires a non-revoked same-project verified email account", async () => {
  const project = "pm-staging-test";
  const live = { uid: "fictional-uid", aud: project, email_verified: true, firebase: { sign_in_provider: "password" } };
  const claim = { uid: live.uid, token: live };
  const verify = async (token, checkRevoked) => {
    assert.equal(token, "fixture.token.value");
    assert.equal(checkRevoked, true);
    return live;
  };
  const credentials = "Bearer fixture.token.value";
  assert.equal(await verifiedCloudCaller(project, claim, credentials, verify), live);
  assert.equal(await verifiedCloudCaller(project, claim, undefined, assert.fail), null);
  assert.equal(await verifiedCloudCaller(project, { ...claim, token: { ...live, aud: DEMO } }, credentials, assert.fail), null);
  assert.equal(await verifiedCloudCaller(project, claim, credentials, async () => { throw new Error("revoked"); }), null);
  for (const patch of [{ uid: "other" }, { aud: DEMO }, { email_verified: false }, { firebase: { sign_in_provider: "phone" } }]) {
    assert.equal(await verifiedCloudCaller(project, claim, credentials, async () => ({ ...live, ...patch })), null);
  }
});

import { registrationTarget, registrationRequest, forwardRegistration } from "./registration.js";

test("registration requires reviewed stage, project, exact app and separate switches", () => {
  const env = cloud("staging",{PM_METADATA_ENABLED:"true",PM_REGISTRATION_ENABLED:"true"});
  const runtime = cloudRuntime(env);
  const binding = {stage:"staging",project:runtime.project,appId:approvedApp};
  assert.equal(registrationTarget(runtime,env,approvedApp),null);
  assert.equal(registrationTarget(runtime,env,approvedApp,[binding]),"https://pm-registration-123456789.us-central1.run.app");
  for (const patch of [{stage:"production"},{project:"different"},{appId:"wrong"}])
    assert.equal(registrationTarget(runtime,env,approvedApp,[{...binding,...patch}]),null);
  for (const key of ["PM_METADATA_ENABLED","PM_REGISTRATION_ENABLED"]) {
    const off = {...env,[key]:"false"};
    assert.equal(registrationTarget(cloudRuntime(off),off,approvedApp,[binding]),null);
  }
  for (const key of ["PM_LOCAL_ATTESTATION","FIREBASE_DEBUG_MODE","FIRESTORE_HOST","FIREBASE_AUTH_HOST"])
    assert.equal(cloudRuntime({...env,[key]:"true"}),null);
  assert.equal(registrationTarget(runtime,env,"other",[binding]),null);
  for (const op of ["relayUpload","relayStatus","relayLease","prove","deleteStep","challenge"])
    assert.equal(registrationRequest(op,{operation:"register"}),false);
  assert.equal(registrationRequest("challenge",{operation:"register",reservationId:"fixture"}),true);
});

test("private registration uses separate audience credential, rejects redirects and unsafe responses", async () => {
  const url = "https://pm-registration-123456789.us-central1.run.app";
  const data = {op:"attestProve",body:{}};
  const run = response => forwardRegistration(url,data,"Bearer fictional","fixture",async (to,options) => {
    assert.equal(options.redirect,"error");
    assert.ok(options.signal);
    if (to instanceof URL) {
      assert.equal(to.hostname,"metadata.google.internal");
      assert.equal(to.searchParams.get("audience"),url);
      assert.deepEqual(options.headers,{"Metadata-Flavor":"Google"});
      return new Response("a.b.c",{headers:{"Metadata-Flavor":"Google"}});
    }
    assert.equal(to,url);
    assert.equal(options.headers.authorization,"Bearer fictional");
    assert.equal(options.headers["x-serverless-authorization"],"Bearer a.b.c");
    assert.equal(options.headers["x-firebase-appcheck"],"fixture");
    assert.deepEqual(JSON.parse(options.body),data);
    return response;
  });
  assert.deepEqual(await run(Response.json({applied:true})),{value:{applied:true}});
  for (const [status,error] of [[403,"permission-denied"],[429,"resource-exhausted"],[503,"unavailable"],[302,"unavailable"]])
    assert.deepEqual(await run(new Response("internal",{status})),{error});
  for (const invalid of [{applied:false},{applied:true,extra:"unexpected"},{applied:"x".repeat(8193)}])
    await assert.rejects(run(Response.json(invalid)));
  await assert.rejects(forwardRegistration(url+"/other",data,"Bearer fictional","fixture",async () => {
    assert.fail("Invalid audience reached transport");
  }), /Registration unavailable/);
  await assert.rejects(forwardRegistration(url,data,"Bearer fictional","fixture",async () => new Response("a.b.c")));
});

test("friend consent status agrees with relay admission after a notice or owner change", async t => {
  const { createHash } = await import("node:crypto");
  const { Firestore } = await import("firebase-admin/firestore");
  const { bundleId } = await import("./device-possession.js");
  const { friendNetwork } = await import("./index.js");
  const previous = { ...process.env };
  t.after(() => {
    for (const key of Object.keys(local)) {
      if (previous[key] === undefined) delete process.env[key];
      else process.env[key] = previous[key];
    }
  });
  Object.assign(process.env, local);
  const id = (...parts) => createHash("sha256").update(JSON.stringify(parts)).digest("hex");
  const rows = new Map();
  for (const uid of ["alice", "bob"]) {
    const key = Buffer.from(uid).toString("base64"), enc = Buffer.from("enc-"+uid).toString("base64");
    rows.set("accounts/"+uid, { status:"active", deviceEpoch:1, reference:"current" });
    rows.set("devices/"+id(uid,1), { uid, key, enc, epoch:1, active:true, fingerprint:bundleId(key,enc) });
  }
  const scope = { pair:"friendship", revision:2, sender:1, recipient:1 };
  rows.set("relationships/"+id("alice","bob"), { state:"friend", incarnation:scope.pair, revision:2 });
  for (const [a,b] of [["alice","bob"],["bob","alice"]])
    rows.set("pins/"+id(a,b), { ...scope, fingerprint:rows.get("devices/"+id(b,1)).fingerprint });
  const grant = { ...scope, active:true, owner:"alice", notice:"directional-reference-v1",
    reference:"current", id:"grant", generation:1 };
  t.mock.method(Firestore.prototype, "runTransaction", async fn => fn({
    get: async ref => ({ data:() => rows.get(ref.path), exists:rows.has(ref.path) }),
    set: (ref,value) => rows.set(ref.path,value),
  }));
  const invoke = (op,body) => friendNetwork.run({
    auth:{uid:"alice",token:{aud:DEMO,email_verified:true}}, data:{op,body}, rawRequest:{},
  });
  for (const patch of [{}, {notice:"retired"}, {owner:"bob"}, {reference:"old"}, {active:false}]) {
    rows.set("grants/"+id("alice","bob"), {...grant,...patch});
    const allowed = !Object.keys(patch).length;
    assert.equal((await invoke("trust",{peer:"bob"})).consent, allowed);
    const relay = invoke("relayStatus",{peer:"bob",inbound:false});
    if (allowed) assert.equal((await relay).stage,"new");
    else await assert.rejects(relay,{code:"permission-denied"});
  }
});
