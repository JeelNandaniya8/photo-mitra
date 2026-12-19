import { createHash, X509Certificate } from "node:crypto";
import { localRuntime } from "./runtime-policy.js";

const MAX_STATUS = 1024 * 1024;
const MAX_AGE = 6 * 60 * 60 * 1000;
export const hexDigest = value => typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
export const serialNumber = value => typeof value === "string" && /^[1-9a-f][0-9a-f]{0,39}$/.test(value);
const hash = bytes => createHash("sha256").update(bytes).digest("hex");
const policyFingerprint = policy => hash(JSON.stringify(Object.entries(policy).sort(([a], [b]) => a.localeCompare(b))));
const plain = value => value && Object.getPrototypeOf(value) === Object.prototype;
const check = valid => { if (!valid) throw new Error("Attestation trust unavailable."); };

export function trustRef(db) { return db.collection("control").doc("localAttestation"); }

export function certificateBytes(value) {
  check(typeof value === "string" && value.length <= 10924);
  const bytes = Buffer.from(value, "base64");
  check(bytes.length > 0 && bytes.length <= 8192 && bytes.toString("base64") === value);
  return bytes;
}

export function parseStatus(json) {
  check(typeof json === "string" && Buffer.byteLength(json) <= MAX_STATUS);
  const data = JSON.parse(json);
  check(plain(data) && plain(data.entries) && Object.keys(data).length === 1);
  const entries = Object.entries(data.entries);
  check(entries.length <= 8192 && entries.every(([serial, row]) => serialNumber(serial) &&
    plain(row) && ["REVOKED", "SUSPENDED"].includes(row.status) &&
    Object.entries(row).every(([key, value]) => ["status", "reason", "comment", "expires"].includes(key) &&
      typeof value === "string" && value.length <= 1024) &&
    (!Object.hasOwn(row, "expires") || /^\d{4}-\d{2}-\d{2}$/.test(row.expires)) &&
    (!Object.hasOwn(row, "reason") || ["UNSPECIFIED", "KEY_COMPROMISE", "CA_COMPROMISE", "SUPERSEDED", "SOFTWARE_FLAW"].includes(row.reason))));
  return entries.map(([serial]) => serial).sort();
}

export async function readAndroidStatus() {
  const response = await fetch("https://android.googleapis.com/attestation/status", {
    redirect: "error", signal: AbortSignal.timeout(5000), cache: "no-store",
  });
  const maxAge = /(?:^|,)\s*max-age=(\d+)\s*(?:,|$)/i.exec(response.headers.get("cache-control") ?? "");
  check(response.status === 200 && response.body && maxAge &&
    !/no-store|no-cache/i.test(response.headers.get("cache-control")) &&
    (response.headers.get("cache-control").match(/max-age=/gi) ?? []).length === 1);
  const ageHeader = response.headers.get("age") ?? "0";
  check(/^\d+$/.test(ageHeader));
  const age = Number(ageHeader);
  const maxAgeMs = 1000 * (Number(maxAge[1]) - age);
  check(Number.isSafeInteger(age) && age >= 0 && Number.isSafeInteger(maxAgeMs) && maxAgeMs > 0);
  const reader = response.body.getReader();
  let bytes = 0;
  const chunks = [];
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      bytes += value.length;
      check(bytes <= MAX_STATUS);
      chunks.push(value);
    }
    return { json: Buffer.concat(chunks).toString("utf8"), maxAgeMs };
  } finally { await reader.cancel().catch(() => {}); }
}

export function approvedConfig(config, environment = "synthetic") {
  check(["staging", "production", "synthetic"].includes(environment) && config?.environment === environment && Array.isArray(config.roots) && config.roots.length >= 1 &&
    config.roots.length <= 4);
  const roots = config.roots.map(({ der, fingerprint }) => {
    const bytes = certificateBytes(der);
    const cert = new X509Certificate(bytes);
    check(cert.ca && cert.raw.equals(bytes) && fingerprint === hash(bytes));
    return { der, fingerprint };
  });
  check(new Set(roots.map(root => root.fingerprint)).size === roots.length);
  const p = config.policy;
  check(typeof p?.packageName === "string" && /^[a-zA-Z0-9_.]{1,200}$/.test(p.packageName) &&
    Array.isArray(p.signingDigests) && p.signingDigests.length >= 1 && p.signingDigests.length <= 8 &&
    p.signingDigests.every(hexDigest) && new Set(p.signingDigests).size === p.signingDigests.length &&
    [p.appVersion, p.osVersion, p.osPatch, p.vendorPatch, p.bootPatch].every(n => Number.isSafeInteger(n) && n > 0));
  const policy = { packageName: p.packageName, signingDigests: [...p.signingDigests].sort(),
    appVersion: p.appVersion, osVersion: p.osVersion, osPatch: p.osPatch, vendorPatch: p.vendorPatch, bootPatch: p.bootPatch };
  return { environment, roots, policy, policyId: policyFingerprint(policy) };
}

/** Called by an operator or trusted maintenance process. No client or hosted writer is exposed. */
export async function refreshLocalTrust(db, config, readStatus, env = process.env) {
  check(localRuntime(env) && typeof readStatus === "function");
  return publishTrust(db, trustRef(db), () => approvedConfig(config), readStatus);
}

export async function publishTrust(db, ref, approve, readStatus, existingOnly = false, deadline = Infinity) {
  const startedAt = Date.now();
  // Reserve the refresh before network I/O so a failed or interrupted refresh cannot replace a newer one.
  await db.runTransaction(async tx => {
    const previous = (await tx.get(ref)).data();
    check(!previous || startedAt > previous.attemptedAt);
    if (existingOnly) tx.update(ref, { attemptedAt: startedAt, blocked: true });
    else tx.set(ref, { attemptedAt: startedAt, blocked: true }, { merge: true });
  });
  const configured = approve();
  const { json, maxAgeMs } = await readStatus();
  const denied = parseStatus(json);
  check(Number.isSafeInteger(maxAgeMs) && maxAgeMs > 0);
  const fetchedAt = Date.now();
  const freshUntil = startedAt + Math.min(maxAgeMs, MAX_AGE);
  check(fetchedAt >= startedAt && fetchedAt < freshUntil);
  await db.runTransaction(async tx => {
    check((await tx.get(ref)).data()?.attemptedAt === startedAt && Date.now() < Math.min(deadline, freshUntil));
    const snapshot = { ...configured, attemptedAt: startedAt, blocked: false, denied, fetchedAt, freshUntil };
    if (existingOnly) tx.update(ref, snapshot);
    else tx.set(ref, snapshot);
  });
}

export function currentTrust(data, now, approved = null) {
  if (approved && (data?.policyId !== approved.policyId || data?.approval !== approved.approval ||
      !Array.isArray(data?.roots) || data.roots.length !== approved.roots.length ||
      data.roots.some((r, i) => r?.fingerprint !== approved.roots[i].fingerprint))) return null;
  if (data?.environment !== (approved?.environment ?? "synthetic") || data.blocked !== false ||
      !Number.isSafeInteger(data.fetchedAt) || !Number.isSafeInteger(data.freshUntil) ||
      data.fetchedAt > now || data.freshUntil <= now || data.freshUntil - data.fetchedAt > MAX_AGE ||
      !hexDigest(data.policyId) || !plain(data.policy) || policyFingerprint(data.policy) !== data.policyId ||
      !Array.isArray(data.denied) || data.denied.length > 8192 || !data.denied.every(serialNumber) ||
      !Array.isArray(data.roots) || data.roots.length < 1 || data.roots.length > 4) return null;
  try {
    return data.roots.every(root => root && root.fingerprint === hash(certificateBytes(root.der))) ? data : null;
  } catch { return null; }
}

export function attestedUntil(evidence, trust, now) {
  if (!trust || evidence?.environment !== trust.environment || evidence.approval !== trust.approval || evidence.policyId !== trust.policyId ||
      !Number.isSafeInteger(evidence.validUntil) || evidence.validUntil <= now ||
      !Array.isArray(evidence.rootIds) || !evidence.rootIds.length || !Array.isArray(evidence.serials) ||
      !evidence.serials.length || evidence.rootIds.some(id => !trust.roots.some(root => root.fingerprint === id)))
    return 0;
  const denied = new Set(trust.denied);
  return evidence.serials.some(serial => denied.has(serial)) ? 0 : Math.min(evidence.validUntil, trust.freshUntil);
}
