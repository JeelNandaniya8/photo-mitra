// No destination is approved by default. Review bindings in source before staging.
// Bind all three fields together so an environment typo cannot redirect user tokens.
const reviewed = Object.freeze([]);

export function registrationRequest(op, body) {
  return op === "attestReserve" || op === "attestProve" ||
    (op === "challenge" && body?.operation === "register" && Object.hasOwn(body, "reservationId"));
}

export function registrationTarget(runtime, env, app, bindings = reviewed) {
  if (!runtime?.metadata || !app || runtime.appId !== app || env.PM_REGISTRATION_ENABLED !== "true") return null;
  const number = /^1:([1-9][0-9]{4,18}):android:[a-f0-9]+$/.exec(app)?.[1];
  if (!number || !bindings.some(b => b.stage === env.PM_ENVIRONMENT &&
      b.project === runtime.project && b.appId === app)) return null;
  return "https://pm-registration-" + number + ".us-central1.run.app";
}

// The Firebase callable already verifies both user headers. Never proxy a caller URL,
// arbitrary headers, or an incoming Cloud Run credential.
export async function forwardRegistration(target, data, bearer, check, send = fetch) {
  if (!/^https:\/\/pm-registration-[1-9][0-9]{4,18}\.us-central1\.run\.app$/.test(target) ||
      !registrationRequest(data.op, data.body) || !/^Bearer [\w.-]+$/.test(bearer) ||
      !/^[\w.-]+$/.test(check ?? "")) throw Error("Registration unavailable");
  const deadline = AbortSignal.timeout(25000);
  const url = new URL("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/identity");
  url.searchParams.set("audience", target);
  const identity = await send(url, { redirect: "error", headers: { "Metadata-Flavor": "Google" },
    signal: AbortSignal.timeout(2000) });
  if (!identity.ok || identity.headers.get("Metadata-Flavor") !== "Google") throw Error("Identity unavailable");
  const token = await identity.text();
  if (!/^[\w-]+\.[\w-]+\.[\w-]+$/.test(token)) throw Error("Identity unavailable");
  const response = await send(target, { method: "POST", redirect: "error", signal: deadline,
    headers: { "content-type": "application/json", authorization: bearer,
      "x-firebase-appcheck": check, "x-serverless-authorization": "Bearer " + token },
    body: JSON.stringify(data) });
  if (response.status !== 200) {
    await response.body?.cancel();
    return { error: response.status === 403 ? "permission-denied" :
      response.status === 429 ? "resource-exhausted" : "unavailable" };
  }
  if (response.headers.get("content-type")?.split(";")[0] !== "application/json") throw Error("Invalid response");
  const chunks = [];
  let size = 0;
  for await (const chunk of response.body) {
    size += chunk.length;
    if (size > 8192) throw Error("Invalid response");
    chunks.push(chunk);
  }
  const value = JSON.parse(Buffer.concat(chunks).toString("utf8"));
  const keys = data.op === "attestReserve" ? ["reservationId", "epoch", "signingNonce", "agreementNonce", "expires"] :
    data.op === "challenge" ? ["challengeId", "payload", "box"] : ["applied"];
  if (!value || Object.keys(value).length !== keys.length || !keys.every(k => Object.hasOwn(value, k)) ||
      (data.op === "attestProve" && value.applied !== true)) throw Error("Invalid response");
  return { value };
}
