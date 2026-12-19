package org.jeelunbound.photofriends.core

import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class FriendExchangeTest {
    private val face = FaceEmbedding("synthetic-fixture", FloatArray(128) { if (it == 0) 1f else 0f })
    private val now = Instant.ofEpochSecond(100)

    @Test fun encryptedReplyRoundTripsWithSenderModelAndInviteBoundInside() {
        val invite = FriendExchange.invite(recipient.public)
        val file = FriendExchange.reply(invite, signer, "મિત્ર", face, now)
        val friend = FriendExchange.open(file, recipient)
        assertEquals("મિત્ર", friend.name)
        assertEquals(FriendExchange.id(signer.public), friend.id)
        assertEquals(friend.id, friend.reference.friendId)
        assertArrayEquals(FriendExchange.digest(invite), friend.invitationDigest)
        assertEquals(1.0, face.cosine(friend.reference.embedding), 0.00001)
        assertFalse(file.toString(Charsets.ISO_8859_1).contains("synthetic-fixture"))
        assertFalse(FriendExchange.invite(recipient.public).contentEquals(invite))
        assertTrue(FriendExchange.compareCode(file).matches(Regex("[0-9a-f]{4}( [0-9a-f]{4}){3}")))
    }

    @Test fun wrongDeviceAndTamperedOrAppendedBytesAreRejected() {
        val invite = FriendExchange.invite(recipient.public)
        val file = FriendExchange.reply(invite, signer, "Fixture", face, now)
        assertThrows(Exception::class.java) { FriendExchange.open(file, stranger) }
        for (index in listOf(0, 6, file.size / 2, file.lastIndex)) {
            val changed = file.clone().also { it[index] = (it[index].toInt() xor 1).toByte() }
            assertThrows(Exception::class.java) { FriendExchange.open(changed, recipient) }
        }
        assertThrows(Exception::class.java) { FriendExchange.open(file + 0.toByte(), recipient) }
        assertThrows(Exception::class.java) { FriendExchange.open(file.copyOf(18), recipient) }
    }

    @Test fun unexpectedFileKindOversizedInputsAndMisleadingNameAreRejected() {
        val invite = FriendExchange.invite(recipient.public)
        assertThrows(Exception::class.java) { FriendExchange.open(invite, recipient) }
        assertThrows(Exception::class.java) { FriendExchange.recipient(ByteArray(FriendExchange.MAX_FILE_BYTES + 1)) }
        assertThrows(Exception::class.java) { FriendExchange.recipient(invite + 0.toByte()) }
        assertThrows(Exception::class.java) { FriendExchange.reply(invite, signer, "A\u202eB", face, now) }
    }

    companion object {
        private fun rsa() = KeyPairGenerator.getInstance("RSA").run { initialize(3072); generateKeyPair() }
        private val recipient by lazy { rsa() }
        private val stranger by lazy { rsa() }
        private val signer by lazy {
            KeyPairGenerator.getInstance("EC").run { initialize(ECGenParameterSpec("secp256r1")); generateKeyPair() }
        }
    }
}
