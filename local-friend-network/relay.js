import { createHash, createPublicKey, randomUUID, verify } from "node:crypto";
import { HttpsError } from "firebase-functions/v2/https";

export const relayOperations = new Set(["relayPrepare", "relayUpload", "relayFetch", "relayAck", "relayLease", "relayPreflight"]);
const day = 86400;
const model = "synthetic-relay-v1";
const hash = bytes => createHash("sha256").update(bytes).digest("hex");
const hex = value => typeof value === "string" && /^[0-9a-f]{64}$/.test(value);
const uuid = value => typeof value === "string" && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(value);
const demand = (valid, code = "failed-precondition") => {
  if (!valid) throw new HttpsError(code, "Relay unavailable.");
};

export function relayClaim(operation, body, peer) {
  const allowed = ["operation", "peer", "scope"];
  if (operation === "relayUpload" || operation === "relayAck") allowed.push("digest", "message");
  if (operation === "relayLease" || operation === "relayPreflight") allowed.push("message");
  demand(Object.keys(body).length === allowed.length && allowed.every(k => Object.hasOwn(body, k)), "invalid-argument");
  demand(hex(body.scope), "invalid-argument");
  if (allowed.includes("message")) demand(uuid(body.message), "invalid-argument");
  if (allowed.includes("digest")) demand(hex(body.digest), "invalid-argument");
  return { peer, scope: body.scope, ...(body.message && { message: body.message }), ...(body.digest && { digest: body.digest }) };
}

// Fixed canonical CBOR subset matching ReferenceEnvelope; parser only reads bounded byte strings.
function head(major, n) {
  if (n < 24) return Buffer.from([major * 32 + n]);
  if (n <= 255) return Buffer.from([major * 32 + 24, n]);
  if (n <= 65535) return Buffer.from([major * 32 + 25, n >> 8, n]);
  const out = Buffer.alloc(n <= 0xffffffff ? 5 : 9);
  out[0] = major * 32 + (out.length === 5 ? 26 : 27);
  if (out.length === 5) out.writeUInt32BE(n, 1);
  else out.writeBigUInt64BE(BigInt(n), 1);
  return out;
}
export function cbor(value) {
  if (Buffer.isBuffer(value)) return Buffer.concat([head(2, value.length), value]);
  if (Array.isArray(value)) return Buffer.concat([head(4, value.length), ...value.map(cbor)]);
  if (typeof value === "number") return head(0, value);
  const bytes = Buffer.from(value);
  return Buffer.concat([head(3, bytes.length), bytes]);
}
function reader(bytes) {
  let offset = 0;
  const next = () => { demand(offset < bytes.length, "invalid-argument"); return bytes[offset++]; };
  return {
    exact(tag) { demand(next() === tag, "invalid-argument"); },
    blob() {
      const tag = next();
      demand(tag >= 0x40 && tag <= 0x59, "invalid-argument");
      let n = tag - 0x40;
      if (tag === 0x58) { n = next(); demand(n >= 24, "invalid-argument"); }
      if (tag === 0x59) { n = next() * 256 + next(); demand(n >= 256, "invalid-argument"); }
      demand(offset + n <= bytes.length, "invalid-argument");
      return bytes.subarray(offset, offset += n);
    },
    end() { demand(offset === bytes.length, "invalid-argument"); },
  };
}
function packetBytes(base64) {
  demand(typeof base64 === "string" && base64.length <= 10924, "invalid-argument");
  const bytes = Buffer.from(base64, "base64");
  demand(bytes.length > 0 && bytes.length <= 8192 && bytes.toString("base64") === base64, "invalid-argument");
  return bytes;
}
function validatePacket(wire, header, signingKey) {
  const frame = reader(wire);
  const protectedBytes = Buffer.from([0xa1, 1, 0x26]);
  frame.exact(0x84);
  demand(frame.blob().equals(protectedBytes), "invalid-argument");
  frame.exact(0xa0);
  const signed = frame.blob();
  const signature = frame.blob();
  frame.end();
  const body = reader(signed);
  body.exact(0x83);
  demand(body.blob().equals(cbor(header)), "invalid-argument");
  const enc = body.blob(), ciphertext = body.blob();
  body.end();
  demand(enc.length === 65 && enc[0] === 4 && ciphertext.length >= 17 && ciphertext.length <= 6160, "invalid-argument");
  const key = createPublicKey({ key: Buffer.from(signingKey, "base64"), format: "der", type: "spki" });
  demand(signature.length === 64 && verify("sha256", cbor(["Signature1", protectedBytes, Buffer.alloc(0), signed]),
    { key, dsaEncoding: "ieee-p1363" }, signature), "permission-denied");
}
const tuple = d => [d.uid, d.epoch, hash(Buffer.from(d.key, "base64")), hash(Buffer.from(d.enc, "base64"))];

export function relayScope(sender, recipient, pair, grant) {
  const binding = [tuple(sender), tuple(recipient), pair.incarnation, pair.revision, grant.id, grant.generation, grant.reference];
  return { binding, scope: hash(JSON.stringify(binding)) };
}

export async function executeRelay({ tx, doc, operation, input, state, packet }) {
  const { binding, scope, sender, recipient, grantRef, grant } = state;
  demand(input.scope === scope);
  const ref = doc("deliveries", scope);
  const blob = doc("relay", scope);
  const row = (await tx.get(ref)).data();
  const nowMs = Date.now();
  const now = Math.floor(nowMs / 1000);
  if (operation === "relayPrepare" && !row) {
    demand(!grant.deliveryAllocated);
    const message = randomUUID();
    const header = ["photo-mitra.reference", 1, ...binding, model, message, now, now + 7 * day];
    tx.update(grantRef, { deliveryAllocated: true });
    tx.create(ref, { encodedHeader: JSON.stringify(header), status: "prepared", members: [sender.uid, recipient.uid],
      expiresAt: new Date((now + 7 * day) * 1000) });
    return { header };
  }
  demand(row && row.expiresAt.toMillis() > Date.now());
  const header = JSON.parse(row.encodedHeader);
  const message = header[10];
  if (input.message) demand(message === input.message);
  switch (operation) {
    case "relayPrepare": return { header: header };
    case "relayUpload": {
      const bytes = packetBytes(packet);
      demand(hash(bytes) === input.digest, "invalid-argument");
      if (row.status !== "prepared") {
        demand(row.digest === input.digest);
        return { stored: true };
      }
      validatePacket(bytes, header, sender.key);
      tx.create(blob, { bytes, members: row.members, expiresAt: row.expiresAt });
      tx.update(ref, { digest: input.digest, status: "queued" });
      return { stored: true };
    }
    case "relayFetch": {
      if (row.status === "acknowledged") return { acknowledged: true, header: header };
      demand(row.status === "queued");
      const data = (await tx.get(blob)).data();
      demand(data && data.expiresAt.toMillis() > Date.now());
      return { header: header, packet: data.bytes.toString("base64"), digest: row.digest, serverTime: now };
    }
    case "relayAck":
      demand((row.status === "queued" || row.status === "acknowledged") && row.digest === input.digest);
      if (row.status === "queued") {
        tx.update(ref, { status: "acknowledged" });
        tx.delete(blob);
      }
      return { acknowledged: true };
    case "relayLease":
    case "relayPreflight": {
      const expires = Math.min(nowMs + day * 1000, row.expiresAt.toMillis(), header[12] * 1000,
        sender.attestationDeadline ?? Infinity, recipient.attestationDeadline ?? Infinity);
      demand(row.status === "acknowledged" && expires > nowMs);
      return { scope, message, serverTime: nowMs, expires };
    }
    default: throw new HttpsError("invalid-argument", "Relay unavailable.");
  }
}
