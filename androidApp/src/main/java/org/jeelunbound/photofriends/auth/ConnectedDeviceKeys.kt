package org.jeelunbound.photofriends.auth

import android.content.Context
import org.jeelunbound.photofriends.core.ReferenceHpke
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import org.json.JSONArray
import org.json.JSONObject

internal object ConnectedDeviceKeys {
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(uid: String) = "photo-mitra.connected.${fingerprint(uid.toByteArray())}."
    fun read(uid: String, epoch: Long): KeyPair? {
        val store = store()
        val id = alias(uid) + epoch
        val cert = store.getCertificate(id) ?: return null
        val key = store.getKey(id, null) as? PrivateKey ?: return null
        return KeyPair(cert.publicKey, key)
    }

    @Synchronized
    fun create(uid: String, epoch: Long): KeyPair = read(uid, epoch) ?: KeyPairGenerator
        .getInstance("EC", "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias(uid) + epoch, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build())
            generateKeyPair()
        }

    @Synchronized
    fun clear(uid: String, keepEpoch: Long? = null) {
        val store = store()
        val prefix = alias(uid)
        store.aliases().asSequence().filter { it.startsWith(prefix) && it != prefix + keepEpoch }.toList()
            .forEach(store::deleteEntry)
    }

    fun proof(context: Context, endpoint: FriendEndpoint, uid: String, epoch: Long, key: KeyPair, input: JSONObject, packet: String? = null): JSONObject {
        val registration = input.getString("operation") == "register"
        val vault = if (registration) ReferenceKeyVault(context, uid, epoch + 1) else null
        if (vault != null) input.put("enc", Base64.encodeToString(vault.prepare(), Base64.NO_WRAP))
        val challenge = endpoint.call("challenge", input)
        val payload = challenge.getString("payload")
        val claim = JSONArray(payload)
        val operation = input.getString("operation")
        check(claim.length() == 8 && claim.getString(0) == "photo-mitra-device-v2" &&
            claim.getString(1) == endpoint.audience && claim.getString(2) == uid &&
            claim.getString(3) == operation && claim.getLong(4) == epoch &&
            claim.getString(6) == challenge.getString("challengeId"))
        val fields = claim.getJSONObject(5)
        val boundFields = when {
            registration -> listOf("key", "enc")
            operation == "publish" -> listOf("reference")
            operation == "grant" -> listOf("peer", "fingerprint", "recipient", "pair", "revision", "reference")
            operation.startsWith("relay") -> input.keys().asSequence().filter { it != "operation" }.toList()
            else -> listOf("peer", "fingerprint", "recipient", "pair", "revision")
        }
        check(boundFields.all { fields.getString(it) == input.getString(it) })
        fun sign(pair: KeyPair) = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private); update(payload.toByteArray(Charsets.UTF_8))
            Base64.encodeToString(sign(), Base64.NO_WRAP)
        }
        val proof = JSONObject().put("challengeId", claim.getString(6)).put("signature", sign(key))
        if (vault != null) {
            val box = Base64.decode(challenge.getString("box"), Base64.NO_WRAP)
            require(box.size == 113)
            vault.withSecret { secret ->
                val answer = ReferenceHpke.open(secret, "photo-mitra.device-possession.v2".toByteArray(), payload.toByteArray(), box)
                try { proof.put("answer", Base64.encodeToString(answer, Base64.NO_WRAP)) } finally { answer.fill(0) }
            }
            if (fields.getBoolean("continuity")) proof.put("previousSignature", sign(requireNotNull(read(uid, epoch))))
        }
        if (packet != null) proof.put("packet", packet)
        return endpoint.call("prove", proof)
    }

    fun pinRecord(trust: JSONObject): String {
        val scope = trust.getJSONObject("scope")
        val peer = trust.getJSONObject("peer")
        return JSONArray().put(scope.getString("pair")).put(scope.getLong("revision")).put(scope.getLong("sender"))
            .put(scope.getLong("recipient")).put(peer.getString("key")).put(peer.getString("enc")).toString()
    }

    fun safetyNumber(context: Context, uid: String, local: KeyPair, peerUid: String, trust: JSONObject): String {
        val self = trust.getJSONObject("self")
        val peer = trust.getJSONObject("peer")
        val domain = "photo-mitra.bundle.v2".toByteArray() + byteArrayOf(0)
        val ownEncryption = ReferenceKeyVault(context, uid, self.getLong("epoch")).withSecret(ReferenceHpke::publicKey)
        val localFingerprint = fingerprint(domain + local.public.encoded + ownEncryption)
        val remoteFingerprint = fingerprint(domain + Base64.decode(peer.getString("key"), Base64.NO_WRAP) +
            Base64.decode(peer.getString("enc"), Base64.NO_WRAP))
        val scope = trust.getJSONObject("scope")
        check(scope.getLong("sender") == self.getLong("epoch") && scope.getLong("recipient") == peer.getLong("epoch"))
        check(localFingerprint == self.getString("fingerprint") && remoteFingerprint == peer.getString("fingerprint"))
        val tuples = listOf(
            uid to JSONArray().put(uid).put(self.getLong("epoch")).put(localFingerprint),
            peerUid to JSONArray().put(peerUid).put(peer.getLong("epoch")).put(remoteFingerprint),
        ).sortedBy { it.first }
        val value = JSONArray().put("photo-mitra-safety-v2").put(tuples[0].second).put(tuples[1].second)
        return BigInteger(1, sha(value.toString().toByteArray(Charsets.UTF_8)))
            .mod(BigInteger.TEN.pow(30)).toString().padStart(30, '0').chunked(5).joinToString(" ")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun fingerprint(bytes: ByteArray) = sha(bytes).joinToString("") { "%02x".format(it) }
}
