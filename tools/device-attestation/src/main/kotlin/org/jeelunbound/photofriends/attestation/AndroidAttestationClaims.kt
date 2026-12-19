package org.jeelunbound.photofriends.attestation

import java.time.LocalDate
import java.time.YearMonth
import org.bouncycastle.asn1.ASN1Boolean
import org.bouncycastle.asn1.ASN1Enumerated
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1Set
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.BERTags

internal fun verifyAndroidClaims(
    extension: ByteArray,
    nonce: String,
    purpose: AttestedPurpose,
    policy: AttestationPolicy,
): HardwareSecurityLevel {
    val description = sequence(octets(ASN1Primitive.fromByteArray(extension)), 8)
    // KeyMint attestation starts at schema version 100 on Android 12.
    require(integer(description[0]) >= 100 && integer(description[2]) >= 100)
    val attestationLevel = hardwareLevel(description[1])
    val keyLevel = hardwareLevel(description[3])
    require(attestationLevel == keyLevel && octets(description[4]).hex() == nonce)
    octets(description[5]) // Unique ID is unused.
    val software = authorizations(description[6])
    val hardware = authorizations(description[7])
    val requiredHardware = setOf(1, 2, 3, 10, 702, 704, 705, 706, 718, 719)
    require(hardware.keys.containsAll(requiredHardware) && requiredHardware.none(software::containsKey))
    require(600 !in hardware && 600 !in software) // allApplications
    val purposes = ASN1Set.getInstance(hardware.getValue(1))
    require(purposes.size() == 1 && integer(purposes.getObjectAt(0)) == purpose.androidValue)
    require(integer(hardware.getValue(2)) == 3 && integer(hardware.getValue(3)) == 256) // EC-256
    require(integer(hardware.getValue(10)) == 1 && integer(hardware.getValue(702)) == 0) // P-256, generated

    val boot = sequence(hardware.getValue(704), 4)
    require(octets(boot[0]).nonzeroBootValue() && ASN1Boolean.getInstance(boot[1]).isTrue &&
        ASN1Enumerated.getInstance(boot[2]).intValueExact() == 0 && octets(boot[3]).nonzeroBootValue())
    require(integer(hardware.getValue(705)) >= policy.minimumOsVersion)
    requirePatch(hardware.getValue(706), policy.minimumOsPatch, fullDate = false)
    requirePatch(hardware.getValue(718), policy.minimumVendorPatch, fullDate = true)
    requirePatch(hardware.getValue(719), policy.minimumBootPatch, fullDate = true)

    require((709 in software) xor (709 in hardware))
    val application = sequence(octets(software[709] ?: hardware.getValue(709)), 2)
    val packages = ASN1Set.getInstance(application[0])
    require(packages.size() == 1)
    val entry = sequence(packages.getObjectAt(0), 2)
    require(octets(entry[0]).contentEquals(policy.packageName.toByteArray(Charsets.UTF_8)))
    require(ASN1Integer.getInstance(entry[1]).longValueExact() >= policy.minimumAppVersion)
    val signatures = ASN1Set.getInstance(application[1])
    val digests = signatures.map { octets(it).also { bytes -> require(bytes.size == 32) }.hex() }.toSet()
    require(digests == policy.signingDigests && signatures.size() == digests.size)
    return keyLevel
}

private fun hardwareLevel(value: Any): HardwareSecurityLevel = when (ASN1Enumerated.getInstance(value).intValueExact()) {
    1 -> HardwareSecurityLevel.TEE
    2 -> HardwareSecurityLevel.STRONGBOX
    else -> throw IllegalArgumentException("Unsupported attestation security level")
}

private fun authorizations(value: Any): Map<Int, ASN1Primitive> = buildMap {
    for (element in ASN1Sequence.getInstance(value)) {
        val tag = ASN1TaggedObject.getInstance(element)
        require(tag.tagClass == BERTags.CONTEXT_SPECIFIC && tag.isExplicit && !containsKey(tag.tagNo))
        put(tag.tagNo, tag.explicitBaseObject.toASN1Primitive())
    }
}

private fun sequence(value: Any, size: Int): List<ASN1Primitive> {
    val parsed = ASN1Sequence.getInstance(if (value is ByteArray) ASN1Primitive.fromByteArray(value) else value)
    require(parsed.size() == size)
    return parsed.map { it.toASN1Primitive() }
}

private fun integer(value: Any): Int = ASN1Integer.getInstance(value).intValueExact()
private fun octets(value: Any): ByteArray = ASN1OctetString.getInstance(value).octets
private fun ByteArray.nonzeroBootValue() = size in 32..64 && any { it != 0.toByte() }

private fun requirePatch(value: Any, minimum: Int, fullDate: Boolean) {
    val patch = integer(value)
    require(patch >= minimum && validPatch(patch, fullDate))
}

internal fun validPatch(value: Int, fullDate: Boolean): Boolean = try {
    if (fullDate) {
        LocalDate.of(value / 10000, value / 100 % 100, value % 100).year in 2000..9999
    } else {
        YearMonth.of(value / 100, value % 100).year in 2000..9999
    }
} catch (_: java.time.DateTimeException) {
    false
}
