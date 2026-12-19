package org.jeelunbound.photofriends.attestation

import java.math.BigInteger
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Instant
import java.util.Base64
import org.jeelunbound.photofriends.core.ReferenceDevice

/** One bounded request over a private process pipe. The caller owns the durable transaction. */
fun main() {
    val verdict = runCatching { verifyRegistration(System.`in`.readNBytes(1024 * 1024 + 1)) }.getOrNull()
    println(verdict ?: "DENIED")
}

private fun verifyRegistration(input: ByteArray): String? {
    require(input.size <= 1024 * 1024 && input.all { it == 10.toByte() || it in 32..126 })
    val lines = input.toString(Charsets.US_ASCII).lineSequence().iterator()
    fun next() = lines.next()
    fun certificateBytes(): ByteArray {
        val value = next()
        require(value.length <= 10924)
        val bytes = Base64.getDecoder().decode(value)
        require(bytes.size in 1..8192 && Base64.getEncoder().encodeToString(bytes) == value)
        return bytes
    }
    fun certificates(bounds: IntRange) = List(next().toInt().also { require(it in bounds) }) { certificateBytes() }
    require(next() == "PM-ATTEST-V1")
    val device = ReferenceDevice(next(), next().toLong(), next(), next())
    val expires = Instant.ofEpochMilli(next().toLong())
    val signing = AttestationChallenge(next(), device.uid, device.epoch, AttestedPurpose.SIGNING, expires)
    val agreement = AttestationChallenge(next(), device.uid, device.epoch, AttestedPurpose.KEY_AGREEMENT, expires)
    require(signing.nonce != agreement.nonce)
    val policy = AttestationPolicy(next(), next().split(',').toSet(), next().toLong(),
        next().toInt(), next().toInt(), next().toInt(), next().toInt())
    val factory = CertificateFactory.getInstance("X.509")
    val roots = certificates(1..4).map { bytes ->
        (factory.generateCertificate(bytes.inputStream()) as X509Certificate).also { require(it.encoded.contentEquals(bytes)) }
    }.toSet()
    val fetchedAt = Instant.ofEpochMilli(next().toLong())
    val deniedSerials = List(next().toInt().also { require(it in 0..8192) }) {
        BigInteger(next().also { require(it.matches(Regex("[1-9a-f][0-9a-f]{0,39}"))) }, 16)
    }.toSet()
    val signingChain = certificates(2..8)
    val agreementChain = certificates(2..8)
    require(!lines.hasNext())
    val pending = mutableMapOf(signing.nonce to signing, agreement.nonce to agreement)
    val attempt = object : AttestationChallenges {
        override fun insertIfAbsent(challenge: AttestationChallenge) = error("Challenges are issued by the authority")
        override fun find(nonce: String) = pending[nonce]
        override fun consume(challenge: AttestationChallenge, now: Instant) =
            now < challenge.expiresAt && pending.remove(challenge.nonce, challenge)
    }
    val status = AttestationRevocations(fetchedAt, deniedSerials)
    val verifier = AndroidDeviceAttestation(roots, policy, attempt, Clock.systemUTC())
    val s = verifier.verify(device, signing.purpose, signing.nonce, signingChain, status) ?: return null
    val a = verifier.verify(device, agreement.purpose, agreement.nonce, agreementChain, status) ?: return null
    // The certificate policy requires Android 12 or newer. This is candidate evidence only.
    if (!verifier.permits(device, device, 31, s, a, status)) return null
    return listOf("VERIFIED", minOf(s.validUntil, a.validUntil).toEpochMilli(),
        setOf(s.rootId, a.rootId).joinToString(","), (s.serials + a.serials).joinToString(",") { it.toString(16) },
        s.securityLevel.name, a.securityLevel.name).joinToString(" ")
}
