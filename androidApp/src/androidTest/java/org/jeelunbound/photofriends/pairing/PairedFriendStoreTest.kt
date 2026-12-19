package org.jeelunbound.photofriends.pairing

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyStore
import java.util.UUID
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.core.FriendExchange
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

internal object PairedFriendTestDevices {
    fun clear(context: Context, namespace: String) {
        require(namespace.matches(Regex("test[a-zA-Z0-9]{1,60}")))
        SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "pairing-$namespace.db"))
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            aliases().asSequence().filter { it.startsWith("photo-mitra.pairing.$namespace.") }.toList().forEach(::deleteEntry)
        }
    }
}

@RunWith(AndroidJUnit4::class)
class PairedFriendStoreTest {
    @Test fun approvedKeystoreReplySurvivesReopeningAndRemovalRejectsReplay() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val seed = UUID.randomUUID().toString().replace("-", "")
        val ownerNamespace = "testOwner" + seed
        val senderNamespace = "testSender" + seed
        try {
            val a = PairedFriendStore(context, ownerNamespace)
            val b = PairedFriendStore(context, senderNamespace)
            val face = FaceEmbedding(OpenCvFaceAnalyzer.MODEL_VERSION, FloatArray(128) { if (it == 3) 1f else 0f })
            val old = a.createInvitation()
            val current = a.createInvitation()
            assertThrows(Exception::class.java) { a.makeReply(current, "Self", face) }
            val staleReply = b.makeReply(old, "Test friend", face)
            assertThrows(Exception::class.java) { a.inspect(staleReply) }
            val reply = b.makeReply(current, "Test friend", face)
            assertEquals("Test friend", a.inspect(reply).name)
            assertTrue(a.friends().isEmpty())
            assertThrows(Exception::class.java) { a.accept(reply, "wrong") }
            val added = a.accept(reply, FriendExchange.compareCode(reply))
            assertEquals(b.ownerId(), added.id)
            val reopened = PairedFriendStore(context, ownerNamespace)
            assertEquals(listOf("Test friend"), reopened.friends().map { it.name })
            assertEquals(mapOf(added.id to added.revision), reopened.revisions())
            assertThrows(Exception::class.java) { a.accept(reply, FriendExchange.compareCode(reply)) }
            val replacement = b.makeReply(a.createInvitation(), "New name", face)
            val updated = a.accept(replacement, FriendExchange.compareCode(replacement))
            assertNotEquals(added.revision, updated.revision)
            assertEquals(listOf("New name"), a.friends().map { it.name })
            a.remove(added.id)
            assertTrue(a.friends().isEmpty())
            assertTrue(a.revisions().isEmpty())
            assertThrows(Exception::class.java) { a.accept(replacement, FriendExchange.compareCode(replacement)) }
        } finally {
            PairedFriendTestDevices.clear(context, ownerNamespace)
            PairedFriendTestDevices.clear(context, senderNamespace)
        }
    }
}
