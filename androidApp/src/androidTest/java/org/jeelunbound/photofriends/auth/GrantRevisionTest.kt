package org.jeelunbound.photofriends.auth

import android.content.ContextWrapper
import android.util.Base64
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test

class GrantRevisionTest {
    @Test fun onlyReviewedRevisionReachesProof() {
        val revision = UUID.randomUUID().toString()
        val request = JSONObject().put("operation", "grant").put("reference", revision)
            .put("peer", "fixture-peer").put("recipient", 1).put("sender", 1)
            .put("fingerprint", "a".repeat(64)).put("pair", "fixture-pair").put("revision", 2)
        // Disposable signer tests the Android proof boundary only. No key registration or enrollment.
        val signer = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        for (offered in listOf(null, UUID.randomUUID().toString(), revision)) {
            val fields = JSONObject(request.toString()).apply {
                remove("operation")
                remove("sender")
                put("reference", offered)
            }
            val payload = JSONArray().put("photo-mitra-device-v2").put("fixture").put("owner")
                .put("grant").put(1).put(fields).put("challenge").put(System.currentTimeMillis() + 60000).toString()
            val calls = mutableListOf<String>()
            val endpoint = object : FriendEndpoint {
                override val audience = "fixture"
                override fun call(operation: String, body: JSONObject): JSONObject {
                    calls.add(operation)
                    if (operation == "challenge") return JSONObject().put("challengeId", "challenge").put("payload", payload)
                    check(operation == "prove" && body.getString("challengeId") == "challenge")
                    check(Signature.getInstance("SHA256withECDSA").run {
                        initVerify(signer.public)
                        update(payload.toByteArray())
                        verify(Base64.decode(body.getString("signature"), Base64.NO_WRAP))
                    })
                    return JSONObject()
                }
            }
            val result = runCatching {
                ConnectedDeviceKeys.proof(ContextWrapper(null), endpoint, "owner", 1, signer, request)
            }
            if (offered == revision) {
                result.getOrThrow()
                check(calls == listOf("challenge", "prove"))
            } else {
                check(result.isFailure && calls == listOf("challenge"))
            }
        }
    }
}
