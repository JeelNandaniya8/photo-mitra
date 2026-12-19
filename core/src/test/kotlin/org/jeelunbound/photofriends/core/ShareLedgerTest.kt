package org.jeelunbound.photofriends.core

import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class ShareLedgerTest {
    private val now = Instant.parse("2026-11-19T12:00:00Z")
    private val first = (1..3).map { PhotoRevision("image-$it", "original") }
    private val newer = (4..5).map { PhotoRevision("image-$it", "original") }

    @Test fun `three shared photos stay hidden and only two new ones are pending after restore`() {
        val ledger = ShareLedger("rohan")
        ledger.markShared("rohan", "john", first, "share-1", now)
        val restored = ShareLedger.restore("rohan", ledger.snapshot("rohan"))
        assertEquals(newer, restored.pending("rohan", "john", first + newer))
    }

    @Test fun `sharing a group photo with John does not mark it shared with Mohan`() {
        val ledger = ShareLedger("rohan")
        ledger.markShared("rohan", "john", first, "share-1", now)
        assertEquals(first, ledger.pending("rohan", "mohan", first))
    }

    @Test fun `undo restores pending photos and is safe to repeat`() {
        val ledger = ShareLedger("rohan")
        ledger.markShared("rohan", "john", first, "share-1", now)
        assertEquals(3, ledger.undo("rohan", "share-1"))
        assertEquals(0, ledger.undo("rohan", "share-1"))
        assertEquals(first, ledger.pending("rohan", "john", first))
    }

    @Test fun `undoing an old operation preserves a newer resend`() {
        val ledger = ShareLedger("rohan")
        ledger.markShared("rohan", "john", first, "share-1", now)
        ledger.markShared("rohan", "john", first, "share-2", now.plusSeconds(1))
        assertEquals(0, ledger.undo("rohan", "share-1"))
        assertTrue(ledger.pending("rohan", "john", first).isEmpty())
    }

    @Test fun `operation retry is idempotent but cannot be rebound to another friend`() {
        val ledger = ShareLedger("rohan")
        val original = ledger.markShared("rohan", "john", first, "share-1", now)
        assertEquals(original, ledger.markShared("rohan", "john", first, "share-1", now.plusSeconds(8)))
        assertThrows(IllegalArgumentException::class.java) {
            ledger.markShared("rohan", "mohan", first, "share-1", now)
        }
    }

    @Test fun `other accounts cannot read mutate restore or undo another local ledger`() {
        val ledger = ShareLedger("rohan")
        assertThrows(IllegalArgumentException::class.java) { ledger.pending("john", "mohan", first) }
        assertThrows(IllegalArgumentException::class.java) {
            ledger.markShared("john", "mohan", first, "bad", now)
        }
        assertThrows(IllegalArgumentException::class.java) { ledger.undo("john", "bad") }
        assertThrows(IllegalArgumentException::class.java) {
            ShareLedger.restore("john", ledger.snapshot("rohan"))
        }
    }

    @Test fun `changed media revision is pending and duplicate candidates are deduplicated`() {
        val ledger = ShareLedger("rohan")
        ledger.markShared("rohan", "john", first, "share-1", now)
        val changed = first.first().copy(revision = "edited")
        assertEquals(listOf(changed), ledger.pending("rohan", "john", first + changed + changed))
    }

    @Test fun `corrupt restored entries and empty batches fail closed`() {
        val ledger = ShareLedger("rohan")
        assertThrows(IllegalArgumentException::class.java) {
            ledger.markShared("rohan", "john", emptyList(), "empty", now)
        }
        val forged = LedgerSnapshot("rohan", listOf(SharedEntry("john", first.first(), "missing", now)), emptyList())
        assertThrows(IllegalArgumentException::class.java) { ShareLedger.restore("rohan", forged) }
    }

    @Test fun `concurrent retries record a single operation without losing other photos`() {
        val ledger = ShareLedger("rohan")
        val executor = Executors.newFixedThreadPool(4)
        try {
            executor.invokeAll((1..40).map { index -> Callable {
                val photo = PhotoRevision("image-${index % 10}", "v1")
                ledger.markShared("rohan", "john", listOf(photo), "send-${index % 10}", now)
                ledger.snapshot("rohan")
            } }).forEach { it.get() }
            assertEquals(10, ledger.snapshot("rohan").entries.size)
            assertEquals(10, ledger.snapshot("rohan").operations.size)
        } finally {
            executor.shutdownNow()
        }
    }
}
