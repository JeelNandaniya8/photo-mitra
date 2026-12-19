package org.jeelunbound.photofriends.core

import org.bouncycastle.crypto.hpke.HPKE
import java.security.MessageDigest

/** One fresh RFC 9180 Base context per message; no Tink key prefixes or application nonces. */
object ReferenceHpke {
    private fun suite() = HPKE(HPKE.mode_base, HPKE.kem_P256_SHA256, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM128)
    fun generate(): ByteArray = suite().run { serializePrivateKey(generatePrivateKey().private) }
    fun publicKey(secret: ByteArray): ByteArray = suite().run {
        require(secret.size == 32)
        serializePublicKey(deserializePrivateKey(secret, null).public)
    }
    fun seal(publicKey: ByteArray, info: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = suite().run {
        require(publicKey.size == 65 && publicKey[0] == 4.toByte() && plain.size <= 8192)
        val context = setupBaseS(deserializePublicKey(publicKey), info)
        context.encapsulation + context.seal(aad, plain)
    }
    fun open(secret: ByteArray, info: ByteArray, aad: ByteArray, wire: ByteArray): ByteArray = suite().run {
        require(secret.size == 32 && wire.size in 81..8273 && wire[0] == 4.toByte())
        val context = setupBaseR(wire.copyOfRange(0, 65), deserializePrivateKey(secret, null), info)
        context.open(aad, wire.copyOfRange(65, wire.size))
    }
    fun fingerprint(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }
}
