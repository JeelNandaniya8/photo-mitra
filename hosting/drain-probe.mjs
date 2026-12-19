// Run via stdin inside the isolated registration container. Require a real in-flight
// request to finish during SIGTERM without a credential, network or database call.
import assert from "node:assert/strict";
import { request } from "node:http";

assert.equal(process.env.K_SERVICE, "pm-registration");

for (let n = 0; n < 50; n++) {
  if ((await fetch("http://127.0.0.1:8080/healthz").catch(() => null))?.status === 204) break;
  await new Promise(resolve => setTimeout(resolve, 200));
}
const client = request("http://127.0.0.1:8080/", { method: "POST", agent: false,
  headers: { Expect: "100-continue", "Content-Type": "application/json", "Content-Length": 2 },
  signal: AbortSignal.timeout(6000) });
client.once("continue", () => {
  client.write("{");
  console.log("inflight");
  setTimeout(() => client.end("}"), 2000);
});
client.once("response", res => {
  assert.equal(res.statusCode, 403);
  res.resume();
  res.once("end", () => console.log("drained", res.statusCode));
});
client.flushHeaders();
