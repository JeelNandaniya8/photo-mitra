import { createHash, X509Certificate } from "node:crypto";
import { readFileSync } from "node:fs";
import { createServer } from "node:http";
import { pathToFileURL } from "node:url";
import { initializeApp } from "firebase-admin/app";
import { getAppCheck } from "firebase-admin/app-check";
import { getAuth } from "firebase-admin/auth";
import { getFirestore } from "firebase-admin/firestore";
import { cloudRuntime, verifiedCloudCaller } from "./runtime-policy.js";
import { approvedConfig, hexDigest, publishTrust, readAndroidStatus } from "./attestation-trust.js";
import { verifyHosted } from "./attestation-verifier.js";
import { registerHosted } from "./index.js";

const requireSafe = ok => { if (!ok) throw new Error("Unavailable"); };
export const roles = { "pm-registration": "pm-register", "pm-trust-refresh": "pm-refresh" };

export function runtime(env, identity) {
  const cloud = cloudRuntime(env);
  requireSafe(cloud?.appId && Object.hasOwn(roles, env.K_SERVICE) && env.K_REVISION &&
    identity === roles[env.K_SERVICE] + "@" + cloud.project + ".iam.gserviceaccount.com" &&
    env.PM_PRIVATE_ENABLED === "true" && hexDigest(env.PM_TRUST_SHA256) &&
    !Object.keys(env).some(k => /EMULATOR|^PM_LOCAL_|^FIREBASE_DEBUG|^FIREBASE_AUTH_HOST|^FIRESTORE_HOST/.test(k)));
  return { project: cloud.project, appId: cloud.appId, approval: env.PM_TRUST_SHA256,
    stage: env.PM_ENVIRONMENT, refresh: env.K_SERVICE === "pm-trust-refresh" };
}

// Approval of a hosted production root needs a separate, reviewed code change.
// An environment variable or a relabelled fictional policy cannot authorize it.
const productionPins = new Set();

export function approval(config, bytes) {
  requireSafe(bytes.length <= 65536 && createHash("sha256").update(bytes).digest("hex") === config.approval);
  const data = JSON.parse(bytes);
  const pkg = "org.jeelunbound.photofriends" + (config.stage === "staging" ? ".staging" : "");
  requireSafe(data.project === config.project && data.appId === config.appId &&
    data.policy?.packageName === pkg && data.policy.osVersion >= 120000 &&
    data.policy.signingDigests?.length === 1 && data.reviewed === true);
  const approved = approvedConfig(data, config.stage);
  for (const root of approved.roots) {
    if (config.stage === "production") requireSafe(productionPins.has(root.fingerprint));
    const cert = new X509Certificate(Buffer.from(root.der, "base64"));
    requireSafe(cert.checkIssued(cert) && cert.verify(cert.publicKey) &&
      Date.parse(cert.validFrom) <= Date.now() && Date.now() < Date.parse(cert.validTo));
  }
  return { ...approved, approval: config.approval };
}

function deny() { throw Object.assign(new Error("Denied"), { code: "permission-denied" }); }

export async function caller(config, headers, auth, check) {
  const raw = headers.authorization?.match(/^Bearer ([A-Za-z0-9_.-]+)$/)?.[1];
  const proof = headers["x-firebase-appcheck"];
  if (!raw || !proof || (await check.verifyToken(proof).catch(deny)).appId !== config.appId) deny();
  const token = await auth.verifyIdToken(raw, true).catch(deny);
  const live = await verifiedCloudCaller(config.project, { uid: token.uid, token }, headers.authorization,
    async () => token);
  if (!live) deny();
  return live;
}

export async function handle(config, request, services) {
  const deadline = Date.now() + 20000;
  requireSafe(request.method === "POST" && request.url === "/" && !request.headers["content-encoding"]);
  let size = 0;
  const chunks = [];
  for await (const chunk of request) {
    size += chunk.length;
    requireSafe(size <= (config.refresh ? 0 : 92512));
    chunks.push(chunk);
  }
  const { db, readPolicy } = services;
  if (config.refresh) {
    requireSafe(Date.now() < deadline);
    await publishTrust(db, db.collection("control").doc("hostedAttestation"),
      () => approval(config, readPolicy()), readAndroidStatus, true, deadline);
    return;
  }
  requireSafe(request.headers["content-type"] === "application/json");
  const live = await caller(config, request.headers, services.auth, services.check);
  const rawBody = Buffer.concat(chunks);
  return registerHosted(db, live, { data: JSON.parse(rawBody), rawRequest: { rawBody } },
    { project: config.project, approved: approval(config, readPolicy()), verify: verifyHosted, deadline });
}

export function listen(handler, port, host) {
  const server = createServer({ requestTimeout: 10000, headersTimeout: 5000, maxHeaderSize: 16384,
    connectionsCheckingInterval: 1000 }, (req, res) => {
    if (req.method === "GET" && req.url === "/healthz") return res.writeHead(204).end();
    return handler(req, res);
  });
  server.maxConnections = 8;
  const stop = () => {
    const timer = setTimeout(() => { server.closeAllConnections(); process.exit(1); }, 8500);
    timer.unref();
    server.close(() => { clearTimeout(timer); process.exit(0); });
  };
  process.once("SIGTERM", stop);
  process.once("SIGINT", stop);
  return server.listen(port, host);
}

async function start() {
  const port = Number(process.env.PORT || 8080);
  const host = "0.0.0.0";
  if (process.env.PM_PRIVATE_ENABLED === "false") {
    listen((_, res) => res.writeHead(404).end(), port, host);
    return;
  }
  requireSafe(process.env.PM_PRIVATE_ENABLED === "true");
  // Cloud Run verifies the caller's ID token via per-service IAM. Check our own runtime identity separately.
  const result = await fetch("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/email",
    { headers: { "Metadata-Flavor": "Google" }, redirect: "error", signal: AbortSignal.timeout(2500) });
  requireSafe(result.ok && result.headers.get("Metadata-Flavor") === "Google");
  const config = runtime(process.env, (await result.text()).trim());
  const app = initializeApp({ projectId: config.project });
  const services = { db: getFirestore(app), readPolicy: () => readFileSync("/etc/pm/policy.json"),
    ...(!config.refresh && { auth: getAuth(app), check: getAppCheck(app) }) };
  approval(config, services.readPolicy());
  listen(async (req, res) => {
    const started = Date.now();
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("Content-Type", "application/json");
    try {
      const value = await handle(config, req, services);
      res.writeHead(config.refresh ? 204 : 200).end(JSON.stringify(value));
    } catch (error) {
      const denied = ["permission-denied", "invalid-argument", "failed-precondition"].includes(error?.code);
      res.writeHead(config.refresh ? 503 : denied ? 403 : error?.code === "resource-exhausted" ? 429 : 503).end();
    }
    console.log(JSON.stringify({ event: config.refresh ? "trust_refresh" : "registration",
      status: res.statusCode, elapsedMs: Date.now() - started, severity: res.statusCode >= 500 ? "ERROR" : "INFO" }));
  }, port, host);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href)
  start().catch(() => { console.error("Private service unavailable"); process.exitCode = 1; });
