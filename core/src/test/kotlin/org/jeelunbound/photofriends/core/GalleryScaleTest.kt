package org.jeelunbound.photofriends.core

import org.junit.Assert.*
import org.junit.Test

class GalleryScaleTest {
    @Test fun metadataPagesAndRepeatPlan() {
        val owner = "fixture"
        val planner = GalleryIndexPlanner()
        val ledger = ShareLedger(owner)
        for (size in listOf(100, 1000, 5000, 10000, 20000, 20100)) {
            val input = List(size) { PhotoRevision("photo-$it", "v1") }
            val budget = GalleryPageBudget()
            val start = System.nanoTime()
            val rows = arrayListOf<PhotoRevision>()
            var offset = 0
            var first = 0L
            while (offset < size && budget.remaining > 0) {
                val count = minOf(if (offset == 0) 8 else 32, budget.remaining, size - offset)
                rows.addAll(budget.admit(input.subList(offset, offset + count), PhotoRevision::mediaId))
                if (offset == 0) first = System.nanoTime() - start
                offset += count
            }
            val listed = System.nanoTime()
            assertEquals(minOf(size, 20000), rows.size)
            val partial = offset < size
            val listing = GalleryListing(rows, "gallery", if (partial) GalleryListingKind.PAGE else GalleryListingKind.COMPLETE)
            val cache = GalleryIndexSnapshot(owner, "gallery", rows.take(4096).map { IndexedPhoto(it, "model") })
            val plan = planner.plan(owner, cache, listing, "model")
            val planned = System.nanoTime()
            assertEquals(minOf(4096, size), plan.retain.size)
            assertEquals(rows.size - plan.retain.size, plan.toScan.size)
            val friends = listOf("one", "two", "three")
            for (photo in rows) for (friend in friends) check(ledger.isPending(owner, friend, photo))
            println("META rows=$size partial=$partial firstUs=${first/1000} listUs=${(listed-start)/1000} planUs=${(planned-listed)/1000} ledger3Us=${(System.nanoTime()-planned)/1000} retained=${plan.retain.size}")
        }
    }

    @Test fun singleDecisionHonorsRecipientHistoryAndOwnership() {
        val ledger = ShareLedger("owner")
        val row = PhotoRevision("row", "v1")
        ledger.markShared("owner", "one", listOf(row), "op", java.time.Instant.EPOCH)
        assertFalse(ledger.isPending("owner", "one", row))
        assertTrue(ledger.isPending("owner", "two", row))
        assertTrue(ledger.isPending("owner", "one", PhotoRevision("row", "v2")))
        assertThrows(IllegalArgumentException::class.java) { ledger.isPending("other", "one", row) }
    }
}
