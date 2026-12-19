package org.jeelunbound.photofriends.attestation

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Date
import org.bouncycastle.asn1.ASN1Boolean
import org.bouncycastle.asn1.ASN1Encodable
import org.bouncycastle.asn1.ASN1Enumerated
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERSet
import org.bouncycastle.asn1.DERTaggedObject
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.Time
import org.bouncycastle.asn1.x509.V3TBSCertificateGenerator
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo

internal class FictionalAttestationCertificates(private val baseline: Instant) {
    private val app = "org.jeelunbound.photofriends"
    private val digest = ByteArray(32) { 11 }

    fun claims(
        challenge: AttestationChallenge,
        purpose: Int = challenge.purpose.androidValue,
        level: Int = 2,
        locked: Boolean = true,
        bootState: Int = 0,
        os: Int = 130000,
        patch: Int = 202602,
        packageName: String = app,
        appDigest: ByteArray = digest,
        duplicate: Boolean = false,
    ): ByteArray {
        val packageEntry = seq(octets(packageName.toByteArray()), int(3))
        val appId = seq(DERSet(packageEntry), DERSet(octets(appDigest)))
        val software = seq(tag(709, octets(appId.encoded)))
        val boot = seq(octets(digest), ASN1Boolean.getInstance(locked), ASN1Enumerated(bootState), octets(digest))
        val hardware = mutableListOf(
            tag(1, DERSet(int(purpose))), tag(2, int(3)), tag(3, int(256)), tag(10, int(1)),
            tag(702, int(0)), tag(704, boot), tag(705, int(os)), tag(706, int(patch)),
            tag(718, int(20260201)), tag(719, int(20260201)),
        )
        if (duplicate) hardware.add(tag(719, int(20260201)))
        return seq(int(100), ASN1Enumerated(level), int(100), ASN1Enumerated(level),
            octets(challenge.nonce.chunked(2).map { it.toInt(16).toByte() }.toByteArray()), octets(byteArrayOf()),
            software, seq(*hardware.toTypedArray())).encoded
    }

    fun certificate(
        subject: String, subjectKey: KeyPair, issuer: String, issuerKey: KeyPair, serial: Int,
        claims: ByteArray? = null, ca: Boolean = false,
    ): X509Certificate {
        val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.ecdsa_with_SHA256)
        val tbs = V3TBSCertificateGenerator().apply {
            setSerialNumber(int(serial))
            setIssuer(X500Name("CN=$issuer"))
            setSubject(X500Name("CN=$subject"))
            setSubjectPublicKeyInfo(SubjectPublicKeyInfo.getInstance(subjectKey.public.encoded))
            setStartDate(Time(Date.from(baseline.minusSeconds(3600))))
            setEndDate(Time(Date.from(baseline.plusSeconds(172800))))
            setSignature(algorithm)
            setExtensions(ExtensionsGenerator().apply {
                addExtension(Extension.basicConstraints, true, BasicConstraints(ca))
                if (ca) addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign))
                if (claims != null) addExtension(ASN1ObjectIdentifier(KEY_ATTESTATION_OID), false, claims)
            }.generate())
        }.generateTBSCertificate()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(issuerKey.private)
            update(tbs.encoded)
            sign()
        }
        val der = seq(tbs, algorithm, DERBitString(signature)).encoded
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    fun keyPair() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private fun seq(vararg values: ASN1Encodable) = DERSequence(values)
    private fun tag(id: Int, value: ASN1Encodable) = DERTaggedObject(true, id, value)
    private fun int(value: Int) = ASN1Integer(value.toLong())
    private fun octets(value: ByteArray) = DEROctetString(value)
}

/** Test-only process. Only public certificates leave the fixture. */
fun main() {
    val fixture = FictionalAttestationCertificates(Instant.now())
    val roots = List(2) { fixture.keyPair() }
    val cns = List(2) { "Fictional Root ${it + 1}" }
    val certs = roots.indices.map { fixture.certificate(cns[it], roots[it], cns[it], roots[it], it + 1, ca = true) }
    val b64 = Base64.getEncoder()
    println(certs.joinToString(" ") { b64.encodeToString(it.encoded) })
    var serial = 100
    generateSequence(::readlnOrNull).forEach { command ->
        val (key, nonce, purpose, variant, rootIndex) = command.split(' ')
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(key)))
        val root = rootIndex.toInt()
        val challenge = AttestationChallenge(nonce, "fixture", 1, AttestedPurpose.valueOf(purpose), Instant.EPOCH)
        val claims = fixture.claims(challenge,
            packageName = if (variant == "wrong-app") "org.example.other" else "org.jeelunbound.photofriends",
            purpose = if (variant == "wrong-purpose") 1 else challenge.purpose.androidValue,
            locked = variant != "unlocked", level = if (variant == "software") 0 else 2)
        val cert = fixture.certificate("Fictional Leaf", KeyPair(publicKey, null), cns[root], roots[root], ++serial, claims)
        println(b64.encodeToString(cert.encoded))
    }
}
