package org.jeelunbound.photofriends.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

/** Bounded, offline pairing files. The two people authenticate the displayed file fingerprints in person. */
object FriendExchange {
    const val MAX_FILE_BYTES = 8192
    const val CONSENT = "offline-friend-reference-v1"
    private const val INVITE = 0x504d4901
    private const val REPLY = 0x504d5201
    private const val REPLY_WITH_WALLET = 0x504d5202
    private const val SIGNED = 0x504d5301
    private val random = SecureRandom()
    // MGF1 SHA-1 is the Android Keystore OAEP mask default on older supported Android versions.
    private val oaep = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)

    class Received(
        val id: String,
        val name: String,
        val reference: FriendReference,
        val invitationDigest: ByteArray,
        private val walletProof: EthereumDeviceProof? = null,
    ) {
        val walletAddress: String? get() = walletProof?.walletAddress
        val walletProofIssuedAt: Instant? get() = walletProof?.issuedAt
        val walletProofExpiresAt: Instant? get() = walletProof?.expiresAt
        fun requireFreshWalletProof(now: Instant) { walletProof?.verifyForDevice(id, now) }
        override fun toString() = "Received(redacted)"
    }

    fun id(publicKey: PublicKey): String = hex(digest(publicKey.encoded))
    fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    fun compareCode(file: ByteArray): String = hex(digest(file)).take(16).chunked(4).joinToString(" ")

    fun invite(recipient: PublicKey): ByteArray = packet {
        writeInt(INVITE)
        write(ByteArray(32).also(random::nextBytes))
        part(recipient.encoded)
    }

    fun recipient(invite: ByteArray): RSAPublicKey = readPacket(invite) {
        require(readInt() == INVITE)
        readNBytesExact(32)
        val key = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(part(640))) as RSAPublicKey
        require(key.modulus.bitLength() == 3072 && key.publicExponent == java.math.BigInteger.valueOf(65537L))
        key
    }

    fun reply(
        invite: ByteArray,
        signer: KeyPair,
        name: String,
        embedding: FaceEmbedding,
        acceptedAt: Instant,
        walletProof: EthereumDeviceProof? = null,
    ): ByteArray {
        val recipient = recipient(invite)
        val senderId = id(signer.public)
        walletProof?.verifyForDevice(senderId, acceptedAt)
        val enrollment = EnrollmentCodec.encode(EnrollmentRecord(senderId, embedding, EnrollmentConsent(CONSENT, acceptedAt)))
        val nameBytes = try { displayName(name).toByteArray(Charsets.UTF_8) }
            catch (error: Exception) { enrollment.fill(0); throw error }
        val content = try { packet {
            part(nameBytes); part(enrollment)
            if (walletProof != null) part(walletProof.encode())
        } }
            finally { nameBytes.fill(0); enrollment.fill(0) }
        val aes = ByteArray(32).also(random::nextBytes)
        try {
            val label = digest(invite)
            val iv = ByteArray(12).also(random::nextBytes)
            val encryption = Cipher.getInstance("AES/GCM/NoPadding")
            encryption.init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, iv))
            encryption.updateAAD(label)
            val ciphertext = encryption.doFinal(content)
            val keyWrap = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
            keyWrap.init(Cipher.ENCRYPT_MODE, recipient, oaep)
            val wrapped = keyWrap.doFinal(aes)
            val signed = packet {
                writeInt(if (walletProof == null) REPLY else REPLY_WITH_WALLET); write(label); part(signer.public.encoded); part(wrapped); write(iv); part(ciphertext)
            }
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(signer.private); update(signed); sign()
            }
            return packet { writeInt(SIGNED); part(signed); part(signature) }
        } finally { aes.fill(0); content.fill(0) }
    }

    fun open(file: ByteArray, recipient: KeyPair): Received = readPacket(file) {
        require(readInt() == SIGNED)
        val signed = part(MAX_FILE_BYTES)
        val signature = part(80)
        readPacket(signed) {
            val kind = readInt()
            require(kind == REPLY || kind == REPLY_WITH_WALLET)
            val label = readNBytesExact(32)
            val signer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(part(128))) as ECPublicKey
            require(signer.params.curve.field.fieldSize == 256)
            require(Signature.getInstance("SHA256withECDSA").run { initVerify(signer); update(signed); verify(signature) })
            val wrapped = part(384).also { require(it.size == 384) }
            val iv = readNBytesExact(12)
            val ciphertext = part(EnrollmentCodec.MAX_BYTES + 512 + EthereumDeviceProof.ENCODED_BYTES)
            val unwrap = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
            unwrap.init(Cipher.DECRYPT_MODE, recipient.private, oaep)
            val aes = unwrap.doFinal(wrapped)
            try {
                require(aes.size == 32)
                val decryption = Cipher.getInstance("AES/GCM/NoPadding")
                decryption.init(Cipher.DECRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, iv))
                decryption.updateAAD(label)
                val plain = decryption.doFinal(ciphertext)
                try {
                    readPacket(plain) {
                        val nameBytes = part(320)
                        val name = try {
                            val decoded = nameBytes.toString(Charsets.UTF_8)
                            require(decoded.toByteArray(Charsets.UTF_8).contentEquals(nameBytes))
                            displayName(decoded)
                        } finally { nameBytes.fill(0) }
                        val senderId = id(signer)
                        val encoded = part(EnrollmentCodec.MAX_BYTES)
                        val enrollment = try { EnrollmentCodec.decode(senderId, encoded) } finally { encoded.fill(0) }
                        require(enrollment.consent.version == CONSENT)
                        val proof = if (kind == REPLY_WITH_WALLET) {
                            EthereumDeviceProof.decode(part(EthereumDeviceProof.ENCODED_BYTES)).also {
                                it.verifyForDevice(senderId)
                            }
                        } else null
                        Received(senderId, name, FriendReference(senderId, enrollment.embedding), label, proof)
                    }
                } finally { plain.fill(0) }
            } finally { aes.fill(0) }
        }
    }

    fun displayName(value: String): String = SignupInputs.name(value).also {
        require(it.none { c -> Character.getType(c) == Character.FORMAT.toInt() || c == '\u2028' || c == '\u2029' })
    }

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    private fun packet(encode: DataOutputStream.() -> Unit): ByteArray {
        val bytes = object : ByteArrayOutputStream() { fun erase() = buf.fill(0) }
        return try {
            DataOutputStream(bytes).use { encode(it) }
            require(bytes.size() in 1..MAX_FILE_BYTES)
            bytes.toByteArray()
        } finally { bytes.erase() }
    }

    private fun <T> readPacket(bytes: ByteArray, decode: DataInputStream.() -> T): T {
        require(bytes.size in 1..MAX_FILE_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            decode(input).also { require(input.available() == 0) }
        }
    }

    private fun DataOutputStream.part(bytes: ByteArray) {
        require(bytes.size in 1..MAX_FILE_BYTES)
        writeShort(bytes.size); write(bytes)
    }
    private fun DataInputStream.part(max: Int): ByteArray {
        val length = readUnsignedShort()
        require(length in 1..max)
        return readNBytesExact(length)
    }
    private fun DataInputStream.readNBytesExact(size: Int): ByteArray {
        require(available() >= size)
        return ByteArray(size).also(::readFully)
    }
}
