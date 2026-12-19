package org.jeelunbound.photofriends

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.core.ShareLedger
import org.jeelunbound.photofriends.storage.EncryptedLedgerStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EncryptedLedgerStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val photos = (1..3).map { PhotoRevision("synthetic-image-$it", "v1") }

    @Test fun encryptedHistorySurvivesFreshStoreAndDoesNotContainPlaintext() = withOwner { owner, file, _ ->
        val ledger = ShareLedger(owner)
        ledger.markShared(owner, "test-john", photos, "test-send", Instant.EPOCH)
        EncryptedLedgerStore(context).save(owner, ledger.snapshot(owner))
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("synthetic-image"))
        val restored = ShareLedger.restore(owner, EncryptedLedgerStore(context).load(owner))
        val newer = listOf(PhotoRevision("new-4", "v1"), PhotoRevision("new-5", "v1"))
        assertEquals(newer, restored.pending(owner, "test-john", photos + newer))
        assertEquals(3, restored.undo(owner, "test-send"))
        EncryptedLedgerStore(context).save(owner, restored.snapshot(owner))
        assertEquals(photos, ShareLedger.restore(owner, EncryptedLedgerStore(context).load(owner)).pending(owner, "test-john", photos))
    }

    @Test fun modifiedCiphertextFailsClosed() = withOwner { owner, file, _ ->
        EncryptedLedgerStore(context).save(owner, ShareLedger(owner).snapshot(owner))
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)
        assertThrows(Exception::class.java) { EncryptedLedgerStore(context).load(owner) }
    }

    @Test fun missingKeyDoesNotSilentlyResetHistory() = withOwner { owner, _, alias ->
        EncryptedLedgerStore(context).save(owner, ShareLedger(owner).snapshot(owner))
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        assertThrows(IllegalStateException::class.java) { EncryptedLedgerStore(context).load(owner) }
    }

    private fun withOwner(test: (String, File, String) -> Unit) {
        val owner = "test-${UUID.randomUUID()}"
        val hash = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(context.noBackupFilesDir, "sharing-history/$hash.bin")
        val alias = "photo-friends.history.$hash"
        try { test(owner, file, alias) } finally {
            file.delete()
            File(file.path + ".bak").delete()
            File(file.path + ".new").delete()
            KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
        }
    }
}
