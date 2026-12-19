import { Aes128Gcm, CipherSuite, DhkemP256HkdfSha256, HkdfSha256 } from "@hpke/core";
import { createHash, randomBytes } from "node:crypto";

const suite = new CipherSuite({ kem: new DhkemP256HkdfSha256(), kdf: new HkdfSha256(), aead: new Aes128Gcm() });
export const possessionInfo = Buffer.from("photo-mitra.device-possession.v2");
export function bundleId(sign, enc) {
  return createHash("sha256").update("photo-mitra.bundle.v2\0").update(Buffer.from(sign, "base64"))
    .update(Buffer.from(enc, "base64")).digest("hex");
}
export async function issuePossession(enc, payload) {
  const recipientPublicKey = await suite.kem.deserializePublicKey(Buffer.from(enc, "base64"));
  const context = await suite.createSenderContext({ recipientPublicKey, info: possessionInfo });
  const secret = randomBytes(32);
  try {
    const cipher = await context.seal(secret, Buffer.from(payload));
    return {
      box: Buffer.concat([Buffer.from(context.enc), Buffer.from(cipher)]).toString("base64"),
      answerHash: createHash("sha256").update(secret).digest("hex"),
    };
  } finally { secret.fill(0); }
}
