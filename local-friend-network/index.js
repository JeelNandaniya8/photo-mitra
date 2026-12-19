import { forwardRegistration, registrationRequest, registrationTarget } from "./registration.js";
import { initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";
import { FieldPath, getFirestore } from "firebase-admin/firestore";
import { HttpsError, onCall, onRequest } from "firebase-functions/v2/https";
import { defineString } from "firebase-functions/params";
import { createHash, createPublicKey, randomBytes, randomUUID, verify } from "node:crypto";

import { executeRelay, relayClaim, relayOperations, relayScope } from "./relay.js";
import { advanceDeletion, maintain } from "./maintenance.js";
import { bundleId, issuePossession } from "./device-possession.js";
import { attestedUntil, currentTrust, trustRef } from "./attestation-trust.js";
import { checkedChain, localAttestationEnabled, verifyAttestation } from "./attestation-verifier.js";

import { isMetadataOperation, cloudAllows, cloudControlAllows, cloudRuntime, DEMO, localRuntime, REGION, verifiedCloudCaller } from "./runtime-policy.js";

const callerIdentity = defineString("PM_CALLER_SERVICE_ACCOUNT", { default: "" });
const maintenanceIdentity = defineString("PM_MAINTENANCE_SERVICE_ACCOUNT", { default: "" });
const PAGE = 20;
const CONSENT = "directional-reference-v1";
const ACTIONS = new Set(["request", "accept", "decline", "cancel", "remove", "block", "unblock"]);
const DEVICE_ACTIONS = new Set(["register", "approve", "publish", "grant", "revoke"]);

function demand(valid, code = "invalid-argument") {
  if (!valid) throw new HttpsError(code, "Request unavailable.");
}
function digest(value) { return createHash("sha256").update(value).digest("hex"); }
function keyOf(...parts) { return digest(JSON.stringify(parts)); }
function id(value) {
  demand(typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value));
  return value;
}
function uuid(value) {
  demand(typeof value === "string" && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value));
  return value;
}
function handle(value) {
  demand(typeof value === "string" && /^[a-z][a-z0-9_]{2,23}$/.test(value));
  return value;
}
function name(value) {
  demand(typeof value === "string" && value === value.trim() && value.length > 0 && value.length <= 80 &&
    !/[\p{Cc}\p{Cf}]/u.test(value));
  return value;
}
function only(value, keys) {
  demand(value && Object.getPrototypeOf(value) === Object.prototype &&
    Object.keys(value).every(key => keys.includes(key)));
}
function keyData(value) {
  demand(typeof value === "string" && /^[A-Za-z0-9+/]{120,124}={0,2}$/.test(value));
  try {
    const bytes = Buffer.from(value, "base64");
    demand(bytes.toString("base64") === value);
    const publicKey = createPublicKey({ key: bytes, format: "der", type: "spki" });
    demand(publicKey.asymmetricKeyType === "ec" && publicKey.asymmetricKeyDetails.namedCurve === "prime256v1" &&
      publicKey.export({ format: "der", type: "spki" }).equals(bytes));
    return { publicKey, fingerprint: digest(bytes) };
  } catch {
    throw new HttpsError("invalid-argument", "Unsupported device key.");
  }
}
function recent(token, now) {
  demand(Number.isFinite(token.auth_time) && now / 1000 - token.auth_time >= 0 &&
    now / 1000 - token.auth_time <= 300, "failed-precondition");
}
function currentConsent(grant, owner, reference) {
  return grant?.active === true && grant.owner === owner && grant.notice === CONSENT &&
    Boolean(grant.id && reference) && grant.reference === reference;
}
function visibleState(pair, actor) {
  if (pair?.blocks?.includes(actor)) return "BLOCKED";
  if (pair?.blocks?.length) return "UNAVAILABLE";
  if (pair?.state === "friend") return "FRIEND";
  if (pair?.state === "pending") return pair.initiator === actor ? "OUTGOING" : "INCOMING";
  return "NONE";
}
function transition(pair, actor, action) {
  const state = visibleState(pair, actor);
  if (action === "block" && state !== "BLOCKED") {
    return { state: "none", initiator: null, blocks: [...pair.blocks, actor], incarnation: null };
  }
  if (action === "unblock" && state === "BLOCKED") {
    return { ...pair, blocks: pair.blocks.filter(uid => uid !== actor) };
  }
  if (action === "request" && state === "NONE") {
    return { state: "pending", initiator: actor, blocks: [], incarnation: randomUUID() };
  }
  if (action === "accept" && state === "INCOMING") return { ...pair, state: "friend" };
  if ((action === "decline" && state === "INCOMING") || (action === "cancel" && state === "OUTGOING") ||
      (action === "remove" && state === "FRIEND")) {
    return { state: "none", initiator: null, blocks: [], incarnation: null };
  }
  throw new HttpsError("failed-precondition", "Relationship changed.");
}

function services(projectId) {
  const app = initializeAppIfNeeded(projectId);
  return { db: getFirestore(app), auth: getAuth(app) };
}
let app;
function initializeAppIfNeeded(projectId) {
  app ??= initializeApp({ projectId });
  demand(app.options.projectId === projectId, "unavailable");
  return app;
}

function gateway(db, auth, actor, token, now, hosted = null, cloudOp = null) {
  const trustDocument = () => hosted ? db.collection("control").doc("hostedAttestation") : trustRef(db);
  const trusted = (data, at) => currentTrust(data, at, hosted?.approved);
  const doc = (collection, key) => db.collection(collection).doc(key);
  const account = uid => doc("accounts", uid);
  const profile = uid => doc("profiles", uid);
  const active = async (tx, uid) => {
    const data = (await tx.get(account(uid))).data();
    demand(data?.status === "active", "permission-denied");
    return data;
  };
  const otherUid = value => {
    const peer = id(value);
    demand(peer !== actor, "invalid-argument");
    return peer;
  };
  const pairRef = peer => doc("relationships", keyOf(...[actor, peer].sort()));
  const direction = (from, to) => keyOf(from, to);
  const deviceRef = (uid, epoch) => doc("devices", keyOf(uid, epoch));
  const reservationRef = doc("attestationReservations", actor);
  const currentDevice = async (tx, uid, data) => {
    demand(data.deviceEpoch > 0, "failed-precondition");
    const device = (await tx.get(deviceRef(uid, data.deviceEpoch))).data();
    demand(device?.active === true && device.uid === uid && device.epoch === data.deviceEpoch &&
      device.key && device.enc && device.fingerprint === bundleId(device.key, device.enc), "failed-precondition");
    if (hosted) demand(data.attestationRequired === true && device.attestation, "permission-denied");
    if (data.attestationRequired || device.attestation) {
      demand(hosted || localAttestationEnabled(process.env), "permission-denied");
      const trust = trusted((await tx.get(trustDocument())).data(), Date.now());
      const deadline = attestedUntil(device.attestation, trust, Date.now());
      demand(deadline > Date.now(), "permission-denied");
      return { ...device, attestationDeadline: deadline };
    }
    return device;
  };
  const transactional = work => db.runTransaction(async tx => {
    if (hosted) {
      const control = (await tx.get(doc("control", "connected"))).data();
      const member = (await tx.get(doc("pilotMembers", actor))).data();
      demand(control?.registration === true && control.trustApproval === hosted.approved.approval &&
        member?.active === true && Date.now() < hosted.deadline, "permission-denied");
    }
    // Admission is charged separately, but withdrawal must also win a transaction retry.
    if (cloudOp) {
      const [control, member] = await Promise.all([
        tx.get(doc("control", "connected")), tx.get(doc("pilotMembers", actor)),
      ]);
      demand(cloudControlAllows(cloudOp, control.data(), member.data()), "permission-denied");
      if (cloudOp === "deleteBegin") recent(token, Date.now());
    }
    const value = await work(tx);
    if (hosted) demand(Date.now() < hosted.deadline, "unavailable");
    return value;
  });
  const publicDevice = device => ({ epoch: device.epoch, key: device.key, enc: device.enc, fingerprint: device.fingerprint });
  const row = (uid, details, pair) => ({
    uid, name: details.name, username: details.username, state: visibleState(pair, actor), revision: pair?.revision ?? 0,
  });

  async function profileSave(body) {
    only(body, ["username", "name", "discoverable"]);
    demand(typeof body.discoverable === "boolean");
    const username = handle(body.username);
    const label = name(body.name);
    return transactional(async tx => {
      const [existing, current, reservation] = await Promise.all([
        tx.get(account(actor)), tx.get(profile(actor)), tx.get(doc("usernames", username)),
      ]);
      demand(!existing.exists || existing.data().status === "active", "permission-denied");
      demand(!reservation.exists || reservation.data().uid === actor, "already-exists");
      const priorName = current.data()?.username;
      if (priorName && priorName !== username) tx.delete(doc("usernames", priorName));
      if (!existing.exists) tx.create(account(actor), { status: "active", deviceEpoch: 0, reference: null, referenceGeneration: 0 });
      tx.set(profile(actor), { username, name: label, discoverable: body.discoverable });
      tx.set(doc("usernames", username), { uid: actor });
      return { username, name: label };
    });
  }

  async function find(body) {
    only(body, ["username"]);
    const username = handle(body.username);
    return transactional(async tx => {
      await active(tx, actor);
      const budget = doc("lookupBudgets", actor);
      const prior = (await tx.get(budget)).data();
      const minute = Math.floor(now / 60000);
      const count = prior?.minute === minute ? prior.count : 0;
      demand(count < 20, "resource-exhausted");
      const reservation = (await tx.get(doc("usernames", username))).data();
      let person = null;
      if (reservation && reservation.uid !== actor) {
        const peer = reservation.uid;
        const [details, pair, lifecycle] = await Promise.all([tx.get(profile(peer)), tx.get(pairRef(peer)), tx.get(account(peer))]);
        if (details.data()?.discoverable && lifecycle.data()?.status === "active" && !pair.data()?.blocks.length) {
          person = row(peer, details.data(), pair.data());
        }
      }
      tx.set(budget, { minute, count: count + 1, expiresAt: new Date(now + 120000) });
      return { person };
    });
  }

  async function list(body) {
    only(body, ["cursor"]);
    const cursor = body.cursor === undefined ? null : id(body.cursor);
    return transactional(async tx => {
      const own = (await tx.get(account(actor))).data();
      demand(own, "not-found");
      demand(own.status === "active", "permission-denied");
      const self = (await tx.get(profile(actor))).data();
      const query = db.collection("relationships").where("members", "array-contains", actor)
        .orderBy(FieldPath.documentId()).limit(PAGE);
      const page = await tx.get(cursor ? query.startAfter(cursor) : query);
      const people = await Promise.all(page.docs.map(async record => {
        const pair = record.data();
        if (["NONE", "UNAVAILABLE"].includes(visibleState(pair, actor))) return null;
        const peer = pair.members.find(uid => uid !== actor);
        if (visibleState(pair, actor) === "BLOCKED") return row(peer, { name: "Blocked account", username: "" }, pair);
        const [person, state] = await Promise.all([tx.get(profile(peer)), tx.get(account(peer))]);
        return person.exists && state.data()?.status === "active" ? row(peer, person.data(), pair) : null;
      }));
      return { profile: self, deviceEpoch: own.deviceEpoch, people: people.filter(Boolean),
        cursor: page.size === PAGE ? page.docs.at(-1).id : null };
    });
  }

  async function change(body) {
    only(body, ["peer", "action", "revision", "requestId"]);
    const peer = otherUid(body.peer);
    demand(ACTIONS.has(body.action) && Number.isSafeInteger(body.revision) && body.revision >= 0);
    uuid(body.requestId);
    return transactional(async tx => {
      await Promise.all([active(tx, actor), active(tx, peer)]);
      const pairDoc = pairRef(peer);
      const receipt = doc("relationshipOperations", keyOf(actor, body.requestId));
      const budget = doc("relationshipBudgets", actor);
      const [saved, current, prior] = await Promise.all([tx.get(receipt), tx.get(pairDoc), tx.get(budget)]);
      const input = keyOf(peer, body.action, body.revision);
      if (saved.exists) {
        demand(saved.data().input === input, "already-exists");
        return { applied: true };
      }
      const pair = current.data() ?? { state: "none", blocks: [], revision: 0 };
      demand(pair.revision === body.revision, "failed-precondition");
      const next = transition(pair, actor, body.action);
      const minute = Math.floor(now / 60000);
      const count = prior.data()?.minute === minute ? prior.data().count : 0;
      demand(count < 30, "resource-exhausted");
      tx.set(budget, { minute, count: count + 1, expiresAt: new Date(now + 120000) });
      tx.set(pairDoc, { ...next, members: [actor, peer].sort(), revision: pair.revision + 1 });
      tx.create(receipt, { members: [actor], input, expiresAt: new Date(now + 24 * 3600000) });
      return { applied: true };
    });
  }

  async function trust(body) {
    only(body, ["peer"]);
    const peer = otherUid(body.peer);
    return transactional(async tx => {
      const [own, theirs, pair] = await Promise.all([active(tx, actor), active(tx, peer), tx.get(pairRef(peer))]);
      demand(visibleState(pair.data(), actor) === "FRIEND", "permission-denied");
      const [ownDevice, peerDevice, pin, grant, reciprocal] = await Promise.all([
        currentDevice(tx, actor, own), currentDevice(tx, peer, theirs),
        tx.get(doc("pins", direction(actor, peer))), tx.get(doc("grants", direction(actor, peer))),
        tx.get(doc("pins", direction(peer, actor))),
      ]);
      const scope = { pair: pair.data().incarnation, revision: pair.data().revision,
        sender: ownDevice.epoch, recipient: peerDevice.epoch };
      const sameScope = entry => Object.entries(scope).every(([key, value]) => entry?.[key] === value);
      const reverse = reciprocal.data();
      return { self: publicDevice(ownDevice), peer: publicDevice(peerDevice), scope, reference: own.reference,
        approved: sameScope(pin.data()) && pin.data().fingerprint === peerDevice.fingerprint,
        peerApproved: reverse?.pair === scope.pair && reverse.revision === scope.revision &&
          reverse.sender === scope.recipient && reverse.recipient === scope.sender && reverse.fingerprint === ownDevice.fingerprint,
        keyChanged: pin.exists && (pin.data().recipient !== peerDevice.epoch || pin.data().fingerprint !== peerDevice.fingerprint),
        consent: sameScope(grant.data()) && currentConsent(grant.data(), actor, own.reference) };
    });
  }

  async function authorizedRelay(tx, peer, inbound, own) {
    const [theirs, pairDoc] = await Promise.all([active(tx, peer), tx.get(pairRef(peer))]);
    const pair = pairDoc.data();
    demand(visibleState(pair, actor) === "FRIEND", "permission-denied");
    const from = inbound ? peer : actor;
    const to = inbound ? actor : peer;
    const grantRef = doc("grants", direction(from, to));
    const [sender, recipient, grantDoc, forward, reverse] = await Promise.all([
      currentDevice(tx, from, inbound ? theirs : own), currentDevice(tx, to, inbound ? own : theirs),
      tx.get(grantRef), tx.get(doc("pins", direction(from, to))), tx.get(doc("pins", direction(to, from))),
    ]);
    const grant = grantDoc.data();
    const matches = (item, a, b) => item?.pair === pair.incarnation && item.revision === pair.revision &&
      item.sender === a.epoch && item.recipient === b.epoch;
    demand(currentConsent(grant, from, (inbound ? theirs : own).reference) && matches(grant, sender, recipient) &&
      matches(forward.data(), sender, recipient) && forward.data().fingerprint === recipient.fingerprint &&
      matches(reverse.data(), recipient, sender) && reverse.data().fingerprint === sender.fingerprint, "permission-denied");
    return { sender, recipient, grantRef, grant, ...relayScope(sender, recipient, pair, grant) };
  }

  async function relayStatus(body) {
    only(body, ["peer", "inbound"]);
    demand(typeof body.inbound === "boolean");
    const peer = otherUid(body.peer);
    await limitAttempt("relayStatusBudgets", 60);
    return transactional(async tx => {
      const state = await authorizedRelay(tx, peer, body.inbound, await active(tx, actor));
      // Status exposes only the grant binding, never ciphertext or an authorization lease.
      const delivery = (await tx.get(doc("deliveries", state.scope))).data();
      const stage = !delivery ? (state.grant.deliveryAllocated ? "expired" : "new")
        : delivery.expiresAt.toMillis() <= Date.now() ? "expired" : delivery.status;
      return { scope: state.scope, binding: state.binding, stage };
    });
  }

  async function limitAttempt(collection, limit) {
    await transactional(async tx => {
      await active(tx, actor);
      await useBudget(tx, collection, limit);
    });
  }

  async function useBudget(tx, collection, limit) {
    const budget = doc(collection, actor);
    const prior = (await tx.get(budget)).data();
    const minute = Math.floor(now / 60000);
    const count = prior?.minute === minute ? prior.count : 0;
    demand(count < limit, "resource-exhausted");
    tx.set(budget, { minute, count: count + 1, expiresAt: new Date(now + 120000) });
  }

  async function attestReserve(body) {
    only(body, ["replace"]);
    demand(typeof body.replace === "boolean");
    await limitAttempt("attestationBudgets", 8);
    const reservationId = randomUUID();
    const signingNonce = randomBytes(32).toString("hex");
    const agreementNonce = randomBytes(32).toString("hex");
    return transactional(async tx => {
      const at = Date.now();
      recent(token, at);
      const [own, prior, trust] = await Promise.all([
        active(tx, actor), tx.get(reservationRef), tx.get(trustDocument()),
      ]);
      demand(trusted(trust.data(), at), "unavailable");
      demand(body.replace === (own.deviceEpoch > 0) && Number.isSafeInteger(own.deviceEpoch + 1),
        "failed-precondition");
      // A lost or revoked key needs a separately reviewed recovery decision.
      if (hosted && body.replace) await currentDevice(tx, actor, own);
      demand(!prior.exists || prior.data().expiresAt.toMillis() <= at, "failed-precondition");
      const epoch = own.deviceEpoch + 1;
      const expires = at + 300000;
      tx.set(reservationRef, { reservationId, actor, epoch, signingNonce, agreementNonce, expiresAt: new Date(expires) });
      return { reservationId, epoch, signingNonce, agreementNonce, expires };
    });
  }

  function registrationAnswer(claim, answer) {
    return typeof answer === "string" && /^[A-Za-z0-9+/]{43}=$/.test(answer) &&
      Buffer.from(answer, "base64").toString("base64") === answer &&
      digest(Buffer.from(answer, "base64")) === claim.answerHash;
  }

  async function attestProve(body) {
    only(body, ["challengeId", "signature", "answer", "previousSignature", "signingChain", "agreementChain"]);
    const { signingChain, agreementChain, ...proof } = body;
    const signing = checkedChain(signingChain);
    const agreement = checkedChain(agreementChain);
    demand(typeof proof.signature === "string" && /^[A-Za-z0-9+/=]{80,104}$/.test(proof.signature));
    await limitAttempt("attestationBudgets", 8);
    const [challengeDoc, reservationDoc, trustDoc] = await Promise.all([
      doc("challenges", uuid(proof.challengeId)).get(), reservationRef.get(), trustDocument().get(),
    ]);
    const claim = challengeDoc.data(), reservation = reservationDoc.data();
    const at = Date.now();
    recent(token, at);
    demand(claim?.actor === actor && claim.operation === "register" && !claim.used &&
      claim.expiresAt.toMillis() > at && reservation?.actor === actor &&
      claim.input.reservationId === reservation.reservationId && reservation.epoch === claim.generation + 1 &&
      reservation.expiresAt.toMillis() > at, "permission-denied");
    demand(registrationAnswer(claim, proof.answer) && verify("sha256", Buffer.from(claim.payload),
      keyData(claim.signingKey).publicKey, Buffer.from(proof.signature, "base64")), "permission-denied");
    const trust = trusted(trustDoc.data(), at);
    demand(trust, "unavailable");
    const device = { uid: actor, epoch: reservation.epoch, signingId: keyData(claim.signingKey).fingerprint,
      encryptionId: digest(Buffer.from(claim.input.enc, "base64")) };
    const evidence = await (hosted?.verify ?? verifyAttestation)(device, reservation, trust, signing, agreement);
    return prove(proof, { evidence, challengeDoc, reservationDoc, trustDoc });
  }

  async function challenge(body) {
    const { operation } = body;
    const relay = relayOperations.has(operation);
    demand(relay || DEVICE_ACTIONS.has(operation));
    return transactional(async tx => {
      const own = await active(tx, actor);
      const generation = own.deviceEpoch;
      let signingKey;
      let input;
      if (operation === "register") {
        only(body, ["operation", "key", "enc", "replace", "reservationId"]);
        recent(token, now);
        demand(typeof body.replace === "boolean" && body.replace === (generation > 0), "failed-precondition");
        const signing = keyData(body.key).publicKey.export({ format: "jwk" });
        demand(typeof body.enc === "string" && /^[A-Za-z0-9+/]{87}=$/.test(body.enc));
        const point = Buffer.from(body.enc, "base64");
        demand(point.length === 65 && point[0] === 4 && point.toString("base64") === body.enc &&
          !(point.subarray(1, 33).toString("base64url") === signing.x && point.subarray(33).toString("base64url") === signing.y));
        const previous = generation && (hosted ? await currentDevice(tx, actor, own) :
          (await tx.get(deviceRef(actor, generation))).data());
        signingKey = body.key;
        input = { key: body.key, enc: body.enc, continuity: Boolean(previous?.active) };
        if (Object.hasOwn(body, "reservationId")) {
          demand(hosted || localAttestationEnabled(process.env), "permission-denied");
          if (hosted) demand(trusted((await tx.get(trustDocument())).data(), Date.now()), "unavailable");
          const reservation = (await tx.get(reservationRef)).data();
          demand(reservation?.actor === actor && reservation.reservationId === uuid(body.reservationId) &&
            reservation.epoch === generation + 1 && reservation.expiresAt.toMillis() > Date.now(), "failed-precondition");
          input.reservationId = reservation.reservationId;
        } else {
          demand(!own.attestationRequired, "permission-denied");
        }
      } else {
        signingKey = (await currentDevice(tx, actor, own)).key;
        if (relay) {
          input = relayClaim(operation, body, otherUid(body.peer));
        } else if (operation === "publish") {
          only(body, ["operation", "reference"]);
          input = { reference: body.reference === null ? null : uuid(body.reference), generation: own.referenceGeneration };
        } else {
          const allowed = ["operation", "peer", "fingerprint", "sender", "recipient", "pair", "revision"];
          if (operation === "grant") {
            // Never substitute a newer enrollment between review and challenge creation.
            allowed.push("reference");
            demand(uuid(body.reference) === own.reference, "failed-precondition");
          }
          only(body, allowed);
          const peer = otherUid(body.peer);
          demand(typeof body.fingerprint === "string" && /^[a-f0-9]{64}$/.test(body.fingerprint));
          const [their, pair] = await Promise.all([active(tx, peer), tx.get(pairRef(peer))]);
          const peerDevice = await currentDevice(tx, peer, their);
          demand(visibleState(pair.data(), actor) === "FRIEND" && body.fingerprint === peerDevice.fingerprint &&
            body.sender === generation && body.recipient === their.deviceEpoch &&
            body.pair === pair.data().incarnation && body.revision === pair.data().revision, "failed-precondition");
          const grant = (await tx.get(doc("grants", direction(actor, peer)))).data();
          input = { peer, fingerprint: body.fingerprint, recipient: body.recipient, pair: body.pair,
            revision: body.revision, reference: own.reference, grantGeneration: grant?.generation ?? 0 };
        }
      }
      const challengeId = randomUUID();
      const expiresAt = now + 120000;
      const claim = ["photo-mitra-device-v2", hosted?.project ?? DEMO, actor, operation, generation, input, challengeId, expiresAt];
      const payload = JSON.stringify(claim);
      await useBudget(tx, "deviceBudgets", 30);
      let possession;
      if (operation === "register") {
        try { possession = await issuePossession(input.enc, payload); }
        catch { throw new HttpsError("invalid-argument", "Unsupported encryption key."); }
      }
      tx.create(doc("challenges", challengeId), { actor, operation, generation, input, signingKey, payload,
        answerHash: possession?.answerHash ?? null, expiresAt: new Date(expiresAt), used: false });
      return { challengeId, payload, ...(possession && { box: possession.box }) };
    });
  }

  async function prove(body, attested = null) {
    only(body, ["challengeId", "signature", "answer", "previousSignature", "packet"]);
    const ref = doc("challenges", uuid(body.challengeId));
    demand(typeof body.signature === "string" && /^[A-Za-z0-9+/=]{80,104}$/.test(body.signature));
    await limitAttempt("proofBudgets", 60);
    return transactional(async tx => {
      const [own, challengeDoc] = await Promise.all([active(tx, actor), tx.get(ref)]);
      const claim = challengeDoc.data();
      demand(claim?.actor === actor && claim.expiresAt.toMillis() > Date.now(), "permission-denied");
      const signature = Buffer.from(body.signature, "base64");
      const proof = digest(signature);
      const { publicKey } = keyData(claim.signingKey);
      const [protocol, scope] = JSON.parse(claim.payload);
      demand(protocol === "photo-mitra-device-v2" && scope === (hosted?.project ?? DEMO), "failed-precondition");
      demand(verify("sha256", Buffer.from(claim.payload), publicKey, signature), "permission-denied");
      const relay = relayOperations.has(claim.operation);
      demand(!(claim.used && (relay || claim.operation === "register")), "permission-denied");
      demand((claim.operation === "relayUpload") === Object.hasOwn(body, "packet"));
      demand(own.deviceEpoch === claim.generation, "failed-precondition");
      if (claim.operation !== "register") {
        demand((await currentDevice(tx, actor, own)).key === claim.signingKey, "failed-precondition");
      }
      if (claim.used) {
        demand(claim.proof === proof, "permission-denied");
        return { applied: true };
      }
      const { operation, input } = claim;
      if (relay) {
        const inbound = operation !== "relayPrepare" && operation !== "relayUpload";
        const state = await authorizedRelay(tx, input.peer, inbound, own);
        const result = await executeRelay({ tx, doc, operation, input, state, packet: body.packet });
        tx.update(ref, { used: true, proof });
        return result;
      }
      if (operation === "register") {
        recent(token, Date.now());
        demand(registrationAnswer(claim, body.answer), "permission-denied");
        demand(Boolean(input.reservationId) === Boolean(attested) && (!own.attestationRequired || attested),
          "permission-denied");
        if (attested) {
          const [reservation, trust] = await Promise.all([tx.get(reservationRef), tx.get(trustDocument())]);
          const at = Date.now();
          demand(challengeDoc.updateTime.isEqual(attested.challengeDoc.updateTime) &&
            reservation.updateTime?.isEqual(attested.reservationDoc.updateTime) &&
            trust.updateTime?.isEqual(attested.trustDoc.updateTime) &&
            reservation.data().expiresAt.toMillis() > at &&
            attestedUntil(attested.evidence, trusted(trust.data(), at), at) > at, "permission-denied");
        }
        const fingerprint = bundleId(input.key, input.enc);
        if (own.deviceEpoch > 0) {
          const prior = await tx.get(deviceRef(actor, own.deviceEpoch));
          if (hosted) await currentDevice(tx, actor, own);
          demand(prior.exists && prior.data().key !== input.key && prior.data().enc !== input.enc, "failed-precondition");
          demand(prior.data().active === input.continuity, "failed-precondition");
          if (prior.data().active) {
            demand(typeof body.previousSignature === "string" && body.previousSignature.length <= 104 &&
              verify("sha256", Buffer.from(claim.payload), keyData(prior.data().key).publicKey,
                Buffer.from(body.previousSignature, "base64")), "permission-denied");
            tx.update(prior.ref, { active: false });
          }
        }
        const epoch = own.deviceEpoch + 1;
        tx.create(deviceRef(actor, epoch), { uid: actor, epoch, key: input.key, enc: input.enc, fingerprint, active: true,
          ...(attested && { attestation: attested.evidence }) });
        tx.update(account(actor), { deviceEpoch: epoch, reference: null, referenceGeneration: own.referenceGeneration + 1,
          ...(attested && { attestationRequired: true }) });
        if (attested) tx.delete(reservationRef);
      } else if (operation === "publish") {
        demand(own.referenceGeneration === input.generation, "failed-precondition");
        // A withdrawn or superseded revision can never be reactivated.
        const revision = input.reference && doc("referenceRevisions", keyOf(actor, input.reference));
        if (revision) demand(!(await tx.get(revision)).exists, "failed-precondition");
        if (revision) tx.create(revision, { members: [actor] });
        tx.update(account(actor), { reference: input.reference, referenceGeneration: input.generation + 1 });
      } else {
        const peer = input.peer;
        const [their, pair, pin] = await Promise.all([active(tx, peer), tx.get(pairRef(peer)),
          tx.get(doc("pins", direction(actor, peer)))]);
        const peerDevice = await currentDevice(tx, peer, their);
        const scope = { pair: input.pair, revision: input.revision, sender: own.deviceEpoch, recipient: input.recipient };
        demand(visibleState(pair.data(), actor) === "FRIEND" && pair.data().incarnation === input.pair &&
          pair.data().revision === input.revision && their.deviceEpoch === input.recipient &&
          peerDevice.fingerprint === input.fingerprint, "failed-precondition");
        const members = [actor, peer].sort();
        if (operation === "approve") {
          tx.set(pin.ref, { ...scope, members, fingerprint: input.fingerprint });
        } else {
          const grant = doc("grants", direction(actor, peer));
          const existing = (await tx.get(grant)).data();
          demand((existing?.generation ?? 0) === input.grantGeneration, "failed-precondition");
          if (operation === "grant") {
            demand(own.reference && own.reference === input.reference &&
              Object.entries(scope).every(([key, value]) => pin.data()?.[key] === value) &&
              pin.data().fingerprint === input.fingerprint, "failed-precondition");
          }
          tx.set(grant, { ...scope, members, owner: actor, reference: input.reference, active: operation === "grant",
            id: randomUUID(), generation: (existing?.generation ?? 0) + 1, notice: CONSENT });
        }
      }
      tx.update(ref, { used: true, proof });
      return { applied: true };
    });
  }

  async function deviceRevoke(body) {
    only(body, ["epoch"]);
    demand(Number.isSafeInteger(body.epoch) && body.epoch > 0);
    recent(token, now);
    return transactional(async tx => {
      const own = await active(tx, actor);
      demand(own.deviceEpoch === body.epoch, "failed-precondition");
      const current = await tx.get(deviceRef(actor, body.epoch));
      demand(current.exists, "failed-precondition");
      if (current.data().active) {
        tx.update(current.ref, { active: false });
        tx.delete(reservationRef);
        tx.update(account(actor), { reference: null, referenceGeneration: own.referenceGeneration + 1 });
      }
      return { applied: true };
    });
  }

  async function deleteBegin(body) {
    only(body, []);
    recent(token, now);
    return transactional(async tx => {
      const existing = (await tx.get(account(actor))).data();
      if (existing?.status === "deleted") {
        const task = (await tx.get(doc("deletions", actor))).data();
        return { phase: task?.phase === "complete" ? "complete" : "pending" };
      }
      if (existing?.status === "deleting") return { phase: "pending" };
      const device = existing?.deviceEpoch > 0 ? await tx.get(deviceRef(actor, existing.deviceEpoch)) : null;
      if (device?.exists) tx.update(device.ref, { active: false });
      if (existing) tx.update(account(actor), { status: "deleting", reference: null });
      else tx.create(account(actor), { status: "deleting", deviceEpoch: 0, reference: null, referenceGeneration: 0 });
      tx.set(doc("deletions", actor), { phase: "pending", requestedAt: new Date(now), nextAttempt: new Date(now) });
      return { phase: "pending" };
    });
  }

  async function deleteStep(body) {
    only(body, []);
    return advanceDeletion(db, auth, actor);
  }

  return { profileSave, find, list, change, trust, challenge, prove, attestReserve, attestProve, deviceRevoke, deleteBegin,
    deleteStep, relayStatus };
}


// Only the private Cloud Run process composes this handler. No Firebase trigger.
export async function registerHosted(db, live, request, hosted) {
  const { op, body } = validatedCall(request, request.data?.op === "attestProve" ? 92000 : 4096);
  demand(registrationRequest(op, body), "permission-denied");
  recent(live, Date.now());
  return gateway(db, null, id(live.uid), live, Date.now(), hosted)[op](body);
}

function validatedCall(request, limit) {
  only(request.data, ["op", "body"]);
  const { op, body } = request.data;
  demand(typeof op === "string" && /^[a-zA-Z]{1,24}$/.test(op));
  demand((request.rawRequest.rawBody?.length ?? 0) <= limit + 512 &&
    Buffer.byteLength(JSON.stringify(request.data), "utf8") <= limit);
  only(body, Object.keys(body ?? {}));
  return { op, body };
}

export const friendNetwork = onCall({ region: REGION, maxInstances: 4 }, async request => {
  demand(localRuntime(process.env), "unavailable");
  demand(request.auth && request.auth.token.aud === DEMO, "unauthenticated");
  demand(request.auth.token.email_verified === true || request.auth.token.firebase?.sign_in_provider === "phone", "permission-denied");
  const requested = request.data?.op;
  const { op, body } = validatedCall(request, requested === "attestProve" ? 92000 : requested === "prove" ? 12288 : 4096);
  const { db, auth } = services(DEMO);
  let token = request.auth.token;
  if (op === "attestReserve" || op === "attestProve" || (op === "challenge" && Object.hasOwn(body, "reservationId"))) {
    demand(localAttestationEnabled(process.env), "unavailable");
    token = await verifiedCloudCaller(DEMO, request.auth, request.rawRequest.get("Authorization"),
      (raw, revoked) => auth.verifyIdToken(raw, revoked));
    demand(token, "unauthenticated");
    recent(token, Date.now());
  }
  const endpoints = gateway(db, auth, id(request.auth.uid), token, Date.now());
  demand(Object.hasOwn(endpoints, op), "invalid-argument");
  return endpoints[op](body);
});

async function chargeCloudAttempt(db, uid, op, now, registration = false) {
  const minute = Math.floor(now / 60_000);
  const day = Math.floor(now / 86_400_000);
  const budget = db.collection("cloudBudgets").doc(uid);
  await db.runTransaction(async tx => {
    const [control, member, previous] = await Promise.all([
      tx.get(db.collection("control").doc("connected")), tx.get(db.collection("pilotMembers").doc(uid)), tx.get(budget),
    ]);
    demand(registration ? control.data()?.registration === true && member.data()?.active === true :
      cloudControlAllows(op, control.data(), member.data()), "permission-denied");
    const prior = previous.data();
    const perMinute = prior?.minute === minute ? prior.perMinute : 0;
    const perDay = prior?.day === day ? prior.perDay : 0;
    const lookups = prior?.day === day ? prior.lookups ?? 0 : 0;
    const profileWrites = prior?.day === day ? prior.profileWrites ?? 0 : 0;
    demand(perMinute < 12 && perDay < 120 && (op !== "find" || lookups < 24) &&
      (op !== "profileSave" || profileWrites < 5), "resource-exhausted");
    tx.set(budget, { minute, day, perMinute: perMinute + 1, perDay: perDay + 1,
      lookups: lookups + Number(op === "find"), profileWrites: profileWrites + Number(op === "profileSave"),
      expiresAt: new Date((day + 2) * 86_400_000) });
  });
}

export const friendNetworkHttps = onCall({
  region: REGION, serviceAccount: callerIdentity, enforceAppCheck: true, cors: false,
  minInstances: 0, maxInstances: 2, concurrency: 8, cpu: 1, memory: "512MiB", timeoutSeconds: 30,
}, async request => {
  const runtime = cloudRuntime(process.env);
  const target = registrationTarget(runtime, process.env, request.app?.appId);
  const { op, body } = validatedCall(request, target && request.data?.op === "attestProve" ? 92000 : 4096);
  const registration = Boolean(target && registrationRequest(op, body));
  demand(registration || cloudAllows(runtime, op, request.app?.appId), "permission-denied");
  const { db, auth } = services(runtime.project);
  const live = await verifiedCloudCaller(runtime.project, request.auth, request.rawRequest.get("Authorization"),
    (token, revoked) => auth.verifyIdToken(token, revoked));
  demand(live, "unauthenticated");
  return applyCloudRequest(db, live, op, body, registration ? target : null, request.rawRequest);
});

// Internal transaction boundary. Only the callable authenticates and dispatches cloud operations.
export async function applyCloudRequest(db, live, op, body, target, rawRequest) {
  const registration = Boolean(target);
  demand(registration ? registrationRequest(op, body) : isMetadataOperation(op), "permission-denied");
  const uid = id(live.uid);
  const now = Date.now();
  if (registration || op === "deleteBegin") recent(live, now);
  await chargeCloudAttempt(db, uid, op, now, registration);
  if (registration) {
    const result = await forwardRegistration(target, { op, body }, rawRequest.get("Authorization"),
      rawRequest.get("X-Firebase-AppCheck")).catch(() => ({ error: "unavailable" }));
    if (result.error) throw new HttpsError(result.error, "Registration unavailable.");
    return result.value;
  }
  return gateway(db, null, uid, live, now, null, op)[op](body);
}

export const trustedMaintenance = onRequest({
  region: REGION, serviceAccount: maintenanceIdentity, invoker: "private", cors: false,
  minInstances: 0, maxInstances: 1, concurrency: 1, cpu: 1, memory: "512MiB", timeoutSeconds: 120,
}, async (request, response) => {
  // Cloud Run IAM authenticates the scheduler service identity, independent of Firebase client tokens.
  const runtime = cloudRuntime(process.env);
  if (request.method !== "POST" || !runtime?.maintenance) { response.sendStatus(404); return; }
  try {
    const { db, auth } = services(runtime.project);
    const outcome = await maintain(db, auth);
    console.info("Maintenance pass", { inspected: outcome.inspected, deferred: outcome.deferred });
    response.sendStatus(204);
  } catch {
    console.warn("Maintenance pass incomplete.");
    response.sendStatus(503);
  }
});
