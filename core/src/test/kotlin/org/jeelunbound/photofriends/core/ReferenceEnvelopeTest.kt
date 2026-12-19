package org.jeelunbound.photofriends.core

import org.bouncycastle.crypto.hpke.HPKE
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ReferenceEnvelopeTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun appendixA31Base() {
        val hpke = HPKE(HPKE.mode_base, HPKE.kem_P256_SHA256, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM128)
        val r = hpke.deriveKeyPair(hex("668b37171f1072f3cf12ea8a236a45df23fc13b82af3609ad1e354f6ef817550"))
        val e = hpke.deriveKeyPair(hex("4270e54ffd08d79d5928020af4686d8f6b7d35dbe470265f1f5aa22816ce860e"))
        val info = "Ode on a Grecian Urn".toByteArray()
        val plain = "Beauty is truth, truth beauty".toByteArray()
        val sender = hpke.setupBaseS(r.public, info, e)
        assertArrayEquals(hex("04a92719c6195d5085104f469a8b9814d5838ff72b60501e2c4466e5e67b325ac98536d7b61a1af4b78e5b7f951c0900be863c403ce65c9bfcb9382657222d18c4"), sender.encapsulation)
        val receiver = hpke.setupBaseR(sender.encapsulation, r, info)
        listOf("5ad590bb8baa577f8619db35a36311226a896e7342a6d836d8b7bcd2f20b6c7f9076ac232e3ab2523f39513434",
            "fa6f037b47fc21826b610172ca9637e82d6e5801eb31cbd3748271affd4ecb06646e0329cbdf3c3cd655b28e82",
            "895cabfac50ce6c6eb02ffe6c048bf53b7f7be9a91fc559402cbc5b8dcaeb52b2ccc93e466c28fb55fed7a7fec").forEachIndexed { i, value ->
            val aad = "Count-$i".toByteArray()
            assertArrayEquals(hex(value), sender.seal(aad, plain))
            assertArrayEquals(plain, receiver.open(aad, hex(value)))
        }
    }

    @Test fun invalidP256PointsAreRejectedAtTheHpkeBoundary() {
        val privateKey = ReferenceHpke.generate()
        val info = "fictional-info".toByteArray()
        val aad = "fictional-aad".toByteArray()
        val plain = byteArrayOf(1)
        val notOnCurve = ByteArray(65).apply { this[0] = 4 }
        try {
            assertThrows(IllegalArgumentException::class.java) { ReferenceHpke.seal(notOnCurve, info, aad, plain) }
            val wire = ReferenceHpke.seal(ReferenceHpke.publicKey(privateKey), info, aad, plain)
            notOnCurve.copyInto(wire)
            assertThrows(IllegalArgumentException::class.java) { ReferenceHpke.open(privateKey, info, aad, wire) }
        } finally {
            privateKey.fill(0)
        }
    }

    @Test fun signedAddressedBoundedAndSingleUse() {
        val signer = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val a = signer.generateKeyPair(); val b = signer.generateKeyPair()
        val secret = ReferenceHpke.generate(); val pk = ReferenceHpke.publicKey(secret)
        val sender = ReferenceDevice("alice", 1, ReferenceHpke.fingerprint(a.public.encoded),
            ReferenceHpke.fingerprint(ReferenceHpke.publicKey(ReferenceHpke.generate())))
        val peer = ReferenceDevice("bob", 2, ReferenceHpke.fingerprint(b.public.encoded), ReferenceHpke.fingerprint(pk))
        val h = ReferenceHeader(sender, peer, UUID.randomUUID(), 1, UUID.randomUUID(), 2,
            UUID.randomUUID(), "fixture-model", UUID.randomUUID(), 100, 200)
        val plain = "synthetic".toByteArray()
        val wire = ReferenceEnvelope.seal(h, a.private, pk, plain)
        val seen = mutableSetOf<UUID>()
        val receipts = ReferenceReceipts { header, _ -> seen.add(header.message) }
        fun open(data: ByteArray = wire, header: ReferenceHeader = h, now: Long = 150) =
            ReferenceEnvelope.open(data, header, a.public, secret, now, receipts)
        listOf(h.copy(model = "other"), h.copy(message = UUID.randomUUID()), h.copy(reference = UUID.randomUUID()),
            h.copy(grantVersion = 3), h.copy(recipient = peer.copy(epoch = 3)), h.copy(sender = sender.copy(uid = "eve"))).forEach {
            assertThrows(Exception::class.java) { open(header = it) }
        }
        for (i in listOf(0, wire.size / 2, wire.lastIndex)) {
            assertThrows(Exception::class.java) { open(wire.clone().apply { this[i] = (this[i].toInt() xor 1).toByte() }) }
        }
        for (bad in listOf(wire.copyOf(wire.size - 1), wire + 0.toByte(), ByteArray(8193))) {
            assertThrows(Exception::class.java) { open(bad) }
        }
        for (time in listOf(99L, 200L)) assertThrows(Exception::class.java) { open(now = time) }
        assertThrows(Exception::class.java) { ReferenceEnvelope.open(wire, h, b.public, secret, 150, receipts) }
        assertThrows(Exception::class.java) { ReferenceEnvelope.open(wire, h, a.public, ReferenceHpke.generate(), 150, receipts) }
        assertTrue(seen.isEmpty()); assertArrayEquals(plain, open())
        assertThrows(Exception::class.java) { open() }
    }
}
