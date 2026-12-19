package org.jeelunbound.photofriends.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ShareFlowTest {
    private val now = Instant.parse("2026-11-19T12:00:00Z")
    private val photos = (1..3).map { PhotoRevision("image-$it", "v1") }

    private class MemoryStore : LedgerStore {
        var encoded = LedgerCodec.encode(ShareLedger("rohan").snapshot("rohan"))
        var writes = 0
        var failAtWrite: Int? = null
        override fun load(ownerId: String) = LedgerCodec.decode(ownerId, encoded)
        override fun save(ownerId: String, snapshot: LedgerSnapshot) {
            writes++
            if (writes == failAtWrite) error("Storage unavailable")
            encoded = LedgerCodec.encode(snapshot)
        }
        fun pending(photos: List<PhotoRevision>) = ShareLedger.restore("rohan", load("rohan"))
            .pending("rohan", "john", photos)
    }

    @Test fun `intent is durably recorded before handoff and undo survives a new controller`() {
        val store = MemoryStore()
        val result = ShareFlow("rohan", store).send("john", photos, "send", now) { selected ->
            assertEquals(photos, selected)
            assertTrue(store.pending(photos).isEmpty())
        }
        assertEquals(ShareResult.Opened("send"), result)
        assertEquals(ShareResult.NothingPending, ShareFlow("rohan", store).send("john", photos, "retry", now) {
            fail("Previously shared photos must not reopen the share menu")
        })
        assertEquals(3, ShareFlow("rohan", store).undo("send"))
        assertEquals(photos, store.pending(photos))
    }

    @Test fun `failed initial commit never launches an external app`() {
        val store = MemoryStore().also { it.failAtWrite = 1 }
        assertEquals(ShareResult.StorageUnavailable, ShareFlow("rohan", store).send("john", photos, "send", now) {
            fail("Share must not launch before durable recording")
        })
        assertEquals(photos, store.pending(photos))
    }

    @Test fun `failed handoff rolls back and leaves photos pending`() {
        val store = MemoryStore()
        assertEquals(ShareResult.HandoffUnavailable, ShareFlow("rohan", store).send("john", photos, "send", now) {
            error("No share target")
        })
        assertEquals(photos, store.pending(photos))
    }

    @Test fun `failed rollback returns a recoverable operation rather than claiming success`() {
        val store = MemoryStore().also { it.failAtWrite = 2 }
        assertEquals(ShareResult.RecoveryRequired("send"), ShareFlow("rohan", store).send("john", photos, "send", now) {
            error("No share target")
        })
        assertEquals(3, ShareFlow("rohan", store).undo("send"))
        assertEquals(photos, store.pending(photos))
    }

    @Test fun `unreadable history is not silently replaced with an empty ledger`() {
        val store = MemoryStore().also { it.encoded = byteArrayOf(0) }
        assertEquals(ShareResult.StorageUnavailable, ShareFlow("rohan", store).send("john", photos, "send", now) {
            fail("Corrupt storage must block sharing")
        })
        assertEquals(0, store.writes)
    }
}
