package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class LedgerPersistenceTest {
    private val now = Instant.parse("2026-11-19T12:00:00Z")

    @Test fun `disk round trip preserves recipient history and undo across fresh instances`() {
        val file = Files.createTempFile("photo-ledger-test", ".bin")
        try {
            val ledger = ShareLedger("rohan")
            val photos = (1..3).map { PhotoRevision("image-$it", "v1") }
            ledger.markShared("rohan", "john", photos, "send", now)
            Files.write(file, LedgerCodec.encode(ledger.snapshot("rohan")))
            val restored = ShareLedger.restore("rohan", LedgerCodec.decode("rohan", Files.readAllBytes(file)))
            val newer = (4..5).map { PhotoRevision("image-$it", "v1") }
            assertEquals(newer, restored.pending("rohan", "john", photos + newer))
            assertEquals(photos, restored.pending("rohan", "mohan", photos))
            assertEquals(3, restored.undo("rohan", "send"))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun `wrong account truncation trailing data and invalid count fail closed`() {
        val bytes = LedgerCodec.encode(ShareLedger("rohan").snapshot("rohan"))
        assertThrows(IllegalArgumentException::class.java) { LedgerCodec.decode("john", bytes) }
        assertThrows(Exception::class.java) { LedgerCodec.decode("rohan", bytes.copyOf(6)) }
        assertThrows(IllegalArgumentException::class.java) { LedgerCodec.decode("rohan", bytes + byteArrayOf(0)) }
        val corrupt = bytes.clone()
        // Header + UTF length + the five ASCII owner bytes precede the operation count.
        ByteBuffer.wrap(corrupt).putInt(11, -1)
        assertThrows(IllegalArgumentException::class.java) { LedgerCodec.decode("rohan", corrupt) }
        assertThrows(IllegalArgumentException::class.java) {
            LedgerCodec.decode("rohan", ByteArray(LedgerCodec.MAX_BYTES + 1))
        }
    }
}
