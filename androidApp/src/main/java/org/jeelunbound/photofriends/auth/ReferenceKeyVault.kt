package org.jeelunbound.photofriends.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import android.util.Base64
import org.json.JSONArray
import org.jeelunbound.photofriends.core.ReferenceEnvelope
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.jeelunbound.photofriends.core.ReferenceHpke
import org.jeelunbound.photofriends.core.ReferenceHeader
import org.jeelunbound.photofriends.core.ReferenceReceipts
import org.json.JSONObject

/** Single app process. Only authenticated ciphertext is written to non-backup storage. */
internal class ReferenceKeyVault(context: Context, private val uid: String, private val epoch: Long) {
    private val root = File(context.noBackupFilesDir, "connected-keys")
    private val prefix = "pm.ref.v1." + ReferenceHpke.fingerprint(uid.toByteArray()) + "."
    private val alias = prefix + epoch
    private val dir = File(root, alias)
    init { require(uid.isNotEmpty() && epoch > 0) }

    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(): SecretKey = requireNotNull(store().getKey(alias, null) as? SecretKey)
    private fun read(name: String, limit: Int): ByteArray {
        val encoded = AtomicFile(File(dir, name)).openRead().use { stream ->
            require(stream.channel.size() in 28L..(limit + 28L))
            ByteArray(stream.channel.size().toInt()).also { java.io.DataInputStream(stream).readFully(it) }
        }
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encoded, 0, 12))
            updateAAD("$alias/$name".toByteArray())
            doFinal(encoded, 12, encoded.size - 12)
        }
    }
    private fun write(name: String, bytes: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key()); updateAAD("$alias/$name".toByteArray())
        }
        val packet = cipher.iv.also { require(it.size == 12) } + cipher.doFinal(bytes)
        val file = AtomicFile(File(dir, name))
        val stream = file.startWrite()
        try { stream.write(packet); stream.fd.sync(); file.finishWrite(stream) }
        catch (error: Exception) { file.failWrite(stream); throw error }
    }

    fun prepare(): ByteArray = synchronized(lock) {
        if (!dir.exists()) {
            check(!store().containsAlias(alias) && dir.mkdirs())
            KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
            val secret = ReferenceHpke.generate()
            try { write("receipts", "{}".toByteArray()); write("key", secret) } finally { secret.fill(0) }
        }
        withSecret(ReferenceHpke::publicKey)
    }

    fun <T> withSecret(use: (ByteArray) -> T): T = synchronized(lock) {
        val secret = read("key", 32)
        try { use(secret) } finally { secret.fill(0) }
    }

    private fun pinName(peer: String) = "pin-" + ReferenceHpke.fingerprint(peer.toByteArray())
    fun pin(peer: String, record: String) = synchronized(lock) {
        require(record.toByteArray().size <= 1024)
        write(pinName(peer), record.toByteArray())
    }
    fun pinned(peer: String): String? = synchronized(lock) {
        val name = pinName(peer)
        if (!File(dir, name).exists() && !File(dir, "$name.bak").exists()) null else String(read(name, 1024), Charsets.UTF_8)
    }

    // An exhausted ledger denies new messages until trusted time permits pruning.
    fun openPinned(packet: ByteArray, expected: ReferenceHeader, trustedNow: Long,
                   receipts: ReferenceReceipts = ReferenceReceipts(::consume)): ByteArray = synchronized(lock) {
        require(expected.recipient.uid == uid && expected.recipient.epoch == epoch)
        val pin = JSONArray(requireNotNull(pinned(expected.sender.uid)))
        require(pin.length() == 6 && pin.getString(0) == expected.relationship.toString() &&
            pin.getLong(1) == expected.relationshipVersion && pin.getLong(2) == epoch && pin.getLong(3) == expected.sender.epoch)
        require(ReferenceHpke.fingerprint(Base64.decode(pin.getString(5), Base64.NO_WRAP)) == expected.sender.encryptionId)
        val signing = KeyFactory.getInstance("EC").generatePublic(
            X509EncodedKeySpec(Base64.decode(pin.getString(4), Base64.NO_WRAP)))
        val local = requireNotNull(ConnectedDeviceKeys.read(uid, epoch))
        require(ReferenceHpke.fingerprint(local.public.encoded) == expected.recipient.signingId)
        withSecret { ReferenceEnvelope.open(packet, expected, signing, it, trustedNow, receipts) }
    }
    private fun relayName(peer: String, staged: Boolean) =
        (if (staged) "out-" else "in-") + ReferenceHpke.fingerprint(peer.toByteArray())

    fun relayRecord(peer: String, staged: Boolean): JSONObject? = synchronized(lock) {
        val name = relayName(peer, staged)
        if (!File(dir, name).exists() && !File(dir, "$name.bak").exists()) null
        else JSONObject(String(read(name, 16 * 1024), Charsets.UTF_8))
    }

    fun saveRelay(peer: String, staged: Boolean, value: JSONObject) = synchronized(lock) {
        val bytes = value.toString().toByteArray()
        val name = relayName(peer, staged)
        try {
            require(bytes.size <= 16 * 1024)
            write(name, bytes)
            // AtomicFile reports some rename failures through logging. Confirm the committed record before ACK.
            val stored = read(name, 16 * 1024)
            try { check(stored.contentEquals(bytes)) } finally { stored.fill(0) }
        } finally { bytes.fill(0) }
    }

    fun forgetRelay(peer: String, staged: Boolean) = synchronized(lock) {
        AtomicFile(File(dir, relayName(peer, staged))).delete()
    }

    private fun consume(header: ReferenceHeader, now: Long): Boolean = synchronized(lock) {
        require(prefix == "pm.ref.v1." + ReferenceHpke.fingerprint(header.recipient.uid.toByteArray()) + "." &&
            epoch == header.recipient.epoch && now in header.issued until header.expires)
        val name = "receipts"
        val entries = JSONObject(String(read(name, 128 * 1024), Charsets.UTF_8))
        if (now < entries.optLong("clock", 0)) return@synchronized false
        entries.keys().asSequence().filter { it != "clock" && entries.getLong(it) <= now }.toList().forEach(entries::remove)
        val id = header.message.toString()
        if (entries.has(id) || entries.length() >= 2048) return@synchronized false
        entries.put("clock", now).put(id, header.expires)
        write(name, entries.toString().toByteArray())
        true
    }

    fun clear(keep: Long? = null) = synchronized(lock) {
        val store = store()
        store.aliases().asSequence().filter { it.startsWith(prefix) && it != prefix + keep }.toList().forEach(store::deleteEntry)
        root.listFiles()?.filter { it.name.startsWith(prefix) && it.name != prefix + keep }?.forEach { check(it.deleteRecursively()) }
    }

    companion object { private val lock = Any() }
}
