import { execFile } from "node:child_process";
import { isAbsolute } from "node:path";
import { HttpsError } from "firebase-functions/v2/https";
import { localRuntime } from "./runtime-policy.js";
import { certificateBytes, hexDigest, serialNumber } from "./attestation-trust.js";

let running = 0;
export function localAttestationEnabled(env) {
  return localRuntime(env) && env.PM_LOCAL_ATTESTATION === "true" &&
    isAbsolute(env.PM_LOCAL_ATTESTATION_VERIFIER ?? "");
}

export function checkedChain(chain) {
  try {
    if (!Array.isArray(chain) || chain.length < 2 || chain.length > 8) throw new Error();
    const bytes = chain.reduce((sum, value) => sum + certificateBytes(value).length, 0);
    if (bytes > 32 * 1024) throw new Error();
    return [chain.length, ...chain];
  } catch { throw new HttpsError("invalid-argument", "Attestation unavailable."); }
}

export async function verifyAttestation(device, reservation, trust, signing, agreement, env = process.env) {
  if (!localAttestationEnabled(env) || trust.environment !== "synthetic") throw new HttpsError("unavailable", "Attestation unavailable.");
  return runVerifier(device, reservation, trust, signing, agreement, env.PM_LOCAL_ATTESTATION_VERIFIER, [], env);
}

export const javaArgs = ["-Xmx128m", "-XX:MaxMetaspaceSize=96m", "-XX:ActiveProcessorCount=1",
  "-XX:+UseSerialGC", "-XX:-UsePerfData", "-XX:+DisableAttachMechanism", "-XX:-CreateCoredumpOnCrash",
  "-XX:ErrorFile=/dev/null", "-cp", "/opt/verifier/lib/*",
  "org.jeelunbound.photofriends.attestation.VerifyDeviceMainKt"];

export function verifyHosted(device, reservation, trust, signing, agreement) {
  if (!["production", "staging"].includes(trust.environment) || !hexDigest(trust.approval))
    throw new HttpsError("unavailable", "Attestation unavailable.");
  return runVerifier(device, reservation, trust, signing, agreement, "/opt/java/openjdk/bin/java", javaArgs, {});
}

async function runVerifier(device, reservation, trust, signing, agreement, executable, args, env) {
  if (running >= (args.length ? 1 : 2)) throw new HttpsError("unavailable", "Attestation unavailable.");
  const p = trust.policy;
  const input = ["PM-ATTEST-V1", device.uid, device.epoch, device.signingId, device.encryptionId,
    reservation.expiresAt.toMillis(), reservation.signingNonce, reservation.agreementNonce,
    p.packageName, p.signingDigests.join(","), p.appVersion, p.osVersion, p.osPatch, p.vendorPatch, p.bootPatch,
    trust.roots.length, ...trust.roots.map(root => root.der), trust.fetchedAt, trust.denied.length, ...trust.denied,
    ...signing, ...agreement].join("\n");
  if (Buffer.byteLength(input) > 1024 * 1024) throw new HttpsError("unavailable", "Attestation unavailable.");
  running++;
  try {
    const output = await new Promise((resolve, reject) => {
      const child = execFile(executable, args, {
        timeout: 5000, killSignal: "SIGKILL", maxBuffer: 4096, env: { PATH: env.PATH, JAVA_HOME: env.JAVA_HOME },
      }, (error, stdout) => error ? reject(new HttpsError("unavailable", "Attestation unavailable.")) : resolve(stdout.trim()));
      child.stdin.on("error", () => child.kill("SIGKILL"));
      child.stdin.end(input);
    });
    const [verdict, expiry, rootList, serialList, signLevel, encLevel, ...extra] = output.split(" ");
    if (verdict !== "VERIFIED" || extra.length || !rootList || !serialList ||
        ![signLevel, encLevel].every(level => ["TEE", "STRONGBOX"].includes(level)))
      throw new HttpsError("permission-denied", "Attestation unavailable.");
    const validUntil = Number(expiry);
    const rootIds = rootList.split(",");
    const serials = serialList.split(",");
    if (!Number.isSafeInteger(validUntil) || validUntil <= Date.now() || validUntil > Date.now() + 24 * 60 * 60 * 1000 ||
        rootIds.length > 2 || !rootIds.every(hexDigest) || serials.length > 16 || !serials.every(serialNumber))
      throw new HttpsError("permission-denied", "Attestation unavailable.");
    return { environment: trust.environment, ...(trust.approval && { approval: trust.approval }), policyId: trust.policyId, rootIds, serials, validUntil, signLevel, encLevel };
  } finally { running--; }
}
