package org.jeelunbound.photofriends

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.core.EnrollmentConsent
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Only synthetic 128-value templates are created; no photographs or genuine biometrics are read. */
@RunWith(AndroidJUnit4::class)
class EncryptedEnrollmentStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun record(owner: String, model: String = "synthetic-private-model", basis: Int = 0) =
        EnrollmentRecord(owner, FaceEmbedding(model, FloatArray(128) { if (it == basis) 1f else 0f }),
            EnrollmentConsent("synthetic-local-consent", Instant.parse("2026-11-21T00:00:00Z")))
    private fun hash(owner: String) = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray()).joinToString("") { "%02x".format(it) }
    private fun file(owner: String) = File(context.noBackupFilesDir, "self-enrollment/${hash(owner)}.bin")
    private fun aliases(owner: String): List<String> = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        .aliases().asSequence().filter { it.startsWith("photo-mitra.enrollment.${hash(owner)}.") }.toList()

    @Test fun freshStoreRestoresConsentAndReplacementRotatesAndCleansTheKey() = withOwner { owner ->
        val store = EncryptedEnrollmentStore(context)
        assertNull(store.load(owner))
        store.replace(owner, record(owner))
        val oldAliases = aliases(owner)
        val before = file(owner).readBytes()
        assertEquals(1, oldAliases.size)
        assertFalse(before.toString(Charsets.ISO_8859_1).contains("synthetic-private-model"))
        val restored = EncryptedEnrollmentStore(context).load(owner)!!
        assertEquals(owner, restored.ownerId)
        assertEquals("synthetic-local-consent", restored.consent.version)
        assertEquals(Instant.parse("2026-11-21T00:00:00Z"), restored.consent.acceptedAt)
        store.replace(owner, record(owner, "replacement-model", 1))
        assertEquals(1, aliases(owner).size)
        assertTrue(aliases(owner).none { it in oldAliases })
        assertFalse(before.contentEquals(file(owner).readBytes()))
        assertEquals("replacement-model", EncryptedEnrollmentStore(context).load(owner)!!.modelVersion)
    }
    @Test fun corruptedOrTruncatedCiphertextFailsClosed() = withOwner { owner ->
        val store = EncryptedEnrollmentStore(context)
        store.replace(owner, record(owner))
        val bytes = file(owner).readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file(owner).writeBytes(bytes)
        assertThrows(Exception::class.java) { store.load(owner) }
        file(owner).writeBytes(bytes.copyOf(5))
        assertThrows(Exception::class.java) { store.load(owner) }
    }
    @Test fun keyLossDoesNotSilentlyResetAnExistingEnrollment() = withOwner { owner ->
        val store = EncryptedEnrollmentStore(context)
        store.replace(owner, record(owner))
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        aliases(owner).forEach(keyStore::deleteEntry)
        assertThrows(IllegalStateException::class.java) { store.load(owner) }
        store.delete(owner)
        assertNull(store.load(owner))
    }
    @Test fun anotherOwnerCannotSaveOrReadACopiedEnrollment() = withOwner { first -> withOwner { second ->
        val store = EncryptedEnrollmentStore(context)
        store.replace(first, record(first))
        assertThrows(IllegalArgumentException::class.java) { store.replace(second, record(first)) }
        file(second).writeBytes(file(first).readBytes())
        assertThrows(Exception::class.java) { store.load(second) }
        assertEquals(first, store.load(first)!!.ownerId)
    } }
    @Test fun deleteRemovesCiphertextVariantsAndAllOwnerKeys() = withOwner { owner ->
        val store = EncryptedEnrollmentStore(context)
        store.replace(owner, record(owner))
        val bytes = file(owner).readBytes()
        File(file(owner).path + ".bak").writeBytes(bytes)
        File(file(owner).path + ".new").writeBytes(bytes)
        store.delete(owner)
        assertFalse(file(owner).exists())
        assertFalse(File(file(owner).path + ".bak").exists())
        assertFalse(File(file(owner).path + ".new").exists())
        assertTrue(aliases(owner).isEmpty())
        assertNull(EncryptedEnrollmentStore(context).load(owner))
    }
    @Test fun twoStoreInstancesSerializeReplacementsWithoutDeletingTheActiveKey() = withOwner { owner ->
        val first = EncryptedEnrollmentStore(context); val second = EncryptedEnrollmentStore(context)
        val start = CountDownLatch(1); val workers = Executors.newFixedThreadPool(2)
        try {
            val tasks = listOf(
                workers.submit { start.await(); first.replace(owner, record(owner, "first-model")) },
                workers.submit { start.await(); second.replace(owner, record(owner, "second-model", 1)) },
            )
            start.countDown()
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }
            assertTrue(EncryptedEnrollmentStore(context).load(owner)!!.modelVersion in setOf("first-model", "second-model"))
            assertEquals(1, aliases(owner).size)
        } finally { workers.shutdownNow() }
    }
    @Test fun unfinishedInitialWriteIsNotReportedAsNoEnrollment() = withOwner { owner ->
        file(owner).parentFile!!.mkdirs()
        File(file(owner).path + ".new").writeBytes(byteArrayOf(1, 2, 3))
        val store = EncryptedEnrollmentStore(context)
        assertThrows(Exception::class.java) { store.load(owner) }
        store.delete(owner)
        assertNull(store.load(owner))
    }
    private fun withOwner(test: (String) -> Unit) {
        val owner = "enrollment-test-${UUID.randomUUID()}"
        try { test(owner) } finally { EncryptedEnrollmentStore(context).delete(owner) }
    }
}
