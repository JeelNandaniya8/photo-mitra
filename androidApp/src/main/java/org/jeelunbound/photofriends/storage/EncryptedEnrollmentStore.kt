package org.jeelunbound.photofriends.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.jeelunbound.photofriends.core.EnrollmentCodec
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.core.EnrollmentStore
import org.jeelunbound.photofriends.core.ShareLedger

internal class VersionedEnrollment(val revision: UUID, val enrollment: EnrollmentRecord)

/**
 * Local self-enrollment only, not account authentication or friend-reference transport.
 * All instances share an in-process lock; the application currently uses one process.
 * Each replacement gets a new key. Old keys survive until the new atomic file is read back.
 * An ambiguous write/cleanup failure throws; callers must reload before retrying.
 */
class EncryptedEnrollmentStore(context: Context) : EnrollmentStore {
    private val directory = File(context.noBackupFilesDir, "self-enrollment")
    private val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val random = SecureRandom()

    override fun load(ownerId: String): EnrollmentRecord? = loadVersioned(ownerId)?.enrollment

    internal fun loadVersioned(ownerId: String): VersionedEnrollment? = synchronized(PROCESS_LOCK) {
        val hash = ownerHash(ownerId)
        val file = fileFor(hash)
        if (variants(file).none(File::exists)) return@synchronized null
        val encoded = readBounded(file)
        var plaintext: ByteArray? = null
        var associated: ByteArray? = null
        var iv: ByteArray? = null
        var keyId: ByteArray? = null
        try {
            require(encoded.size >= HEADER_BYTES + 16 && encoded[0] == 1.toByte() && encoded[1] == KEY_ID_BYTES.toByte() && encoded[18] == IV_BYTES.toByte()) {
                "Unsupported enrollment storage"
            }
            keyId = encoded.copyOfRange(2, 18)
            iv = encoded.copyOfRange(19, HEADER_BYTES)
            val alias = prefix(hash) + hex(keyId)
            val key = keyStore.getKey(alias, null) as? SecretKey ?: throw IllegalStateException("Enrollment key unavailable")
            associated = aad(ownerId, keyId)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.updateAAD(associated)
            plaintext = cipher.doFinal(encoded, HEADER_BYTES, encoded.size - HEADER_BYTES)
            // The randomly generated key identifier is authenticated and rotates with each committed replacement.
            val revisionHash = MessageDigest.getInstance("SHA-256").apply {
                update("PhotoMitra:reference-revision:v1".toByteArray(Charsets.UTF_8))
            }.digest(keyId)
            try {
                val revision = ByteBuffer.wrap(revisionHash).let { UUID(it.long, it.long) }
                VersionedEnrollment(revision, EnrollmentCodec.decode(ownerId, plaintext))
            } finally { revisionHash.fill(0) }
        } finally {
            encoded.fill(0); plaintext?.fill(0); associated?.fill(0); iv?.fill(0); keyId?.fill(0)
        }
    }

    override fun replace(ownerId: String, record: EnrollmentRecord) = synchronized(PROCESS_LOCK) {
        changeEpoch++
        require(record.ownerId == ownerId) { "Enrollment belongs to another account" }
        val hash = ownerHash(ownerId)
        check(directory.isDirectory || directory.mkdirs()) { "Enrollment storage unavailable" }
        check(ownedAliases(hash).size < MAX_OWNER_KEYS) { "Enrollment key cleanup required" }
        val plaintext = EnrollmentCodec.encode(record)
        val keyId = ByteArray(KEY_ID_BYTES)
        var alias: String? = null
        var writeAttempted = false
        var encoded: ByteArray? = null
        var associated: ByteArray? = null
        try {
            var candidate: String? = null
            repeat(3) {
                if (candidate == null) {
                    random.nextBytes(keyId)
                    val proposed = prefix(hash) + hex(keyId)
                    if (!keyStore.containsAlias(proposed)) candidate = proposed
                }
            }
            val selectedAlias = checkNotNull(candidate) { "Enrollment key unavailable" }
            alias = selectedAlias
            val key = generateKey(selectedAlias)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            require(iv.size == IV_BYTES) { "Unexpected enrollment IV" }
            associated = aad(ownerId, keyId)
            cipher.updateAAD(associated)
            val ciphertext = cipher.doFinal(plaintext)
            encoded = try { byteArrayOf(1, KEY_ID_BYTES.toByte()) + keyId + byteArrayOf(IV_BYTES.toByte()) + iv + ciphertext }
                finally { iv.fill(0); ciphertext.fill(0) }
            val file = fileFor(hash)
            var output: FileOutputStream? = null
            try {
                writeAttempted = true
                output = file.startWrite()
                output.write(encoded)
                file.finishWrite(output)
                output = null
            } catch (failure: Exception) {
                output?.let(file::failWrite)
                throw failure
            }
            val committed = readBounded(file)
            try { check(MessageDigest.isEqual(encoded, committed)) { "Enrollment commit unavailable" } }
            finally { committed.fill(0) }
            deleteAliases(hash, selectedAlias)
        } catch (failure: Exception) {
            // Before writing, cleanup is safe. Once a write starts its outcome may be
            // ambiguous, so keep the new key recoverable until a later replace/delete.
            if (!writeAttempted && alias != null) keyStore.deleteEntry(alias)
            throw failure
        } finally {
            plaintext.fill(0); keyId.fill(0); encoded?.fill(0); associated?.fill(0)
        }
    }

    override fun delete(ownerId: String) = synchronized(PROCESS_LOCK) {
        changeEpoch++
        val hash = ownerHash(ownerId)
        val file = fileFor(hash)
        var failure: Exception? = null
        try { deleteAliases(hash, null) } catch (error: Exception) { failure = error }
        try {
            file.delete()
            variants(file).forEach { check(!it.exists() || it.delete()) { "Enrollment deletion incomplete" } }
            check(variants(file).none(File::exists)) { "Enrollment deletion incomplete" }
        } catch (error: Exception) { if (failure == null) failure = error }
        failure?.let { throw it }
        Unit
    }

    private fun fileFor(hash: String) = AtomicFile(File(directory, "$hash.bin"))
    private fun variants(file: AtomicFile) = listOf(file.baseFile, File(file.baseFile.path + ".bak"), File(file.baseFile.path + ".new"))
    private fun readBounded(file: AtomicFile): ByteArray = file.openRead().use { input ->
        val buffer = ByteArray(MAX_ENCRYPTED_BYTES + 1)
        try {
            var count = 0
            while (true) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read < 0) break
                count += read
                require(count <= MAX_ENCRYPTED_BYTES) { "Enrollment file too large" }
            }
            buffer.copyOf(count)
        } finally { buffer.fill(0) }
    }
    private fun generateKey(alias: String): SecretKey = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setRandomizedEncryptionRequired(true).build())
        generateKey()
    }
    private fun ownedAliases(hash: String): List<String> = keyStore.aliases().asSequence().filter { it.startsWith(prefix(hash)) }.toList()
    private fun deleteAliases(hash: String, keep: String?) {
        var failure: Exception? = null
        ownedAliases(hash).filter { it != keep }.forEach {
            try { keyStore.deleteEntry(it) } catch (error: Exception) { if (failure == null) failure = error }
        }
        failure?.let { throw it }
        check(ownedAliases(hash).all { it == keep }) { "Enrollment key cleanup incomplete" }
    }
    private fun prefix(hash: String) = "photo-mitra.enrollment.$hash."
    private fun aad(ownerId: String, keyId: ByteArray): ByteArray {
        val prefix = "PhotoMitra:enrollment:v1:$ownerId:".toByteArray(Charsets.UTF_8)
        return try { prefix + keyId } finally { prefix.fill(0) }
    }
    private fun ownerHash(ownerId: String): String {
        ShareLedger(ownerId)
        val bytes = ownerId.toByteArray(Charsets.UTF_8)
        return try {
            require(bytes.toString(Charsets.UTF_8) == ownerId) { "Invalid enrollment owner" }
            hex(MessageDigest.getInstance("SHA-256").digest(bytes))
        } finally { bytes.fill(0) }
    }
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    companion object {
        private val PROCESS_LOCK = Any()
        @Volatile internal var changeEpoch = 0L
            private set
        private const val KEY_ID_BYTES = 16
        private const val IV_BYTES = 12
        private const val HEADER_BYTES = 31
        private const val MAX_ENCRYPTED_BYTES = EnrollmentCodec.MAX_BYTES + 64
        private const val MAX_OWNER_KEYS = 16
    }
}
