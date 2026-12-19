package org.jeelunbound.photofriends.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Synthetic model outputs test component integration; no pixels or real face accuracy are tested. */
class PhotoPipelineIntegrationTest {
    private class MemoryStore(private var snapshot: LedgerSnapshot) : LedgerStore {
        override fun load(ownerId: String): LedgerSnapshot {
            require(ownerId == snapshot.ownerId)
            return snapshot
        }
        override fun save(ownerId: String, snapshot: LedgerSnapshot) {
            require(ownerId == snapshot.ownerId)
            this.snapshot = snapshot
        }
    }
    private fun face(model: String, first: Float, second: Float) = FaceEmbedding(model, floatArrayOf(first, second))
    private fun revision(id: Int) = PhotoRevision("photo$id", "revision1")

    @Test fun incrementalIndexMatchingShareAndUndoKeepEachFriendIndependent() {
        val photos = (1..5).map(::revision)
        val ledger = ShareLedger("owner")
        ledger.markShared("owner", "john", photos.take(3), "earlier", Instant.EPOCH)
        val store = MemoryStore(ledger.snapshot("owner"))
        val previousIndex = GalleryIndexSnapshot("owner", "grant1", photos.take(3).map { IndexedPhoto(it, "synthetic1") })
        val scan = GalleryIndexPlanner().plan("owner", previousIndex,
            GalleryListing(photos, "grant1", GalleryListingKind.COMPLETE), "synthetic1")
        assertEquals(photos.drop(3), scan.toScan)
        assertEquals(photos.take(3), scan.retain.map { it.photo })

        // Represents cached outputs plus outputs for just the two newly indexed photos.
        val john = face("synthetic1", 1f, 0f); val rohan = face("synthetic1", 0f, 1f)
        val detections = photos.map { DetectedPhoto(it, listOf(john, rohan)) }
        val refs = listOf(FriendReference("john", john), FriendReference("rohan", rohan))
        val matcher = PhotoMatchPlanner(FaceMatchingPolicy(.8, .05))
        val first = matcher.plan("owner", detections, refs, ShareLedger.restore("owner", store.load("owner")))
        assertEquals(photos.drop(3), first.pendingByFriend["john"])
        assertEquals(photos, first.pendingByFriend["rohan"])

        var launches = 0
        val flow = ShareFlow("owner", store)
        val handoff = ShareHandoff { selected -> assertEquals(photos.drop(3), selected); launches++ }
        assertEquals(ShareResult.Opened("new-two"), flow.send("john", first.pendingByFriend.getValue("john"), "new-two", Instant.EPOCH.plusSeconds(1), handoff))
        assertEquals(ShareResult.NothingPending, flow.send("john", photos, "retry", Instant.EPOCH.plusSeconds(2), handoff))
        assertEquals(1, launches)
        val after = matcher.plan("owner", detections, refs, ShareLedger.restore("owner", store.load("owner")))
        assertNull(after.pendingByFriend["john"])
        assertEquals(photos, after.pendingByFriend["rohan"])
        assertEquals(2, flow.undo("new-two"))
        assertEquals(photos.drop(3), matcher.plan("owner", detections, refs, ShareLedger.restore("owner", store.load("owner"))).pendingByFriend["john"])
    }

    @Test fun recognitionInvalidationNeverErasesExistingSharingHistory() {
        val photo = revision(1); val ledger = ShareLedger("owner")
        ledger.markShared("owner", "john", listOf(photo), "shared", Instant.EPOCH)
        val before = ledger.snapshot("owner")
        val index = GalleryIndexPlanner()
        val scan = index.plan("owner", GalleryIndexSnapshot("owner", "old-grant", listOf(IndexedPhoto(photo, "synthetic1"))),
            GalleryListing(emptyList(), "revoked-grant", GalleryListingKind.COMPLETE), "synthetic1")
        assertEquals(listOf(photo), scan.invalidateCached)
        assertFalse(index.acceptsResult("owner", ScanTicket("owner", photo, "old-grant", "synthetic1"), "revoked-grant", "synthetic1", null))
        assertEquals(before, ledger.snapshot("owner"))
        assertTrue(ledger.pending("owner", "john", listOf(photo)).isEmpty())
    }

    @Test fun mixedOldModelOutputsFailWithoutPartialPlanOrHistoryWrites() {
        val ledger = ShareLedger("owner"); val before = ledger.snapshot("owner")
        val index = GalleryIndexPlanner()
        val photos = listOf(revision(1), revision(2))
        val scan = index.plan("owner", GalleryIndexSnapshot("owner", "grant1", photos.map { IndexedPhoto(it, "old-model") }),
            GalleryListing(photos, "grant1", GalleryListingKind.COMPLETE), "new-model")
        assertEquals(photos, scan.toScan)
        assertFalse(index.acceptsResult("owner", ScanTicket("owner", photos[0], "grant1", "old-model"), "grant1", "new-model", photos[0]))
        val current = face("new-model", 1f, 0f)
        assertThrows(IllegalArgumentException::class.java) {
            PhotoMatchPlanner(FaceMatchingPolicy(.8, .05)).plan("owner", listOf(
                DetectedPhoto(photos[0], listOf(current)),
                DetectedPhoto(photos[1], listOf(face("old-model", 1f, 0f))),
            ), listOf(FriendReference("john", current)), ledger)
        }
        assertEquals(before, ledger.snapshot("owner"))
    }
}
