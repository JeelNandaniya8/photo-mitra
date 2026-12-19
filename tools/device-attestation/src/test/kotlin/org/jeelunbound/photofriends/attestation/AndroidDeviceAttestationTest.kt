package org.jeelunbound.photofriends.attestation

import java.math.BigInteger
import java.security.KeyPair
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.ConcurrentHashMap
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.jeelunbound.photofriends.core.ReferenceDevice
import org.jeelunbound.photofriends.core.ReferenceHpke
import org.junit.Assert.*
import org.junit.Test

class AndroidDeviceAttestationTest {
    private val baseline = Instant.parse("2026-12-01T00:00:00Z")
    private var now = baseline
    private val clock = object : Clock() {
        override fun instant() = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
    }
    private val fixture = FictionalAttestationCertificates(baseline)
    private val signing = fixture.keyPair()
    private val agreement = fixture.keyPair()
    private val rootKey = fixture.keyPair()
    private val app = "org.jeelunbound.photofriends"
    private val digest = ByteArray(32) { 11 }
    private val root = fixture.certificate("Fictional Root", rootKey, "Fictional Root", rootKey, 1, ca = true)
    private val status = AttestationRevocations(baseline, emptySet())
    private val pending = object : AttestationChallenges {
        private val records = ConcurrentHashMap<String, AttestationChallenge>()
        override fun insertIfAbsent(challenge: AttestationChallenge) = records.putIfAbsent(challenge.nonce, challenge) == null
        override fun find(nonce: String) = records[nonce]
        override fun consume(challenge: AttestationChallenge, now: Instant) =
            now < challenge.expiresAt && records.remove(challenge.nonce, challenge)
    }
    private val policy = AttestationPolicy(app, setOf(digest.hex()), 3, 120000, 202601, 20260101, 20260101)
    private val verifier = AndroidDeviceAttestation(setOf(root), policy, pending, clock)
    private val device = ReferenceDevice(
        "fictional", 1, ReferenceHpke.fingerprint(signing.public.encoded),
        ReferenceHpke.fingerprint(SubjectPublicKeyInfo.getInstance(agreement.public.encoded).publicKeyData.octets),
    )

    @Test fun bothAttestedKeysRequireExactApprovalAndFreshStatus() {
        val s = verifier.issue(device.uid, device.epoch, AttestedPurpose.SIGNING)
        val a = verifier.issue(device.uid, device.epoch, AttestedPurpose.KEY_AGREEMENT)
        val verifiedSigning = requireNotNull(verify(s))
        val verifiedAgreement = requireNotNull(verify(a))
        assertEquals(HardwareSecurityLevel.STRONGBOX, verifiedAgreement.securityLevel)
        assertTrue(verifier.permits(device, device, 31, verifiedSigning, verifiedAgreement, status))
        assertFalse(verifier.permits(device, device, 30, verifiedSigning, verifiedAgreement, status))
        assertFalse(verifier.permits(device, device.copy(epoch = 2), 36, verifiedSigning, verifiedAgreement, status))
        assertFalse(verifier.permits(device, device, 36, verifiedSigning, null, status))
        assertFalse(verifier.permits(device, device, 36, verifiedSigning, verifiedAgreement, null))
        assertFalse(verifier.permits(device, device, 36, verifiedSigning, verifiedAgreement, AttestationRevocations(now, setOf(root.serialNumber))))
        now = baseline.plusSeconds(86400)
        assertFalse(verifier.permits(device, device, 36, verifiedSigning, verifiedAgreement, AttestationRevocations(now, emptySet())))
    }

    @Test fun challengeRejectsAccountEpochPurposeMismatchExpiryAndReplay() {
        val challenge = verifier.issue(device.uid, device.epoch, AttestedPurpose.SIGNING)
        val other = verifier.issue(device.uid, device.epoch, AttestedPurpose.SIGNING)
        val chain = chain(challenge)
        assertNull(verifier.verify(device.copy(uid = "other"), challenge.purpose, challenge.nonce, chain, status))
        assertNull(verifier.verify(device.copy(epoch = 2), challenge.purpose, challenge.nonce, chain, status))
        assertNull(verifier.verify(device, AttestedPurpose.KEY_AGREEMENT, challenge.nonce, chain, status))
        assertNull(verifier.verify(device, other.purpose, other.nonce, chain, status))
        assertNotNull(verify(challenge))
        assertNull(verify(challenge))
        now = baseline.plusSeconds(300)
        assertNull(verify(other))
    }

    @Test fun rejectsUntrustedBrokenRevokedOrMalformedCertificatePaths() {
        val challenge = verifier.issue(device.uid, device.epoch, AttestedPurpose.SIGNING)
        val untrustedKey = fixture.keyPair()
        val untrusted = fixture.certificate("Fictional Root", untrustedKey, "Fictional Root", untrustedKey, 4, ca = true)
        val forged = fixture.certificate("Fictional Leaf", signing, "Fictional Root", untrustedKey, 2, fixture.claims(challenge))
        val chain = chain(challenge)
        assertNull(verifier.verify(device, challenge.purpose, challenge.nonce, listOf(forged.encoded, untrusted.encoded), status))
        assertNull(verifier.verify(device, challenge.purpose, challenge.nonce, listOf(forged.encoded, root.encoded), status))
        val issuer = fixture.keyPair()
        val issuerCert = fixture.certificate("Fictional Issuer", issuer, "Fictional Root", rootKey, 5, fixture.claims(challenge), ca = true)
        val leaf = fixture.certificate("Fictional Leaf", signing, "Fictional Issuer", issuer, 2, fixture.claims(challenge))
        assertNull(verifier.verify(device, challenge.purpose, challenge.nonce, listOf(leaf.encoded, issuerCert.encoded, root.encoded), status))
        assertNull(verifier.verify(device, challenge.purpose, challenge.nonce, listOf(chain.first() + 0.toByte(), chain.last()), status))
        assertNull(verify(challenge, AttestationRevocations(baseline, setOf(BigInteger.TWO))))
        assertNull(verify(challenge, AttestationRevocations(baseline.minusSeconds(86400), emptySet())))
        assertNotNull(verify(challenge))
    }

    @Test fun rejectsWrongKeyPurposeSoftwareBootPatchAndApplicationClaims() {
        val challenge = verifier.issue(device.uid, device.epoch, AttestedPurpose.KEY_AGREEMENT)
        fun reject(claims: ByteArray, subject: KeyPair = agreement) {
            val leaf = fixture.certificate("Fictional Leaf", subject, "Fictional Root", rootKey, 3, claims)
            assertNull(verifier.verify(device, challenge.purpose, challenge.nonce, listOf(leaf.encoded, root.encoded), status))
        }
        reject(fixture.claims(challenge), signing)
        reject(fixture.claims(challenge, purpose = 2))
        reject(fixture.claims(challenge, level = 0))
        reject(fixture.claims(challenge, locked = false))
        reject(fixture.claims(challenge, bootState = 2))
        reject(fixture.claims(challenge, os = 110000))
        reject(fixture.claims(challenge, patch = 202512))
        reject(fixture.claims(challenge, patch = 202613))
        reject(fixture.claims(challenge, packageName = "$app.debug"))
        reject(fixture.claims(challenge, appDigest = ByteArray(32)))
        reject(fixture.claims(challenge, duplicate = true))
        assertNotNull(verify(challenge))
    }

    private fun verify(challenge: AttestationChallenge, revocations: AttestationRevocations? = status) =
        verifier.verify(device, challenge.purpose, challenge.nonce, chain(challenge), revocations)

    private fun chain(challenge: AttestationChallenge): List<ByteArray> {
        val s = challenge.purpose == AttestedPurpose.SIGNING
        val leaf = fixture.certificate("Fictional Leaf", if (s) signing else agreement, "Fictional Root", rootKey,
            if (s) 2 else 3, fixture.claims(challenge))
        return listOf(leaf.encoded, root.encoded)
    }

}
