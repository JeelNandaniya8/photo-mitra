package org.jeelunbound.photofriends.core

import org.junit.Assert.*
import org.junit.Test

class GalleryIndexPlannerTest {
    @Test fun pagedBudgetAdmitsHundredsOfRowsAndRejectsARepeatedMediaId() {
        val rows = (1..513).map { PhotoRevision("media-$it", "original") }.toMutableList()
        rows.add(200, PhotoRevision("media-79", "edited-during-scan"))
        val budget = GalleryPageBudget(rows.size)
        val admitted = rows.take(8).let { budget.admit(it, PhotoRevision::mediaId) } +
            rows.drop(8).chunked(32).flatMap { budget.admit(it, PhotoRevision::mediaId) }
        assertEquals(513, admitted.size)
        assertEquals("original", admitted.single { it.mediaId == "media-79" }.revision)
        assertEquals(0, budget.remaining)
        assertThrows(IllegalArgumentException::class.java) { budget.admit(rows.take(1), PhotoRevision::mediaId) }
    }

    private val planner = GalleryIndexPlanner()
    private fun photo(id: String, revision: String = "1") = PhotoRevision(id, revision)
    private fun cached(vararg photos: PhotoRevision, scope: String = "grant1", model: String = "model1") =
        GalleryIndexSnapshot("owner", scope, photos.map { IndexedPhoto(it, model) })
    private fun listing(vararg photos: PhotoRevision, scope: String = "grant1", kind: GalleryListingKind = GalleryListingKind.COMPLETE) =
        GalleryListing(photos.toList(), scope, kind)

    @Test fun onlyTwoNewPhotosAreScannedAfterThreeExistingOnes() {
        val existing = (1..3).map { photo("p$it") }
        val all = (1..5).map { photo("p$it") }
        val plan = planner.plan("owner", cached(*existing.toTypedArray()), listing(*all.toTypedArray()), "model1")
        assertEquals(all.drop(3), plan.toScan)
        assertTrue(plan.invalidateCached.isEmpty())
        assertEquals(existing, plan.retain.map { it.photo })
    }
    @Test fun editedPhotoInvalidatesOnlyItsOldRecognitionCache() {
        val old = photo("edited"); val changed = photo("edited", "2"); val unchanged = photo("keep")
        val plan = planner.plan("owner", cached(old, unchanged), listing(changed, unchanged), "model1")
        assertEquals(listOf(changed), plan.toScan)
        assertEquals(listOf(old), plan.invalidateCached)
        assertEquals(listOf(unchanged), plan.retain.map { it.photo })
    }
    @Test fun missingPhotoIsInvalidatedOnlyByACompleteListing() {
        val first = photo("first"); val second = photo("second")
        val page = planner.plan("owner", cached(first, second), listing(first, kind = GalleryListingKind.PAGE), "model1")
        assertTrue(page.invalidateCached.isEmpty())
        assertEquals(2, page.retain.size)
        val complete = planner.plan("owner", cached(first, second), listing(first), "model1")
        assertEquals(listOf(second), complete.invalidateCached)
    }
    @Test fun permissionScopeChangeInvalidatesAllOldCacheEvenForAPage() {
        val first = photo("first"); val second = photo("second")
        val plan = planner.plan("owner", cached(first, second), listing(first, scope = "selected-grant2", kind = GalleryListingKind.PAGE), "model1")
        assertEquals(listOf(first), plan.toScan)
        assertEquals(listOf(first, second), plan.invalidateCached)
        assertTrue(plan.retain.isEmpty())
    }
    @Test fun modelUpgradeRequiresFreshScansInsteadOfReusingOldResults() {
        val first = photo("first"); val second = photo("second")
        val plan = planner.plan("owner", cached(first, second), listing(first, kind = GalleryListingKind.PAGE), "model2")
        assertEquals(listOf(first), plan.toScan)
        assertEquals(listOf(first, second), plan.invalidateCached)
    }
    @Test fun lateResultsAreRejectedAfterEditDeletionRevocationOrModelChange() {
        val original = photo("same"); val ticket = ScanTicket("owner", original, "grant1", "model1")
        assertTrue(planner.acceptsResult("owner", ticket, "grant1", "model1", original))
        assertFalse(planner.acceptsResult("owner", ticket, "grant1", "model1", photo("same", "2")))
        assertFalse(planner.acceptsResult("owner", ticket, "grant1", "model1", null))
        assertFalse(planner.acceptsResult("owner", ticket, "grant2", "model1", original))
        assertFalse(planner.acceptsResult("owner", ticket, "grant1", "model2", original))
    }
    @Test fun indexAndResultOwnershipAreCheckedEvenWhenTheLibraryIsEmpty() {
        assertThrows(IllegalArgumentException::class.java) { planner.plan("other", cached(), listing(), "model1") }
        assertThrows(IllegalArgumentException::class.java) { planner.acceptsResult("other", ScanTicket("owner", photo("p"), "grant1", "model1"), "grant1", "model1", null) }
    }
    @Test fun duplicatePhotoIdsAndOversizedListingsFailClosed() {
        assertThrows(IllegalArgumentException::class.java) { listing(photo("same"), photo("same", "2")) }
        assertThrows(IllegalArgumentException::class.java) { cached(photo("same"), photo("same", "2")) }
        assertThrows(IllegalArgumentException::class.java) { GalleryListing((1..20_001).map { photo("p$it") }, "grant1", GalleryListingKind.PAGE) }
    }
    @Test fun inputCopiesAndResultCollectionsRemainImmutable() {
        val photos = mutableListOf(photo("p")); val listing = GalleryListing(photos, "grant1", GalleryListingKind.COMPLETE)
        photos.clear()
        assertEquals(1, listing.photos.size)
        val plan = planner.plan("owner", cached(), listing, "model1")
        assertThrows(UnsupportedOperationException::class.java) { (plan.toScan as MutableList).clear() }
    }
    @Test fun cacheAndTicketDiagnosticsDoNotExposePrivatePhotoIdentifiers() {
        val snapshot = cached(photo("private")); val current = listing(photo("private")); val plan = planner.plan("owner", snapshot, current, "model1")
        assertEquals("GalleryIndexSnapshot(redacted)", snapshot.toString())
        assertEquals("GalleryListing(redacted)", current.toString())
        assertEquals("GalleryScanPlan(redacted)", plan.toString())
        assertEquals("ScanTicket(redacted)", ScanTicket("owner", photo("private"), "grant1", "model1").toString())
    }
}
