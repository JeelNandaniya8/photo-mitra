import test from "node:test";
import assert from "node:assert/strict";
import { spawn, spawnSync } from "node:child_process";
import { once } from "node:events";
import { mkdtemp, writeFile, unlink, rmdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { verifyAttestation } from "../local-friend-network/attestation-verifier.js";

test("missing private configuration exits before metadata access", () => {
  const result = spawnSync(process.execPath, ["local-friend-network/hosted.js"], { env: {}, timeout: 5000 });
  assert.equal(result.status, 1);
  assert.equal(result.stderr.toString().trim(), "Private service unavailable");
});

test("loopback private server health, denial and SIGTERM", async t => {
  const p = spawn(process.execPath, ["--input-type=module", "-e", `
    import {listen} from "./local-friend-network/hosted.js";
    const s = listen((req,res)=>res.writeHead(403).end(),0,"127.0.0.1");
    s.on("listening",()=>console.log(s.address().port));
  `], { env: {}, stdio: ["ignore", "pipe", "ignore"] });
  t.after(() => { if (p.exitCode === null) p.kill(); });
  const [port] = await once(p.stdout, "data", { signal: AbortSignal.timeout(6000) });
  const url = "http://127.0.0.1:" + Number(port.toString());
  assert.equal((await fetch(url + "/healthz")).status, 204);
  assert.equal((await fetch(url, { method: "POST" })).status, 403);
  const exit = once(p, "exit", { signal: AbortSignal.timeout(10000) });
  p.kill("SIGTERM");
  assert.equal((await exit)[0], 0);
});

test("a stalled or failed local verifier denies and frees its slot", async t => {
  const dir = await mkdtemp(join(tmpdir(), "pm-deny-"));
  const path = join(dir, "verifier");
  t.after(async () => { await unlink(path); await rmdir(dir); });
  const env = { FUNCTIONS_EMULATOR: "true", GCLOUD_PROJECT: "demo-photo-mitra-auth",
    FIREBASE_AUTH_EMULATOR_HOST: "127.0.0.1:9099", FIRESTORE_EMULATOR_HOST: "127.0.0.1:8080",
    PM_LOCAL_ATTESTATION: "true", PM_LOCAL_ATTESTATION_VERIFIER: path };
  const run = () => verifyAttestation({}, { expiresAt: { toMillis: () => 1 } },
    { environment: "synthetic", policy: { signingDigests: [] }, roots: [], denied: [] }, [], [], env);
  await writeFile(path, "#!/bin/sh\nexec /bin/sleep 30\n", { mode: 0o700 });
  const start = Date.now();
  await assert.rejects(run(), { code: "unavailable" });
  assert.ok(Date.now() - start >= 4800 && Date.now() - start < 9000);
  await writeFile(path, "#!/bin/sh\nexit 1\n");
  await assert.rejects(run(), { code: "unavailable" });
  await writeFile(path, "#!/bin/sh\necho DENIED\n");
  await assert.rejects(run(), { code: "permission-denied" });
});
