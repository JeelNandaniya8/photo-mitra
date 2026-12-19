package org.jeelunbound.photofriends.core

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.UUID
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.DERSequence

// Only the fixed deterministic CBOR subset used by this protocol. There is no recursive decoder.
private class Encoding : ByteArrayOutputStream() {
    fun head(major: Int, n: Long) {
        require(n >= 0)
        val width = when { n < 24 -> 0; n <= 255 -> 1; n <= 65535 -> 2; n <= 0xffffffffL -> 4; else -> 8 }
        write(major * 32 + when (width) { 0 -> n.toInt(); 1 -> 24; 2 -> 25; 4 -> 26; else -> 27 })
        for (i in width - 1 downTo 0) write((n ushr (8 * i)).toInt())
    }
    fun blob(b: ByteArray) { head(2, b.size.toLong()); write(b) }
    fun text(s: String) { val b = s.toByteArray(); head(3, b.size.toLong()); write(b) }
}
private fun encode(f: Encoding.() -> Unit) = Encoding().apply(f).toByteArray()

private class Reader(private val bytes: ByteArray) {
    private var offset = 0
    private fun next(): Int { require(offset < bytes.size); return bytes[offset++].toInt() and 255 }
    fun exact(octet: Int) = require(next() == octet)
    fun blob(): ByteArray {
        val tag = next()
        require(tag in 0x40..0x59)
        val n = when (tag) {
            0x59 -> (next() * 256 + next()).also { require(it >= 256) }
            0x58 -> next().also { require(it >= 24) }
            else -> tag - 0x40
        }
        require(n <= bytes.size - offset)
        return bytes.copyOfRange(offset, offset + n).also { offset += n }
    }
    fun end() = require(offset == bytes.size)
}

data class ReferenceDevice(val uid: String, val epoch: Long, val signingId: String, val encryptionId: String) {
    init {
        require(uid.matches(Regex("[A-Za-z0-9_-]{1,128}")) && epoch > 0)
        require(listOf(signingId, encryptionId).all { it.matches(Regex("[0-9a-f]{64}")) })
    }
}

/** Supplied independently by the current authorization and pin store, never learned from the packet. */
data class ReferenceHeader(
    val sender: ReferenceDevice, val recipient: ReferenceDevice, val relationship: UUID, val relationshipVersion: Long,
    val grant: UUID, val grantVersion: Long, val reference: UUID, val model: String, val message: UUID,
    val issued: Long, val expires: Long,
) {
    init {
        require(sender.uid != recipient.uid && relationshipVersion > 0 && grantVersion > 0)
        require(model.matches(Regex("[A-Za-z0-9._-]{1,96}")))
        require(issued >= 0 && expires > issued && expires - issued <= 604800)
    }
    internal fun bytes() = encode {
        head(4, 13); text("photo-mitra.reference"); head(0, 1)
        for (device in listOf(sender, recipient)) {
            head(4, 4); text(device.uid); head(0, device.epoch); text(device.signingId); text(device.encryptionId)
        }
        text(relationship.toString()); head(0, relationshipVersion); text(grant.toString()); head(0, grantVersion)
        text(reference.toString()); text(model); text(message.toString()); head(0, issued); head(0, expires)
    }
}

fun interface ReferenceReceipts {
    /** Atomic, durable insert-if-absent, failing closed if storage is exhausted. */
    fun consume(header: ReferenceHeader, trustedNow: Long): Boolean
}

object ReferenceEnvelope {
    private val protected = byteArrayOf(0xa1.toByte(), 1, 0x26) // {1: -7}, ES256
    private val domain = "photo-mitra.reference.hpke.v1".toByteArray()
    private fun signatureInput(body: ByteArray) = encode {
        head(4, 4); text("Signature1"); blob(protected); blob(byteArrayOf()); blob(body)
    }
    private fun scalar(n: BigInteger): ByteArray {
        require(n.signum() > 0 && n.bitLength() <= 256)
        val bytes = n.toByteArray().takeLast(32).toByteArray()
        return ByteArray(32 - bytes.size) + bytes
    }
    fun seal(header: ReferenceHeader, signing: PrivateKey, peer: ByteArray, synthetic: ByteArray): ByteArray {
        require(synthetic.size in 1..6144 && ReferenceHpke.fingerprint(peer) == header.recipient.encryptionId)
        val metadata = header.bytes()
        val wire = ReferenceHpke.seal(peer, domain + metadata, metadata, synthetic)
        val body = encode { head(4, 3); blob(metadata); blob(wire.copyOfRange(0, 65)); blob(wire.copyOfRange(65, wire.size)) }
        val der = Signature.getInstance("SHA256withECDSA").run { initSign(signing); update(signatureInput(body)); sign() }
        val pair = ASN1Sequence.getInstance(der)
        val sig = scalar(ASN1Integer.getInstance(pair.getObjectAt(0)).value) + scalar(ASN1Integer.getInstance(pair.getObjectAt(1)).value)
        return encode { head(4, 4); blob(protected); write(0xa0); blob(body); blob(sig) }.also { require(it.size <= 8192) }
    }
    fun open(wire: ByteArray, expected: ReferenceHeader, senderPin: PublicKey, secret: ByteArray,
             trustedNow: Long, receipts: ReferenceReceipts): ByteArray {
        require(wire.size in 1..8192 && trustedNow in expected.issued until expected.expires)
        require(ReferenceHpke.fingerprint(senderPin.encoded) == expected.sender.signingId)
        require(ReferenceHpke.fingerprint(ReferenceHpke.publicKey(secret)) == expected.recipient.encryptionId)
        val reader = Reader(wire)
        reader.exact(0x84); require(reader.blob().contentEquals(protected)); reader.exact(0xa0)
        val body = reader.blob(); val sig = reader.blob(); reader.end()
        require(sig.size == 64)
        val der = DERSequence(arrayOf(ASN1Integer(BigInteger(1, sig.copyOfRange(0, 32))),
            ASN1Integer(BigInteger(1, sig.copyOfRange(32, 64))))).encoded
        require(Signature.getInstance("SHA256withECDSA").run { initVerify(senderPin); update(signatureInput(body)); verify(der) })
        val parts = Reader(body); parts.exact(0x83)
        val metadata = parts.blob(); require(metadata.contentEquals(expected.bytes()))
        val enc = parts.blob(); val cipher = parts.blob(); parts.end()
        require(enc.size == 65 && cipher.size in 17..6160)
        val plain = ReferenceHpke.open(secret, domain + metadata, metadata, enc + cipher)
        try {
            require(receipts.consume(expected, trustedNow))
            return plain
        } catch (failure: Exception) {
            plain.fill(0)
            throw failure
        }
    }
}
