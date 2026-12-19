package org.jeelunbound.photofriends.attestation

import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.sec.SECObjectIdentifiers
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.crypto.ec.CustomNamedCurves
import org.jeelunbound.photofriends.core.ReferenceDevice
import org.jeelunbound.photofriends.core.ReferenceDeviceEligibility
import org.jeelunbound.photofriends.core.ReferenceDeviceEvidence
import org.jeelunbound.photofriends.core.ReferenceHpke
import org.jeelunbound.photofriends.core.ReferenceKeyProtection

enum class AttestedPurpose(internal val androidValue: Int) { SIGNING(2), KEY_AGREEMENT(6) }

data class AttestationChallenge(
    val nonce: String,
    val uid: String,
    val epoch: Long,
    val purpose: AttestedPurpose,
    val expiresAt: Instant,
)

/** Trusted server storage. Consume must atomically compare the entire record and enforce its deadline. */
interface AttestationChallenges {
    fun insertIfAbsent(challenge: AttestationChallenge): Boolean
    fun find(nonce: String): AttestationChallenge?
    fun consume(challenge: AttestationChallenge, now: Instant): Boolean
}

/** A complete, authenticated status-list snapshot supplied by the trusted server. */
class AttestationRevocations(val fetchedAt: Instant, deniedSerials: Set<BigInteger>) {
    private val deniedSerials = deniedSerials.toSet()

    internal fun allows(now: Instant, serials: Set<BigInteger>): Boolean =
        now >= fetchedAt && now < fetchedAt.plus(Duration.ofHours(24)) &&
            serials.none(deniedSerials::contains)
}

class AttestationPolicy(
    val packageName: String,
    signingDigests: Set<String>,
    val minimumAppVersion: Long,
    val minimumOsVersion: Int,
    val minimumOsPatch: Int,
    val minimumVendorPatch: Int,
    val minimumBootPatch: Int,
) {
    internal val signingDigests = signingDigests.toSet()

    init {
        require(packageName.isNotBlank() && minimumAppVersion > 0)
        require(this.signingDigests.isNotEmpty() && this.signingDigests.all { it.matches(SHA256) })
        require(minimumOsVersion >= 120000)
        require(validPatch(minimumOsPatch, false) && validPatch(minimumVendorPatch, true) && validPatch(minimumBootPatch, true))
    }
}

class VerifiedAndroidKey internal constructor(
    internal val issuer: AndroidDeviceAttestation,
    val device: ReferenceDevice,
    val purpose: AttestedPurpose,
    val securityLevel: HardwareSecurityLevel,
    internal val serials: Set<BigInteger>,
    internal val rootId: String,
    internal val verifiedAt: Instant,
    internal val validUntil: Instant,
)

enum class HardwareSecurityLevel { TEE, STRONGBOX }

/** Server-only verifier. Device and approval state come from the authenticated registration authority. */
class AndroidDeviceAttestation(
    trustedRoots: Set<X509Certificate>,
    private val policy: AttestationPolicy,
    private val challenges: AttestationChallenges,
    private val clock: Clock,
) {
    private val roots = trustedRoots.toSet()
    private val random = SecureRandom()

    init {
        require(roots.isNotEmpty() && roots.all { it.basicConstraints >= 0 })
    }

    /** Issue before key generation, after the server reserves an epoch for the authenticated account. */
    fun issue(uid: String, epoch: Long, purpose: AttestedPurpose): AttestationChallenge {
        require(uid.matches(Regex("[A-Za-z0-9_-]{1,128}")) && epoch > 0)
        val nonce = ByteArray(32).also(random::nextBytes).hex()
        val challenge = AttestationChallenge(nonce, uid, epoch, purpose, clock.instant().plusSeconds(300))
        check(challenges.insertIfAbsent(challenge))
        return challenge
    }

    fun verify(
        device: ReferenceDevice,
        purpose: AttestedPurpose,
        nonce: String,
        leafFirstDer: List<ByteArray>,
        revocations: AttestationRevocations?,
    ): VerifiedAndroidKey? {
        if (revocations == null || !nonce.matches(SHA256)) return null
        val now = clock.instant()
        val challenge = challenges.find(nonce) ?: return null
        if (challenge.nonce != nonce || challenge.uid != device.uid || challenge.epoch != device.epoch ||
            challenge.purpose != purpose ||
            now >= challenge.expiresAt || challenge.expiresAt > now.plusSeconds(300)
        ) return null

        val evidence = try {
            verifyChain(device, purpose, nonce, leafFirstDer, revocations, now)
        } catch (_: GeneralSecurityException) {
            return null
        } catch (_: IOException) {
            return null
        } catch (_: RuntimeException) {
            return null
        }
        val acceptedAt = clock.instant()
        if (acceptedAt < now || acceptedAt >= evidence.validUntil ||
            !revocations.allows(acceptedAt, evidence.serials) || !challenges.consume(challenge, acceptedAt)
        ) return null
        return evidence
    }

    fun permits(
        device: ReferenceDevice,
        approvedDevice: ReferenceDevice?,
        androidApi: Int,
        signing: VerifiedAndroidKey?,
        agreement: VerifiedAndroidKey?,
        revocations: AttestationRevocations?,
    ): Boolean {
        val now = clock.instant()
        if (revocations == null || signing == null || agreement == null ||
            signing.purpose != AttestedPurpose.SIGNING || agreement.purpose != AttestedPurpose.KEY_AGREEMENT
        ) return false
        if (listOf(signing, agreement).any {
                it.issuer !== this || it.device != device || now < it.verifiedAt || now >= it.validUntil || !revocations.allows(now, it.serials)
            }
        ) return false
        val hardware = ReferenceKeyProtection.HARDWARE_NON_EXPORTABLE
        return ReferenceDeviceEligibility.permits(device, approvedDevice, ReferenceDeviceEvidence(device, androidApi, hardware, hardware))
    }

    private fun verifyChain(
        device: ReferenceDevice,
        purpose: AttestedPurpose,
        nonce: String,
        der: List<ByteArray>,
        revocations: AttestationRevocations,
        now: Instant,
    ): VerifiedAndroidKey {
        require(der.size in 2..8 && der.all { it.size in 1..8192 })
        val factory = CertificateFactory.getInstance("X.509")
        val chain = der.map { bytes ->
            (factory.generateCertificate(bytes.inputStream()) as X509Certificate).also {
                require(it.encoded.contentEquals(bytes))
                it.checkValidity(Date.from(now))
            }
        }
        val root = chain.last()
        require(root in roots && chain.first().basicConstraints == -1 && chain.distinct().size == chain.size)
        val serials = chain.map { it.serialNumber }.toSet()
        require(serials.all { it.signum() > 0 } && revocations.allows(now, serials))
        val parameters = PKIXParameters(setOf(TrustAnchor(root, null))).apply {
            date = Date.from(now)
            // The Android attestation status list is enforced above, including for the trust anchor.
            isRevocationEnabled = false
        }
        CertPathValidator.getInstance("PKIX").validate(factory.generateCertPath(chain.dropLast(1)), parameters)
        require(chain.indices.filter { chain[it].getExtensionValue(KEY_ATTESTATION_OID) != null } == listOf(0))
        val provisioning = chain.indices.filter { chain[it].getExtensionValue(PROVISIONING_INFO_OID) != null }
        require(provisioning.isEmpty() || provisioning == listOf(1))

        val leaf = chain.first()
        val publicKey = leaf.publicKey.encoded
        val spki = SubjectPublicKeyInfo.getInstance(publicKey)
        require(spki.algorithm.algorithm == X9ObjectIdentifiers.id_ecPublicKey &&
            ASN1ObjectIdentifier.getInstance(spki.algorithm.parameters) == SECObjectIdentifiers.secp256r1)
        val point = spki.publicKeyData.octets
        require(point.size == 65 && point[0].toInt() == 4)
        val parsed = CustomNamedCurves.getByName("secp256r1").curve.decodePoint(point)
        require(!parsed.isInfinity && parsed.isValid)
        val expectedFingerprint = when (purpose) {
            AttestedPurpose.SIGNING -> device.signingId
            AttestedPurpose.KEY_AGREEMENT -> device.encryptionId
        }
        require(expectedFingerprint == ReferenceHpke.fingerprint(if (purpose == AttestedPurpose.SIGNING) publicKey else point))

        val level = verifyAndroidClaims(leaf.getExtensionValue(KEY_ATTESTATION_OID), nonce, purpose, policy)
        val validUntil = minOf(now.plus(Duration.ofHours(24)), chain.minOf { it.notAfter.toInstant() })
        return VerifiedAndroidKey(this, device, purpose, level, serials, ReferenceHpke.fingerprint(root.encoded), now, validUntil)
    }
}

internal val SHA256 = Regex("[0-9a-f]{64}")
internal const val KEY_ATTESTATION_OID = "1.3.6.1.4.1.11129.2.1.17"
private const val PROVISIONING_INFO_OID = "1.3.6.1.4.1.11129.2.1.30"
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
