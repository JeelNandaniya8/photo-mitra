package org.jeelunbound.photofriends.ethereum

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import org.json.JSONObject
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import org.jeelunbound.photofriends.core.EthereumDeviceProof
import org.jeelunbound.photofriends.core.EthereumIdentity
import org.jeelunbound.photofriends.core.EthereumIdentityChallenge
import org.jeelunbound.photofriends.pairing.PairedFriendStore

/** Local proof records. An account record is usable only in its captured verified session. */
internal class EthereumIdentityStore(
    private val context: Context,
    private val access: VerifiedAccountAccess? = null,
    private val now: () -> Instant = Instant::now,
    private val device: () -> String = { PairedFriendStore(context).ownerId() },
) {
    private val file = recordFile(context, access?.userId)

    private class Result<T>(val value: T)

    private fun <T> secured(action: () -> T): T {
        if (access == null) return synchronized(LOCK, action)
        return requireNotNull(FirebaseSignupGateway.get(context).withVerifiedAccount(access) {
            Result(synchronized(LOCK, action))
        }).value
    }

    fun read(): JSONObject = secured(::readLocked)

    private fun readLocked(): JSONObject {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) return JSONObject()
        return file.openRead().use { input ->
            val bytes = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                require(bytes.size() + count <= 16_384)
                bytes.write(buffer, 0, count)
            }
            JSONObject(bytes.toString(Charsets.UTF_8.name()))
        }
    }

    private fun binding(record: JSONObject): String? {
        if (access == null) return null
        return record.getString("accountBinding")
    }

    fun create(address: String, approveReplacement: Boolean = false): EthereumIdentityChallenge = secured {
        val record = readLocked()
        if (access != null && !record.has("accountBinding")) record.put("accountBinding", randomId())
        val challenge = EthereumIdentity.challenge(address, device(), randomId(), now(), binding(record))
        val previous = verified(record)
        require(previous == null || previous == challenge.walletAddress || approveReplacement) { "Confirm wallet change" }
        if (previous == null) record.remove("verified")
        record.put("pending", JSONObject()
            .put("wallet", challenge.walletAddress).put("device", challenge.deviceKeyId)
            .put("nonce", challenge.nonceHex).put("issuedAt", challenge.issuedAt.toString())
            .put("replaces", previous ?: JSONObject.NULL))
        write(record)
        challenge
    }

    fun pending(): EthereumIdentityChallenge? = secured { pending(readLocked()) }

    private fun pending(root: JSONObject): EthereumIdentityChallenge? {
        val record = root.optJSONObject("pending") ?: return null
        val challenge = EthereumIdentity.challenge(record.getString("wallet"), record.getString("device"),
            record.getString("nonce"), Instant.parse(record.getString("issuedAt")), binding(root))
        require(challenge.deviceKeyId == device().removePrefix("0x"))
        val instant = now()
        require(instant >= challenge.issuedAt && instant < challenge.expiresAt)
        return challenge
    }

    fun verifiedAddress(): String? = secured { verified(readLocked()) }

    private fun verified(record: JSONObject): String? {
        val saved = record.optJSONObject("verified") ?: return null
        if (saved.getString("device") != device().removePrefix("0x")) return null
        val challenge = savedChallenge(record, saved)
        return EthereumIdentity.verify(challenge, saved.getString("signature"), challenge.issuedAt).walletAddress
    }

    fun verify(signature: String, expectedNonce: String? = null): String = secured {
        val root = readLocked()
        val challenge = requireNotNull(pending(root))
        require(expectedNonce == null || expectedNonce == challenge.nonceHex) { "Signing request changed" }
        val request = root.getJSONObject("pending")
        val prior = if (request.isNull("replaces")) null else request.getString("replaces")
        require(verified(root) == prior) { "Wallet link changed" }
        val result = EthereumIdentity.verify(challenge, signature, now())
        // The pending challenge and the verified record are updated in one commit.
        root.remove("pending")
        root.put("verified", JSONObject().put("wallet", result.walletAddress)
            .put("device", result.deviceKeyId).put("verifiedAt", result.verifiedAt.toString())
            .put("typedData", JSONObject(challenge.typedDataJson)).put("signature", signature))
        write(root)
        result.walletAddress
    }

    fun cancelPending() = secured {
        val root = readLocked()
        if (root.remove("pending") != null) write(root)
    }

    fun clear() = secured { delete(file) }

    /** Account proofs stay local. Pairing still uses the original device-only format. */
    fun pairingProof(): EthereumDeviceProof = secured {
        require(access == null)
        val root = readLocked()
        val saved = requireNotNull(root.optJSONObject("verified"))
        val proof = EthereumDeviceProof.from(savedChallenge(root, saved), saved.getString("signature"), now())
        proof.verifyForDevice(device().removePrefix("0x"), now())
        proof
    }

    private fun savedChallenge(root: JSONObject, saved: JSONObject): EthereumIdentityChallenge {
        val message = saved.getJSONObject("typedData").getJSONObject("message")
        return EthereumIdentity.challenge(saved.getString("wallet"), saved.getString("device"),
            message.getString("nonce"), Instant.ofEpochSecond(message.getString("issuedAt").toLong()), binding(root))
    }

    private fun write(value: JSONObject) {
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= 16_384)
        val output = file.startWrite()
        try { output.write(bytes); output.fd.sync(); file.finishWrite(output) }
        catch (error: Exception) { file.failWrite(output); throw error }
        require(readLocked().toString().toByteArray(Charsets.UTF_8).contentEquals(bytes))
    }

    companion object {
        private val LOCK = Any()
        private val random = SecureRandom()

        fun clearAccount(context: Context, uid: String) = synchronized(LOCK) { delete(recordFile(context, uid)) }

        private fun delete(file: AtomicFile) {
            file.delete()
            check(listOf("", ".bak", ".new").none { File(file.baseFile.path + it).exists() })
        }

        private fun randomId() = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        private fun recordFile(context: Context, uid: String?) = AtomicFile(File(context.noBackupFilesDir,
            if (uid == null) "ethereum-device-identity.json" else {
                val hash = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it) }
                "ethereum-account-$hash.json"
            }))
    }
}
