package org.jeelunbound.photofriends.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.jeelunbound.photofriends.core.LedgerCodec
import org.jeelunbound.photofriends.core.LedgerSnapshot
import org.jeelunbound.photofriends.core.LedgerStore
import org.jeelunbound.photofriends.core.ShareLedger

/** Local encrypted history only. This is not the friend-reference transport or account service. */
class EncryptedLedgerStore(context: Context) : LedgerStore {
    private val directory = File(context.noBackupFilesDir, "sharing-history")
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Synchronized
    override fun load(ownerId: String): LedgerSnapshot {
        val file = fileFor(ownerId)
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".bak").exists()) {
            return ShareLedger(ownerId).snapshot(ownerId)
        }
        val encoded = file.openRead().use { input ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var size = input.read(buffer)
            while (size != -1) {
                require(result.size() + size <= LedgerCodec.MAX_BYTES + 64) { "History file is too large" }
                result.write(buffer, 0, size)
                size = input.read(buffer)
            }
            result.toByteArray()
        }
        require(encoded.size >= 30 && encoded[0] == 1.toByte() && encoded[1] == 12.toByte()) {
            "Unsupported encrypted history"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keyFor(ownerId, create = false), GCMParameterSpec(128, encoded.copyOfRange(2, 14)))
        cipher.updateAAD(aad(ownerId))
        val plaintext = cipher.doFinal(encoded, 14, encoded.size - 14)
        return try {
            LedgerCodec.decode(ownerId, plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    override fun save(ownerId: String, snapshot: LedgerSnapshot) {
        require(snapshot.ownerId == ownerId) { "History belongs to another account" }
        val plaintext = LedgerCodec.encode(snapshot)
        val encoded = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, keyFor(ownerId, create = true))
            require(cipher.iv.size == 12) { "Unexpected IV size" }
            cipher.updateAAD(aad(ownerId))
            byteArrayOf(1, 12) + cipher.iv + cipher.doFinal(plaintext)
        } finally {
            plaintext.fill(0)
        }
        check(directory.isDirectory || directory.mkdirs()) { "History storage unavailable" }
        val file = fileFor(ownerId)
        val output = file.startWrite()
        try {
            output.write(encoded)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    private fun fileFor(ownerId: String): AtomicFile {
        ShareLedger(ownerId) // Apply the same account identifier bounds before deriving a path.
        return AtomicFile(File(directory, "${accountHash(ownerId)}.bin"))
    }

    private fun keyFor(ownerId: String, create: Boolean): SecretKey {
        val alias = "photo-friends.history.${accountHash(ownerId)}"
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create) { "History key unavailable" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build())
            generateKey()
        }
    }

    private fun aad(ownerId: String) = "PhotoFriends:history:v1:$ownerId".toByteArray(Charsets.UTF_8)
    private fun accountHash(ownerId: String) = MessageDigest.getInstance("SHA-256")
        .digest(ownerId.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
