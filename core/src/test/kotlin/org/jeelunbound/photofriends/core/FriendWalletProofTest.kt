package org.jeelunbound.photofriends.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import java.security.spec.MGF1ParameterSpec
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder
import org.web3j.utils.Numeric
import org.junit.Assert.*
import org.junit.Test

/** Disposable generated keys and synthetic vectors only; no wallet or biometric fixture secrets. */
class FriendWalletProofTest {
    private val now = Instant.ofEpochSecond(1000)
    private val face = FaceEmbedding("synthetic-fixture", FloatArray(128) { if (it == 0) 1f else 0f })

    @Test fun recipientDecryptsAndChecksTheWalletForTheDeviceThatSignedTheReference() {
        val proof = proof(signer)
        val file = FriendExchange.reply(FriendExchange.invite(recipient.public), signer, "Friend", face, now, proof)
        val result = FriendExchange.open(file, recipient)
        assertEquals(proof.walletAddress, result.walletAddress)
        assertEquals(FriendExchange.id(signer.public), result.id)
        assertEquals(proof.issuedAt, result.walletProofIssuedAt)
        assertEquals(proof.expiresAt, result.walletProofExpiresAt)
        result.requireFreshWalletProof(now)
        assertFalse(file.toString(Charsets.ISO_8859_1).contains(proof.walletAddress))
        assertEquals("EthereumDeviceProof(redacted)", proof.toString())
        assertEquals("Received(redacted)", result.toString())
    }

    @Test fun aFreshPairRequiresAnUnexpiredProofButSavedHistoryCanStillBeRead() {
        val proof = proof(signer)
        val invite = FriendExchange.invite(recipient.public)
        val file = FriendExchange.reply(invite, signer, "Friend", face, now, proof)
        val historical = FriendExchange.open(file, recipient)
        historical.requireFreshWalletProof(proof.expiresAt.minusNanos(1))
        assertThrows(IllegalArgumentException::class.java) { historical.requireFreshWalletProof(proof.expiresAt) }
        assertThrows(IllegalArgumentException::class.java) {
            FriendExchange.reply(invite, signer, "Friend", face, proof.expiresAt, proof)
        }
        assertEquals(proof.walletAddress, FriendExchange.open(file, recipient).walletAddress)
    }

    @Test fun wrongDeviceAndWalletSignaturesFailBeforeAReplyCanBePrepared() {
        val wrongDevice = proof(otherSigner)
        assertThrows(IllegalArgumentException::class.java) {
            FriendExchange.reply(FriendExchange.invite(recipient.public), signer, "Friend", face, now, wrongDevice)
        }
        val wallet = Keys.createEcKeyPair()
        val request = request(wallet, signer)
        assertThrows(IllegalArgumentException::class.java) {
            EthereumDeviceProof.from(request, signature(Keys.createEcKeyPair(), request), now)
        }
    }

    @Test fun malformedAndChangedCertificatesAreRejectedInsteadOfBecomingUnsignedFriends() {
        val proof = proof(signer)
        val encoded = proof.encode()
        val decoded = EthereumDeviceProof.decode(encoded)
        assertEquals(proof.walletAddress, decoded.walletAddress)
        for (changed in listOf(encoded + 0.toByte(), encoded.copyOf(160), encoded.clone().apply { this[4] = (this[4].toInt() xor 1).toByte() })) {
            assertThrows(Exception::class.java) { EthereumDeviceProof.decode(changed) }
        }
        val malformed = encoded.clone().apply { fill(0, size - 65, size) }
        val invite = FriendExchange.invite(recipient.public)
        assertThrows(Exception::class.java) { FriendExchange.open(rawReply(invite, malformed), recipient) }
        assertThrows(Exception::class.java) { FriendExchange.open(rawReply(invite, proof(otherSigner).encode()), recipient) }
        assertThrows(Exception::class.java) { FriendExchange.open(rawReply(invite, null), recipient) }
        assertThrows(Exception::class.java) { FriendExchange.open(rawReply(invite, proof.encode(), 0x504d5201), recipient) }
    }

    @Test fun legacyRepliesRemainReadableAndNeverClaimAWallet() {
        val file = FriendExchange.reply(FriendExchange.invite(recipient.public), signer, "Old friend", face, now)
        val result = FriendExchange.open(file, recipient)
        assertNull(result.walletAddress)
        assertNull(result.walletProofExpiresAt)
        result.requireFreshWalletProof(now.plusSeconds(9000))
    }

    private fun request(wallet: ECKeyPair, device: KeyPair) = EthereumIdentity.challenge(
        "0x" + Keys.getAddress(wallet.publicKey), FriendExchange.id(device.public), "ab".repeat(32), now,
    )
    private fun proof(device: KeyPair): EthereumDeviceProof {
        val wallet = Keys.createEcKeyPair()
        val request = request(wallet, device)
        return EthereumDeviceProof.from(request, signature(wallet, request), now)
    }
    private fun signature(wallet: ECKeyPair, request: EthereumIdentityChallenge): String {
        val result = Sign.signMessage(StructuredDataEncoder(request.typedDataJson).hashStructuredData(), wallet, false)
        return Numeric.toHexString(result.r + result.s + result.v)
    }

    /** Valid device signature/encryption with deliberately invalid wallet content exercises the untrusted decoder. */
    private fun rawReply(invite: ByteArray, proof: ByteArray?, kind: Int = 0x504d5202): ByteArray {
        val sender = FriendExchange.id(signer.public)
        val enrollment = EnrollmentCodec.encode(EnrollmentRecord(sender, face, EnrollmentConsent(FriendExchange.CONSENT, now)))
        val content = packet { part("Friend".toByteArray()); part(enrollment); if (proof != null) part(proof) }
        val aes = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            val label = FriendExchange.digest(invite)
            val iv = ByteArray(12).also(SecureRandom()::nextBytes)
            val encrypted = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(aes, "AES"), GCMParameterSpec(128, iv))
                updateAAD(label); doFinal(content)
            }
            val wrapped = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding").run {
                init(Cipher.ENCRYPT_MODE, recipient.public, OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
                doFinal(aes)
            }
            val signed = packet { writeInt(kind); write(label); part(signer.public.encoded); part(wrapped); write(iv); part(encrypted) }
            val signature = Signature.getInstance("SHA256withECDSA").run { initSign(signer.private); update(signed); sign() }
            return packet { writeInt(0x504d5301); part(signed); part(signature) }
        } finally { aes.fill(0); enrollment.fill(0); content.fill(0) }
    }
    private fun packet(action: DataOutputStream.() -> Unit): ByteArray = ByteArrayOutputStream().use { output ->
        DataOutputStream(output).use { action(it) }; output.toByteArray()
    }
    private fun DataOutputStream.part(value: ByteArray) { writeShort(value.size); write(value) }

    companion object {
        private val recipient by lazy { KeyPairGenerator.getInstance("RSA").run { initialize(3072); generateKeyPair() } }
        private fun ec() = KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        private val signer by lazy { ec() }
        private val otherSigner by lazy { ec() }
    }
}
