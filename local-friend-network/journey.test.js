import { Aes128Gcm, CipherSuite, DhkemP256HkdfSha256, HkdfSha256 } from "@hpke/core";
import { bundleId, possessionInfo } from "./device-possession.js";
import { after, test } from "node:test";
import assert from "node:assert/strict";
import { createHash, generateKeyPairSync, randomUUID, sign, X509Certificate } from "node:crypto";
import { spawn } from "node:child_process";
import { createInterface } from "node:readline";
import { deleteApp, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { refreshLocalTrust, trustRef } from "./attestation-trust.js";
import { cloudAllows } from "./runtime-policy.js";

const project = "demo-photo-mitra-auth";
const authUrl = "http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1";
const serviceUrl = `http://127.0.0.1:5001/${project}/us-central1/friendNetwork`;
const firestoreUrl = `http://127.0.0.1:8080/v1/projects/${project}/databases/(default)/documents`;
const local = process.env.FIREBASE_AUTH_EMULATOR_HOST === "127.0.0.1:9099";
assert.ok(local, "Set the exact local Auth emulator address.");
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, "127.0.0.1:8080",
  "Require the local Firestore emulator before initializing Admin SDK.");
const app = initializeApp({ projectId: project });
after(() => deleteApp(app));

const password = "synthetic-fixture-password";
function device() {
  const pair = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const der = pair.publicKey.export({ type: "spki", format: "der" });
  const encryption = generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const jwk = encryption.publicKey.export({ format: "jwk" });
  const enc = Buffer.concat([Buffer.from([4]), Buffer.from(jwk.x, "base64url"), Buffer.from(jwk.y, "base64url")]).toString("base64");
  const key = der.toString("base64");
  return { pair, key, enc, encryption, fingerprint: bundleId(key, enc) };
}
async function authRequest(action, input) {
  const response = await fetch(`${authUrl}/accounts:${action}?key=synthetic-local-api-key`, {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(input), signal: AbortSignal.timeout(20000),
  });
  assert.ok(response.ok, "Synthetic Auth request failed.");
  return response.json();
}
async function makeUser(label, run) {
  const email = `${label}-${run}@example.invalid`;
  const account = await getAuth(app).createUser({ email, password, emailVerified: true, displayName: `Fixture ${label}` });
  return { uid: account.uid, email, label, username: `${label}_${run}`, ...(await authRequest("signInWithPassword",
    { email, password, returnSecureToken: true })) };
}
async function call(user, op, body, expected = null) {
  const headers = { "Content-Type": "application/json" };
  if (user) headers.Authorization = `Bearer ${user.idToken}`;
  const response = await fetch(serviceUrl, { method: "POST", headers, body: JSON.stringify({ data: { op, body } }),
    signal: AbortSignal.timeout(40000) });
  const result = await response.json();
  if (expected) {
    assert.equal(result.error?.status, expected, op);
    return null;
  }
  assert.ok(response.ok, `${op}: ${result.error?.status ?? response.status}`);
  return result.result;
}
const mutation = (peer, action, revision) => ({ peer: peer.uid, action, revision, requestId: randomUUID() });

async function makeProof(user, input, signing, previous) {
  if (input.operation === "register") input = { enc: signing.enc, ...input };
  const challenge = await call(user, "challenge", input);
  const body = { challengeId: challenge.challengeId, signature: sign("sha256", Buffer.from(challenge.payload), signing.pair.privateKey).toString("base64") };
  if (challenge.box) {
    const suite = new CipherSuite({ kem: new DhkemP256HkdfSha256(), kdf: new HkdfSha256(), aead: new Aes128Gcm() });
    const privateKey = await suite.kem.importKey("jwk", signing.encryption.privateKey.export({ format: "jwk" }), false);
    const box = Buffer.from(challenge.box, "base64");
    const ctx = await suite.createRecipientContext({ recipientKey: privateKey, info: possessionInfo, enc: box.subarray(0, 65) });
    body.answer = Buffer.from(await ctx.open(box.subarray(65), Buffer.from(challenge.payload))).toString("base64");
    if (previous) body.previousSignature = sign("sha256", Buffer.from(challenge.payload), previous.pair.privateKey).toString("base64");
  }
  return body;
}
async function proof(user, input, signing, expected = null, previous = null) {
  const body = await makeProof(user, input, signing, previous);
  await call(user, "prove", body, expected);
  return body;
}
function bound(operation, peer, snapshot) {
  return { operation, peer: peer.uid, fingerprint: snapshot.peer.fingerprint, ...snapshot.scope,
    ...(operation === "grant" ? {reference:snapshot.reference} : {}) };
}

test("local route, default-deny rules, cloud isolation and Auth-only deletion", async () => {
  const run = randomUUID().slice(0, 8);
  const user = await makeUser("authonly", run);
  await call(null, "list", {}, "UNAUTHENTICATED");
  const denied = await fetch(`${firestoreUrl}/profiles/${user.uid}`, {
    headers: { Authorization: `Bearer ${user.idToken}` }, signal: AbortSignal.timeout(10000),
  });
  assert.equal(denied.status, 403);
  const cloud = await fetch(serviceUrl + "Https", {
    method: "POST", headers: { "Content-Type": "application/json", Authorization: `Bearer ${user.idToken}` },
    body: JSON.stringify({ data: { op: "list", body: {} } }), signal: AbortSignal.timeout(10000),
  });
  assert.ok([401, 403].includes(cloud.status));
  const maintenance = await fetch(serviceUrl.replace(/friendNetwork$/, "trustedMaintenance"),
    { method: "POST", signal: AbortSignal.timeout(10000) });
  assert.equal(maintenance.status, 404);
  const profile = await makeUser("profile", run);
  await call(profile, "profileSave", { name: "Fictional fixture", username: profile.username, discoverable: false });
  assert.equal((await call(profile, "list", {})).profile.username, profile.username);
  assert.equal((await call(user, "deleteBegin", {})).phase, "pending");
  assert.equal((await call(user, "deleteBegin", {})).phase, "pending");
  assert.equal((await call(user, "deleteStep", {})).phase, "complete");
  await assert.rejects(getAuth(app).getUser(user.uid), { code: "auth/user-not-found" });
});

test("three authenticated accounts, transaction retries, device trust, consent and deletion recovery", { timeout: 140000 }, async () => {
  const run = process.env.PM_FRIEND_RUN_ID ?? randomUUID().slice(0, 8);
  assert.match(run, /^[a-z0-9]{4,12}$/);
  const [a, b, c] = await Promise.all(["alpha", "bravo", "charlie"].map(label => makeUser(label, run)));
  await call(null, "list", {}, "UNAUTHENTICATED");
  await Promise.all([a, b, c].map(user => call(user, "profileSave", {
    username: user.username, name: `Fixture ${user.label}`, discoverable: true,
  })));
  await call(c, "profileSave", { username: a.username, name: "Fixture charlie", discoverable: true }, "ALREADY_EXISTS");
  for (const path of [`profiles/${b.uid}`, "usernames", "relay/fixture"]) {
    const raw = await fetch(`${firestoreUrl}/${path}`, { headers: { Authorization: `Bearer ${c.idToken}` } });
    assert.equal(raw.status, 403, "Firestore client access denied");
  }
  assert.equal((await call(a, "find", { username: b.username })).person.uid, b.uid);
  assert.equal((await call(c, "find", { username: "unknown_fixture" })).person, null);

  const request = mutation(b, "request", 0);
  const reversed = mutation(a, "request", 0);
  const races = await Promise.allSettled([call(a, "change", request), call(a, "change", request), call(b, "change", reversed)]);
  assert.ok(races.some(result => result.status === "fulfilled"));
  const aPage = await call(a, "list", {});
  const bPage = await call(b, "list", {});
  assert.equal(aPage.people.length, 1);
  assert.equal(bPage.people.length, 1);
  assert.equal(aPage.people[0].revision, 1);
  const receiver = aPage.people[0].state === "INCOMING" ? a : b;
  const requester = receiver.uid === a.uid ? b : a;
  const accept = mutation(requester, "accept", 1);
  await call(c, "change", mutation(requester, "accept", 1), "FAILED_PRECONDITION");
  await call(receiver, "change", accept);
  await call(receiver, "change", accept);
  assert.equal((await call(a, "list", {})).people[0].state, "FRIEND");
  assert.deepEqual((await call(c, "list", {})).people, []);
  await call(c, "trust", { peer: a.uid }, "PERMISSION_DENIED");
  await call(a, "trust", { peer: b.uid }, "FAILED_PRECONDITION");

  const [ka, kb, kb2] = [device(), device(), device()];
  const rejected = await proof(a, { operation: "register", key: ka.key, replace: false }, kb, "PERMISSION_DENIED");
  await call(c, "prove", rejected, "PERMISSION_DENIED");
  const registered = await proof(a, { operation: "register", key: ka.key, replace: false }, ka);
  await call(a, "prove", registered, "PERMISSION_DENIED");
  await proof(b, { operation: "register", key: kb.key, replace: false }, kb);
  const first = await call(a, "trust", { peer: b.uid });
  assert.equal(first.peer.fingerprint, kb.fingerprint);
  assert.equal(first.approved, false);
  assert.equal(first.consent, false);

  const revision = randomUUID();
  await proof(a, { operation: "publish", reference: revision }, ka);
  const declared = await call(a, "trust", { peer: b.uid });
  await proof(a, bound("grant", b, declared), ka, "FAILED_PRECONDITION");
  await proof(a, bound("approve", b, declared), ka);
  await proof(a, bound("grant", b, declared), ka);
  assert.equal((await call(a, "trust", { peer: b.uid })).consent, true);
  assert.equal((await call(b, "trust", { peer: a.uid })).consent, false);

  await proof(b, { operation: "register", key: kb2.key, replace: true }, kb2, null, kb);
  const replacement = await call(a, "trust", { peer: b.uid });
  assert.equal(replacement.peer.fingerprint, kb2.fingerprint);
  assert.equal(replacement.approved, false);
  assert.equal(replacement.keyChanged, true);
  assert.equal(replacement.consent, false);
  await call(a, "challenge", bound("approve", b, declared), "FAILED_PRECONDITION");
  await proof(a, bound("approve", b, replacement), ka);
  await proof(a, bound("grant", b, replacement), ka);
  const delayed = await call(a, "challenge", bound("grant", b, replacement));
  await proof(a, bound("revoke", b, replacement), ka);
  await call(a, "prove", { challengeId: delayed.challengeId,
    signature: sign("sha256", Buffer.from(delayed.payload), ka.pair.privateKey).toString("base64") }, "FAILED_PRECONDITION");
  assert.equal((await call(a, "trust", { peer: b.uid })).consent, false);
  await proof(a, { operation: "publish", reference: null }, ka);
  await proof(a, { operation: "publish", reference: revision }, ka, "FAILED_PRECONDITION");
  await call(b, "deviceRevoke", { epoch: 2 });
  await call(b, "deviceRevoke", { epoch: 2 });
  await call(a, "trust", { peer: b.uid }, "FAILED_PRECONDITION");

  await call(a, "change", mutation(b, "remove", 2));
  assert.equal((await call(a, "find", { username: b.username })).person.state, "NONE");
  const block = mutation(b, "block", 3);
  await call(a, "change", block);
  assert.equal((await call(b, "find", { username: a.username })).person, null);
  await call(b, "change", mutation(a, "request", 4), "FAILED_PRECONDITION");
  await call(a, "change", mutation(b, "unblock", 4));
  assert.equal((await call(b, "find", { username: a.username })).person.state, "NONE");
  const pending = mutation(c, "request", 0);
  await call(a, "change", pending);
  await call(c, "change", mutation(a, "decline", 1));
  await call(a, "change", mutation(c, "request", 2));
  await call(a, "change", mutation(c, "cancel", 3));
  await call(a, "change", mutation(c, "request", 4));

  const deletion = await call(c, "deleteBegin", {});
  assert.equal(deletion.phase, "pending");
  await call(c, "list", {}, "PERMISSION_DENIED");
  assert.equal((await call(a, "find", { username: c.username })).person, null);
  assert.equal((await call(a, "list", {})).people.some(person => person.uid === c.uid), false);
  // Simulate a client restart before cleanup using a new SDK-equivalent Auth session.
  const resumed = { ...c, ...(await authRequest("signInWithPassword", { email: c.email, password, returnSecureToken: true })) };
  assert.equal((await call(resumed, "deleteBegin", {})).phase, "pending");
  let state = await call(resumed, "deleteStep", {});
  for (let page = 0; state.phase === "pending" && page < 5; page++) state = await call(resumed, "deleteStep", {});
  assert.equal(state.phase, "complete");
  await assert.rejects(getAuth(app).getUser(c.uid), { code: "auth/user-not-found" });
  assert.equal((await call(a, "list", {})).profile.username, a.username);
  assert.equal((await call(b, "list", {})).profile.username, b.username);
});

test("dual device possession, substitution, recovery and fresh comparison", async () => {
  const run = process.env.PM_FRIEND_RUN_ID ?? randomUUID().slice(0, 8);
  const [a, b] = await Promise.all(["delta", "echo"].map(label => makeUser(label, run)));
  await Promise.all([a, b].map(user => call(user, "profileSave", { username: user.username, name: user.label, discoverable: false })));
  await call(a, "change", mutation(b, "request", 0));
  await call(b, "change", mutation(a, "accept", 1));
  const ka = device(), kb = device(), next = device();
  const registration = (device, replace) => ({ operation: "register", key: device.key, replace });
  const initial = await makeProof(a, registration(ka, false), ka);
  await call(b, "prove", initial, "PERMISSION_DENIED");
  const { answer, ...signingOnly } = initial;
  await call(a, "prove", signingOnly, "PERMISSION_DENIED");
  await call(a, "prove", { ...initial, answer: Buffer.alloc(32).toString("base64") }, "PERMISSION_DENIED");
  await call(a, "prove", initial);
  await call(a, "prove", initial, "PERMISSION_DENIED");
  await proof(b, registration(kb, false), kb);
  const trust = await call(a, "trust", { peer: b.uid });
  assert.equal(trust.peer.fingerprint, kb.fingerprint);
  await proof(a, bound("approve", b, trust), ka);
  const rotating = await makeProof(b, registration(next, true), next, kb);
  const { previousSignature, ...noContinuity } = rotating;
  await call(b, "prove", noContinuity, "PERMISSION_DENIED");
  await call(b, "prove", rotating);
  const changed = await call(a, "trust", { peer: b.uid });
  assert.ok(changed.keyChanged && !changed.approved);
  await call(a, "challenge", bound("approve", b, trust), "FAILED_PRECONDITION");
  const reverseTrust = await call(b, "trust", { peer: a.uid });
  const outstanding = await makeProof(b, bound("approve", a, reverseTrust), next);
  await call(b, "deviceRevoke", { epoch: 2 });
  await call(b, "prove", outstanding, "FAILED_PRECONDITION");
  const recovered = device();
  await proof(b, registration(recovered, true), recovered);
  assert.equal((await call(a, "trust", { peer: b.uid })).approved, false);
});

test("synthetic relay checkpoint fixture", async () => {
  const run = process.env.PM_FRIEND_RUN_ID;
  const phase = process.env.PM_RELAY_PHASE;
  assert.match(run, /^[a-z0-9]{4,12}$/);
  const { getFirestore } = await import("firebase-admin/firestore");
  const { advanceDeletion, maintain } = await import("./maintenance.js");
  const db = getFirestore(app), auth = getAuth(app);
  if (["durable-status", "durable-expire", "durable-observe", "foreground-cap"].includes(phase)) {
    const receiver = await auth.getUserByEmail(`bravo-${run}@example.invalid`);
    const deliveries = await db.collection("deliveries").where("members", "array-contains", receiver.uid).get();
    assert.equal(deliveries.size, 1);
    const entry = deliveries.docs[0], stage = process.env.PM_RELAY_EXPECT_STAGE;
    if (phase === "durable-expire") {
      assert.equal(entry.get("status"), "acknowledged");
      await entry.ref.update({ expiresAt: new Date(0) });
      return;
    }
    if (phase === "durable-observe" || phase === "foreground-cap") {
      const expiry = phase === "foreground-cap" ? Date.now() + 300_000 : entry.get("expiresAt").toMillis();
      if (phase === "foreground-cap") {
        assert.equal(entry.get("status"), "queued");
        assert.ok(expiry < entry.get("expiresAt").toMillis());
        await entry.ref.update({ expiresAt: new Date(expiry) });
      }
      const challenges = await db.collection("challenges").where("actor", "==", receiver.uid).get();
      const count = operation => challenges.docs.filter(doc => doc.get("operation") === operation).length;
      console.log(JSON.stringify({
        stage: entry.get("status"),
        expiresAt: expiry,
        headerExpiresAt: JSON.parse(entry.get("encodedHeader"))[12],
        ciphertextPresent: (await db.collection("relay").doc(entry.id).get()).exists,
        ack: count("relayAck"), fetch: count("relayFetch"), lease: count("relayLease"),
      }));
      return;
    }
    assert.equal(entry.get("status"), stage);
    assert.equal((await db.collection("relay").doc(entry.id).get()).exists, stage === "queued");
    return;
  }
  if (phase === "contacts-seed" || phase === "contacts-assert") {
    const labels = ["alpha", "bravo", "charlie", "delta", "echo", "foxtrot", "golf", "hotel"];
    if (phase === "contacts-seed") {
      const users = await Promise.all(labels.map(label => makeUser(label, run)));
      await Promise.all(users.map(user => call(user, "profileSave", {
        username: user.username, name: "Contact fixture " + user.label, discoverable: user.label !== "foxtrot",
      })));
      await call(users[4], "change", mutation(users[0], "block", 0));
    } else {
      const [alpha, charlie, hotel] = await Promise.all(["alpha", "charlie", "hotel"].map(label => auth.getUserByEmail(`${label}-${run}@example.invalid`)));
      const pairs = await db.collection("relationships").where("members", "array-contains", alpha.uid).get();
      assert.equal(pairs.docs.filter(pair => pair.get("state") === "pending").length, 0);
      assert.ok(pairs.docs.some(pair => pair.get("state") === "friend" && pair.get("members").includes(hotel.uid)));
      assert.ok(pairs.docs.every(pair => !pair.get("members").includes(charlie.uid)));
      for (const collection of ["grants", "pins"]) {
        assert.equal((await db.collection(collection).where("members", "array-contains", alpha.uid).get()).size, 0);
      }
    }
    return;
  }
  if (phase === "connected-seed") {
    const [a, b, c, d] = await Promise.all(["alpha", "bravo", "charlie", "delta"].map(label => makeUser(label, run)));
    await Promise.all([a, b, c, d].map(user => call(user, "profileSave", {
      username: user.username, name: "Fixture " + user.label, discoverable: false,
    })));
    await Promise.all([call(a, "change", mutation(b, "request", 0)), call(c, "change", mutation(b, "request", 0))]);
    return;
  }
  if (phase === "seed") {
    const [a, b, c] = await Promise.all(["alpha", "bravo", "charlie"].map(label => makeUser(label, run)));
    await Promise.all([a, b, c].map(user => call(user, "profileSave", { username: user.username, name: user.label, discoverable: false })));
    await call(a, "change", mutation(b, "request", 0));
    await call(b, "change", mutation(a, "accept", 1));
    return;
  }
  async function user(label) {
    const email = `${label}-${run}@example.invalid`;
    const { uid } = await auth.getUserByEmail(email);
    return { uid, ...(await authRequest("signInWithPassword", { email, password, returnSecureToken: true })) };
  }
  if (phase === "rate") {
    const [b, c] = await Promise.all(["bravo", "charlie"].map(user));
    const probes = [
      ["relayStatusBudgets", "relayStatus", { peer: b.uid, inbound: true }],
      ["proofBudgets", "prove", { challengeId: randomUUID(), signature: Buffer.alloc(72).toString("base64") }],
    ];
    for (const [collection, operation, input] of probes) {
      await call(c, operation, input, "PERMISSION_DENIED");
      const budget = db.collection(collection).doc(c.uid);
      assert.ok((await budget.get()).get("count") > 0);
      await budget.set({ minute: Math.floor(Date.now() / 60000), count: 60, expiresAt: new Date(Date.now() + 120000) });
      await call(c, operation, input, "RESOURCE_EXHAUSTED");
    }
    return;
  }
  const [a, b, c] = await Promise.all(["alpha", "bravo", "charlie"].map(user));
  const rows = await db.collection("deliveries").where("members", "array-contains", a.uid).get();
  assert.equal(rows.size, 1, "retry must retain a single delivery");
  const row = rows.docs[0];
  const relay = db.collection("relay").doc(row.id);
  const header = JSON.parse(row.get("encodedHeader"));
  if (phase === "expire") {
    const stored = await relay.get();
    assert.deepEqual(Object.keys(stored.data()).sort(), ["bytes", "expiresAt", "members"]);
    assert.equal(stored.get("bytes")[0], 0x84);
    assert.equal(stored.get("bytes").includes(Buffer.from("Photo Mitra synthetic relay fixture v1")), false);
    assert.ok(header[12] - header[11] <= 604800);
    const raw = await fetch(`${firestoreUrl}/relay/${row.id}`, { headers: { Authorization: `Bearer ${b.idToken}` } });
    assert.equal(raw.status, 403);
    await call(c, "relayStatus", { peer: a.uid, inbound: true }, "PERMISSION_DENIED");
    const kc = device();
    await proof(c, { operation: "register", key: kc.key, replace: false }, kc);
    const bStatus = await call(b, "relayStatus", { peer: a.uid, inbound: true });
    await proof(b, { operation: "relayFetch", peer: a.uid, scope: bStatus.scope }, kc, "PERMISSION_DENIED");
    await proof(c, { operation: "relayFetch", peer: a.uid, scope: row.id }, kc, "PERMISSION_DENIED");
    await proof(c, { operation: "relayAck", peer: a.uid, scope: row.id, digest: row.get("digest"), message: header[10] },
      kc, "PERMISSION_DENIED");
    async function deniedWhile(ref, change, status) {
      const previous = (await ref.get()).data();
      try {
        await ref.update(change);
        await call(b, "relayStatus", { peer: a.uid, inbound: true }, status);
      } finally { await ref.set(previous); }
    }
    await deniedWhile(db.collection("accounts").doc(a.uid), { reference: randomUUID() }, "PERMISSION_DENIED");
    const pairs = await db.collection("relationships").where("members", "array-contains", a.uid).get();
    assert.equal(pairs.size, 1);
    await deniedWhile(pairs.docs[0].ref, { blocks: [a.uid] }, "PERMISSION_DENIED");
    await deniedWhile(pairs.docs[0].ref, { state: "none" }, "PERMISSION_DENIED");
    const devices = await db.collection("devices").where("uid", "==", b.uid).get();
    assert.equal(devices.size, 1);
    await deniedWhile(devices.docs[0].ref, { active: false }, "FAILED_PRECONDITION");
    // Move document expiry into the past without removing its ciphertext. The receiver must deny access.
    await row.ref.update({ expiresAt: new Date(0) });
    return;
  }
  if (phase === "restore") {
    await row.ref.update({ expiresAt: new Date(header[12] * 1000) });
    return;
  }
  assert.equal(phase, "maintenance");
  assert.equal(row.get("status"), "acknowledged");
  assert.equal((await relay.get()).exists, false);
  await row.ref.update({ expiresAt: new Date(0) });
  // Simulate a bounded batch of ciphertext whose expiry passed without an ACK.
  const expired = db.collection("relay").doc(randomUUID());
  await expired.set({ bytes: Buffer.alloc(32), expiresAt: new Date(0), members: [b.uid, c.uid] });
  await call(a, "deleteBegin", {});
  await assert.rejects(advanceDeletion(db, {
    revokeRefreshTokens: uid => auth.revokeRefreshTokens(uid),
    async deleteUser(uid) { await auth.deleteUser(uid); throw new Error("Simulated interruption after provider deletion"); },
  }, a.uid));
  const task = db.collection("deletions").doc(a.uid);
  assert.equal((await task.get()).get("phase"), "auth");
  await assert.rejects(auth.getUser(a.uid), { code: "auth/user-not-found" });
  assert.equal((await maintain(db, auth)).deferred, 0);
  await maintain(db, auth);
  assert.equal((await task.get()).get("phase"), "complete");
  assert.equal((await expired.get()).exists, false);
  assert.equal((await auth.getUser(b.uid)).uid, b.uid);
});

test("trusted attestation registration and invalidation", { timeout: 120000, skip: !process.env.PM_ATTESTATION_FIXTURE_CP }, async t => {
  const env = { FUNCTIONS_EMULATOR: "true", GCLOUD_PROJECT: project, FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099",
    FIRESTORE_EMULATOR_HOST: "127.0.0.1:8080" };
  const db = getFirestore(app);
  const fixture = spawn("java", ["-cp", process.env.PM_ATTESTATION_FIXTURE_CP,
    "org.jeelunbound.photofriends.attestation.FictionalAttestationCertificatesKt"], { stdio: ["pipe", "pipe", "ignore"] });
  const lines = createInterface({ input: fixture.stdout })[Symbol.asyncIterator]();
  t.after(async () => {
    fixture.stdin.end();
    fixture.kill();
    await trustRef(db).delete();
  });
  const roots = (await lines.next()).value.split(" ").map(der => ({
    der, fingerprint: createHash("sha256").update(Buffer.from(der, "base64")).digest("hex"),
  }));
  const policy = { packageName: "org.jeelunbound.photofriends", signingDigests: [Buffer.alloc(32, 11).toString("hex")],
    appVersion: 3, osVersion: 120000, osPatch: 202601, vendorPatch: 20260101, bootPatch: 20260101 };
  const config = { environment: "synthetic", roots: [roots[0]], policy };
  const status = (entries = {}) => ({ json: JSON.stringify({ entries }), maxAgeMs: 3600000 });
  const refresh = (overrides = {}, entries) => refreshLocalTrust(db, { ...config, ...overrides }, async () => status(entries), env);
  const run = randomUUID().slice(0, 8);
  const alice = await makeUser("attalice", run);
  const bob = await makeUser("attbob", run);
  const old = device(), second = device(), peer = device();
  for (const user of [alice, bob]) {
    await call(user, "profileSave", { name: "Fictional Attestation", username: user.username, discoverable: false });
  }

  async function chain(publicKey, nonce, purpose, root = 0) {
    fixture.stdin.write([publicKey, nonce, purpose, "valid", root].join(" ") + "\n");
    const line = await lines.next();
    assert.equal(line.done, false);
    return [line.value, roots[root].der];
  }
  async function registration(user, keys, previous, root = 0) {
    const reservation = await call(user, "attestReserve", { replace: !!previous });
    const body = await makeProof(user, { operation: "register", key: keys.key, replace: !!previous,
      reservationId: reservation.reservationId }, keys, previous);
    const agreementKey = keys.encryption.publicKey.export({ type: "spki", format: "der" }).toString("base64");
    return { reservation, body: { ...body,
      signingChain: await chain(keys.key, reservation.signingNonce, "SIGNING", root),
      agreementChain: await chain(agreementKey, reservation.agreementNonce, "KEY_AGREEMENT", root),
    } };
  }

  await call(null, "attestReserve", { replace: false }, "UNAUTHENTICATED");
  await call(bob, "attestReserve", { replace: false }, "UNAVAILABLE");
  await assert.rejects(refreshLocalTrust(db, config, async () => status(), { PM_ENVIRONMENT: "production" }));
  assert.equal(cloudAllows({ appId: "approved", metadata: true }, "attestProve", "approved"), false);
  await refresh();
  const aliceRegistration = await registration(alice, old);
  const bad = (await chain(second.key, aliceRegistration.reservation.signingNonce, "SIGNING"));
  await call(alice, "attestProve", { ...aliceRegistration.body, signingChain: bad }, "PERMISSION_DENIED");
  const { answer: _answer, ...withoutAnswer } = aliceRegistration.body;
  await call(alice, "attestProve", withoutAnswer, "PERMISSION_DENIED");
  await call(bob, "attestProve", aliceRegistration.body, "PERMISSION_DENIED");
  const { signingChain: _s, agreementChain: _a, ...legacyProof } = aliceRegistration.body;
  await call(alice, "prove", legacyProof, "PERMISSION_DENIED");
  const commits = await Promise.allSettled([call(alice, "attestProve", aliceRegistration.body),
    call(alice, "attestProve", aliceRegistration.body)]);
  assert.equal(commits.filter(result => result.status === "fulfilled").length, 1);
  assert.match(commits.find(result => result.status === "rejected").reason.message, /PERMISSION_DENIED|FAILED_PRECONDITION/);
  assert.equal((await db.collection("attestationReservations").doc(alice.uid).get()).exists, false);
  await call(alice, "attestProve", aliceRegistration.body, "PERMISSION_DENIED");
  // The first account used its attempt budget. Use the trusted test harness to start its next fixture window.
  await db.collection("attestationBudgets").doc(alice.uid).delete();

  const bobRegistration = await registration(bob, peer);
  await call(bob, "attestProve", bobRegistration.body);
  const expiredUser = await makeUser("attexpired", run);
  await call(expiredUser, "profileSave", { name: "Fictional Expiry", username: expiredUser.username, discoverable: false });
  const expired = await registration(expiredUser, device());
  await db.collection("attestationReservations").doc(expiredUser.uid).update({ expiresAt: new Date(Date.now() - 1) });
  await call(expiredUser, "attestProve", expired.body, "PERMISSION_DENIED");
  await call(alice, "change", mutation(bob, "request", 0));
  await call(bob, "change", mutation(alice, "accept", 1));
  await proof(alice, { operation: "approve", ...bound("approve", bob, await call(alice, "trust", { peer: bob.uid })) }, old);
  await proof(bob, { operation: "approve", ...bound("approve", alice, await call(bob, "trust", { peer: alice.uid })) }, peer);
  await proof(alice, { operation: "publish", reference: randomUUID() }, old);
  await proof(alice, { operation: "grant", ...bound("grant", bob, await call(alice, "trust", { peer: bob.uid })) }, old);
  const { scope } = await call(alice, "relayStatus", { peer: bob.uid, inbound: false });
  const { header } = await call(alice, "prove", await makeProof(alice, { operation: "relayPrepare", peer: bob.uid, scope }, old));
  // Seed only delivery metadata after Prepare. No media or reference bytes enter the fixture.
  await db.collection("deliveries").doc(scope).update({ status: "acknowledged" });
  const sendProof = async op => makeProof(bob, { operation: op, peer: alice.uid, scope, message: header[10] }, peer);
  const preflight = await call(bob, "prove", await sendProof("relayPreflight"));
  assert.ok(preflight.expires <= (await trustRef(db).get()).data().freshUntil);
  const pendingLease = await sendProof("relayLease");
  const pendingSend = await sendProof("relayPreflight");
  const pendingPrepare = await makeProof(alice, { operation: "relayPrepare", peer: bob.uid, scope }, old);

  const aliceDevices = await db.collection("devices").where("uid", "==", alice.uid).get();
  const record = aliceDevices.docs[0];
  assert.equal(record.data().attestation.environment, "synthetic");
  assert.equal(Object.hasOwn(record.data(), "productionEligible"), false);
  const oldEvidence = record.data().attestation;
  const revoked = { [new X509Certificate(Buffer.from(aliceRegistration.body.signingChain[0], "base64"))
    .serialNumber.toLowerCase().replace(/^0+/, "")]: { status: "REVOKED" } };
  await refresh({}, revoked);
  await call(bob, "prove", pendingLease, "PERMISSION_DENIED");
  await call(bob, "prove", pendingSend, "PERMISSION_DENIED");
  await call(alice, "prove", pendingPrepare, "PERMISSION_DENIED");

  await refresh({ roots }, revoked);
  const replacement = await registration(alice, second, old, 1);
  await call(alice, "attestProve", replacement.body);
  assert.equal((await record.ref.get()).data().active, false);
  const newTrust = await call(bob, "trust", { peer: alice.uid });
  assert.equal(newTrust.peer.epoch, 2);
  await call(bob, "relayStatus", { peer: alice.uid, inbound: true }, "PERMISSION_DENIED");
  await call(alice, "challenge", { operation: "register", replace: true, key: old.key, enc: old.enc }, "PERMISSION_DENIED");

  const beforeFailure = (await trustRef(db).get()).data().fetchedAt;
  await assert.rejects(refreshLocalTrust(db, { ...config, roots }, async () => ({ json: "{}", maxAgeMs: 60000 }), env));
  const blocked = (await trustRef(db).get()).data();
  assert.equal(blocked.blocked, true);
  assert.equal(blocked.fetchedAt, beforeFailure);
  await call(alice, "trust", { peer: bob.uid }, "PERMISSION_DENIED");
  await refresh({ roots, policy: { ...policy, appVersion: 4 } }, revoked);
  await call(alice, "trust", { peer: bob.uid }, "PERMISSION_DENIED");
  await refresh({ roots: [roots[1]] }, revoked);
  await call(alice, "trust", { peer: bob.uid }, "PERMISSION_DENIED");
  await refresh({ roots }, revoked);
  await trustRef(db).update({ freshUntil: Date.now() - 1 });
  await call(alice, "trust", { peer: bob.uid }, "PERMISSION_DENIED");
  await refresh({ roots }, revoked);
  const next = (await db.collection("devices").where("uid", "==", alice.uid).get()).docs.find(doc => doc.data().epoch === 2);
  await next.ref.update({ attestation: { ...next.data().attestation, validUntil: Date.now() - 1 } });
  await call(bob, "trust", { peer: alice.uid }, "PERMISSION_DENIED");
  assert.equal(oldEvidence.rootIds[0], roots[0].fingerprint);
  await call(alice, "deviceRevoke", { epoch: 2 });
  const recovery = await registration(alice, device(), old, 1);
  delete recovery.body.previousSignature;
  await call(alice, "attestProve", recovery.body);
  await call(alice, "deleteBegin", {});
  await call(bob, "trust", { peer: alice.uid }, "PERMISSION_DENIED");
});

test("fictional relay requires current account keys, notice and live consent at proof time", async () => {
  const { cbor } = await import("./relay.js");
  const { advanceDeletion } = await import("./maintenance.js");
  const db = getFirestore(app);
  const run = randomUUID().slice(0, 8);
  const [a,b] = await Promise.all(["send","recv"].map(label => makeUser(label, run)));
  const ka = device(), kb = device();
  for (const [u,k] of [[a,ka],[b,kb]]) {
    await call(u,"profileSave",{ username: u.username, name: "Fixture", discoverable: true });
    await proof(u,{ operation: "register", key: k.key, replace: false },k);
  }
  await call(a,"change",mutation(b,"request",0));
  await call(b,"change",mutation(a,"accept",1));
  const status = () => call(a,"trust",{peer:b.uid});
  await proof(a,{operation:"publish",reference:randomUUID()},ka);
  const snapshot = await status();
  await proof(a,bound("approve",b,snapshot),ka);
  const intended = bound("grant",b,snapshot);
  const {reference, ...missing} = intended;
  await call(a,"challenge",missing,"INVALID_ARGUMENT");
  await call(a,"challenge",{...intended,reference:randomUUID()},"FAILED_PRECONDITION");
  await proof(a,intended,ka);
  const inbound = {peer:a.uid,inbound:true};
  await call(b,"relayStatus",inbound,"PERMISSION_DENIED");
  await proof(b,bound("approve",a,await call(b,"trust",{peer:a.uid})),kb);
  const {scope} = await call(b,"relayStatus",inbound);
  const grant = (await db.collection("grants").where("owner","==",a.uid).get()).docs[0];
  assert.equal((await status()).consent, true);
  await grant.ref.update({notice:"retired"});
  assert.equal((await status()).consent, false);
  await call(b,"relayStatus",inbound,"PERMISSION_DENIED");
  await grant.ref.update({notice:grant.get("notice")});
  await grant.ref.update({reference:randomUUID()});
  assert.equal((await status()).consent,false);
  await call(b,"relayStatus",inbound,"PERMISSION_DENIED");
  await grant.ref.update({reference});
  const recipient = (await db.collection("devices").where("uid","==",b.uid).get()).docs[0];
  await recipient.ref.update({epoch:2});
  await call(b,"relayStatus",inbound,"FAILED_PRECONDITION");
  await recipient.ref.update({epoch:1});
  async function relay(operation, extra = {}, packet) {
    const outgoing = operation === "relayPrepare" || operation === "relayUpload";
    const [user,peer,key] = outgoing ? [a,b,ka] : [b,a,kb];
    const body = await makeProof(user,{operation,peer:peer.uid,scope,...extra},key);
    if (packet) body.packet = packet;
    return call(user,"prove",body);
  }
  const {header} = await relay("relayPrepare");
  const message = header[10], aad = cbor(header);
  const suite = new CipherSuite({kem:new DhkemP256HkdfSha256(), kdf:new HkdfSha256(), aead:new Aes128Gcm()});
  const recipientPublicKey = await suite.kem.deserializePublicKey(Buffer.from(kb.enc,"base64"));
  const info = Buffer.concat([Buffer.from("photo-mitra.reference.hpke.v1"),aad]);
  const sender = await suite.createSenderContext({recipientPublicKey,info});
  const plain = Buffer.from("fictional relay verification");
  const ciphertext = Buffer.from(await sender.seal(plain,aad));
  const payload = cbor([aad,Buffer.from(sender.enc),ciphertext]);
  const protectedBytes = Buffer.from([0xa1,1,0x26]);
  const signature = sign("sha256",cbor(["Signature1",protectedBytes,Buffer.alloc(0),payload]),
    {key:ka.pair.privateKey,dsaEncoding:"ieee-p1363"});
  const wire = Buffer.concat([Buffer.from([0x84]),cbor(protectedBytes),Buffer.from([0xa0]),cbor(payload),cbor(signature)]);
  const digest = createHash("sha256").update(wire).digest("hex");
  await relay("relayUpload",{message,digest},wire.toString("base64"));
  const fetchProof = await makeProof(b,{operation:"relayFetch",peer:a.uid,scope},kb);
  await call(a,"prove",fetchProof,"PERMISSION_DENIED");
  const download = await call(b,"prove",fetchProof);
  await call(b,"prove",fetchProof,"PERMISSION_DENIED");
  assert.deepEqual(Buffer.from(download.packet,"base64"),wire);
  const recipientKey = await suite.kem.importKey("jwk",kb.encryption.privateKey.export({format:"jwk"}),false);
  const receiver = await suite.createRecipientContext({recipientKey,info,enc:sender.enc});
  assert.deepEqual(Buffer.from(await receiver.open(ciphertext,aad)),plain);
  await relay("relayAck",{message,digest});
  assert.equal((await relay("relayAck",{message,digest})).acknowledged,true);
  assert.equal((await relay("relayFetch")).packet,undefined);
  assert.equal((await db.collection("relay").doc(scope).get()).exists,false);
  const lease = await relay("relayLease",{message});
  assert.ok(lease.expires > lease.serverTime && lease.expires <= Math.min(lease.serverTime+86400000,header[12]*1000));
  assert.equal((await relay("relayPreflight",{message})).message,message);
  const pending = await makeProof(b,{operation:"relayPreflight",peer:a.uid,scope,message},kb);
  const delayed = await makeProof(a,intended,ka);
  await proof(a,bound("revoke",b,snapshot),ka);
  await call(a,"prove",delayed,"FAILED_PRECONDITION");
  await call(b,"prove",pending,"PERMISSION_DENIED");
  await call(b,"relayStatus",inbound,"PERMISSION_DENIED");
  const stale = await makeProof(a,intended,ka);
  await proof(a,{operation:"publish",reference:randomUUID()},ka);
  await call(a,"prove",stale,"FAILED_PRECONDITION");
  await proof(a,bound("grant",b,await status()),ka);
  const renewed = await call(b,"relayStatus",inbound);
  assert.notEqual(renewed.scope,scope);
  const waiting = await makeProof(b,{operation:"relayFetch",peer:a.uid,scope:renewed.scope},kb);
  await call(b,"deviceRevoke",{epoch:1});
  await call(b,"prove",waiting,"FAILED_PRECONDITION");
  await call(b,"relayStatus",inbound,"FAILED_PRECONDITION");
  await call(a,"deleteBegin",{});
  await call(b,"trust",{peer:a.uid},"PERMISSION_DENIED");
  assert.equal((await advanceDeletion(db,getAuth(app),a.uid)).phase,"complete");
  assert.equal((await advanceDeletion(db,getAuth(app),a.uid)).phase,"complete");
  assert.equal((await grant.ref.get()).exists,false);
  assert.equal((await db.collection("deliveries").doc(scope).get()).exists,false);
  assert.equal((await recipient.ref.get()).exists,true);
});

test("metadata transaction rechecks withdrawal and deletion is independent of pilot membership", async () => {
  const { applyCloudRequest } = await import("./index.js");
  const { advanceDeletion } = await import("./maintenance.js");
  const db = getFirestore(app);
  const user = await makeUser("withdraw",randomUUID().slice(0,8));
  const live = await getAuth(app).verifyIdToken(user.idToken,true);
  const member = db.collection("pilotMembers").doc(user.uid);
  const control = db.collection("control").doc("connected");
  const previous = await control.get();
  assert.equal(previous.exists,false,"Use a fresh disposable Firestore emulator");
  await control.set({metadata:true,deletion:true});
  try {
    await member.set({active:true});
    const profile = {username:user.username,name:"Fixture",discoverable:false};
    await applyCloudRequest(db,live,"profileSave",profile);
    let admissions = 0;
    const withdrawing = {
      collection: db.collection.bind(db),
      async runTransaction(work) {
        const result = await db.runTransaction(work);
        if (++admissions === 1) await member.update({active:false});
        return result;
      }
    };
    await assert.rejects(applyCloudRequest(withdrawing,live,"profileSave",{...profile,name:"Changed"}),
      {code:"permission-denied"});
    assert.equal((await db.collection("profiles").doc(user.uid).get()).get("name"),"Fixture");
    await assert.rejects(applyCloudRequest(db,live,"relayStatus",{}),{code:"permission-denied"});
    await assert.rejects(applyCloudRequest(db,{...live,auth_time:1},"deleteBegin",{}),{code:"failed-precondition"});
    assert.equal((await applyCloudRequest(db,live,"deleteBegin",{})).phase,"pending");
    assert.equal((await advanceDeletion(db,getAuth(app),user.uid)).phase,"complete");
    assert.equal((await member.get()).exists,false);
    await assert.rejects(getAuth(app).getUser(user.uid),{code:"auth/user-not-found"});
  } finally { await control.delete(); }
});
