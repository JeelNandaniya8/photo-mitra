package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import java.time.Instant
import org.web3j.utils.Numeric

/** Portable public certificate. Never contains a wallet key, portrait or face vector. */
class EthereumDeviceProof private constructor(
    private val challenge: EthereumIdentityChallenge,
    private val signatureHex: String,
) {
    val walletAddress: String get() = challenge.walletAddress
    val deviceKeyId: String get() = challenge.deviceKeyId
    val issuedAt: Instant get() = challenge.issuedAt
    val expiresAt: Instant get() = challenge.expiresAt

    /** Null freshAt checks a saved historical proof, without asserting present wallet control. */
    fun verifyForDevice(expectedDeviceKeyId: String, freshAt: Instant? = null) {
        require(deviceKeyId == expectedDeviceKeyId) { "Wallet proof belongs to another device" }
        EthereumIdentity.verify(challenge, signatureHex, freshAt ?: issuedAt)
    }

    fun encode(): ByteArray = ByteBuffer.allocate(ENCODED_BYTES).apply {
        putInt(MAGIC)
        put(Numeric.hexStringToByteArray(walletAddress))
        put(Numeric.hexStringToByteArray("0x$deviceKeyId"))
        put(Numeric.hexStringToByteArray(challenge.nonceHex))
        putLong(issuedAt.epochSecond)
        put(Numeric.hexStringToByteArray(signatureHex))
    }.array()

    override fun toString() = "EthereumDeviceProof(redacted)"

    companion object {
        const val ENCODED_BYTES = 161
        private const val MAGIC = 0x504d5701

        fun from(challenge: EthereumIdentityChallenge, signatureHex: String, now: Instant): EthereumDeviceProof {
            require(challenge.accountBinding == null) { "Account proof is local only" }
            EthereumIdentity.verify(challenge, signatureHex, now)
            return EthereumDeviceProof(challenge, signatureHex)
        }

        fun decode(encoded: ByteArray): EthereumDeviceProof {
            require(encoded.size == ENCODED_BYTES) { "Invalid wallet proof" }
            val input = ByteBuffer.wrap(encoded)
            require(input.int == MAGIC) { "Invalid wallet proof" }
            fun hex(size: Int) = Numeric.toHexString(ByteArray(size).also(input::get))
            val wallet = hex(20)
            val device = hex(32)
            val nonce = hex(32)
            val issuedAt = Instant.ofEpochSecond(input.long)
            val signature = hex(65)
            val challenge = EthereumIdentity.challenge(wallet, device, nonce, issuedAt)
            // Historical validation authenticates the signed fields. Fresh acceptance is separate.
            return from(challenge, signature, issuedAt)
        }
    }
}
