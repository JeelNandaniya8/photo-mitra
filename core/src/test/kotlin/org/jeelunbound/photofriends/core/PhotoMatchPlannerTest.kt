package org.jeelunbound.photofriends.core

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Synthetic embeddings validate orchestration only, not real face accuracy. */
class PhotoMatchPlannerTest {
    private val john = FaceEmbedding("test", floatArrayOf(1f, 0f))
    private val rohan = FaceEmbedding("test", floatArrayOf(0f, 1f))
    private val refs = listOf(FriendReference("john", john), FriendReference("rohan", rohan))
    private val planner = PhotoMatchPlanner(FaceMatchingPolicy(.8, .05))
    private fun photo(id: String, vararg faces: FaceEmbedding, revision: String = "1") =
        DetectedPhoto(PhotoRevision(id, revision), faces.toList())

    @Test fun groupPhotoIsPendingForEachPersonWithNoDuplicateFromRepeatedFaces() {
        val photo = photo("group", john, john, rohan)
        val plan = planner.plan("owner", listOf(photo), refs, ShareLedger("owner"))
        assertEquals(mapOf("john" to listOf(photo.photo), "rohan" to listOf(photo.photo)), plan.pendingByFriend)
        assertTrue(plan.reviewRequired.isEmpty())
    }
    @Test fun threeSharedAndTwoNewYieldsOnlyTwoPendingWithoutChangingHistory() {
        val ledger = ShareLedger("owner")
        val photos = (1..5).map { photo("photo$it", john) }
        ledger.markShared("owner", "john", photos.take(3).map { it.photo }, "op", Instant.EPOCH)
        val before = ledger.snapshot("owner")
        val plan = planner.plan("owner", photos, refs, ledger)
        assertEquals(photos.drop(3).map { it.photo }, plan.pendingByFriend["john"])
        assertEquals(before, ledger.snapshot("owner"))
    }
    @Test fun sharingToJohnLeavesTheSameGroupPhotoPendingForRohan() {
        val ledger = ShareLedger("owner"); val group = photo("group", john, rohan)
        ledger.markShared("owner", "john", listOf(group.photo), "op", Instant.EPOCH)
        assertEquals(mapOf("rohan" to listOf(group.photo)), planner.plan("owner", listOf(group), refs, ledger).pendingByFriend)
    }
    @Test fun changedRevisionIsPendingAgainAndRevokedFriendIsNotReturned() {
        val ledger = ShareLedger("owner")
        ledger.markShared("owner", "john", listOf(PhotoRevision("same-id", "1")), "op", Instant.EPOCH)
        val changed = photo("same-id", john, revision = "2")
        assertEquals(listOf(changed.photo), planner.plan("owner", listOf(changed), refs, ledger).pendingByFriend["john"])
        assertTrue(planner.plan("owner", listOf(changed), emptyList(), ledger).pendingByFriend.isEmpty())
    }
    @Test fun ambiguousPhotoRequiresReviewEvenWhenAnotherFaceIsConfident() {
        val similar = FriendReference("mohan", FaceEmbedding("test", floatArrayOf(1f, .01f)))
        val group = photo("uncertain", rohan, john, john)
        val other = FriendReference("other", FaceEmbedding("test", floatArrayOf(-1f, 0f)))
        val ledger = ShareLedger("owner")
        val plan = planner.plan("owner", listOf(group), refs + similar + other, ledger)
        assertEquals(listOf(group.photo), plan.reviewRequired)
        assertTrue(plan.pendingByFriend.isEmpty())
        assertEquals(setOf("john", "mohan", "rohan"), plan.reviewByFriend.keys)
        assertTrue(plan.reviewByFriend.values.all { it == listOf(group.photo) })
        ledger.markShared("owner", "john", listOf(group.photo), "review-handoff", Instant.EPOCH)
        val afterHandoff = planner.plan("owner", listOf(group), refs + similar + other, ledger)
        assertEquals(setOf("mohan", "rohan"), afterHandoff.reviewByFriend.keys)
    }
    @Test fun emptyAndUnmatchedFacesAreNotAssignedToAFriend() {
        val photos = listOf(photo("empty"), photo("other", FaceEmbedding("test", floatArrayOf(-1f, 0f))))
        val plan = planner.plan("owner", photos, listOf(refs.first()), ShareLedger("owner"))
        assertEquals(photos.map { it.photo }, plan.unmatched)
        assertTrue(plan.pendingByFriend.isEmpty())
    }
    @Test fun accountOwnershipIsCheckedEvenForAnEmptyBatch() {
        assertThrows(IllegalArgumentException::class.java) { planner.plan("other", emptyList(), emptyList(), ShareLedger("owner")) }
    }
    @Test fun inconsistentInputsFailInsteadOfReturningPartialMatches() {
        val ledger = ShareLedger("owner")
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", emptyList(), refs + refs.first(), ledger) }
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", listOf(photo("same", john), photo("same", john, revision = "2")), refs, ledger) }
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", emptyList(), listOf(FriendReference("owner", john)), ledger) }
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", listOf(photo("bad", FaceEmbedding("different", floatArrayOf(1f, 0f)))), refs, ledger) }
    }
    @Test fun computationalBudgetIsEnforcedBeforeMatching() {
        val many = (1..512).map { FriendReference("friend$it", john) }
        val photos = listOf(photo("a", *Array(32) { john }), photo("b", john))
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", photos, many, ShareLedger("owner")) }
        assertThrows(IllegalArgumentException::class.java) { photo("too-many", *Array(33) { john }) }
        assertThrows(IllegalArgumentException::class.java) { planner.plan("owner", (1..257).map { photo("p$it") }, emptyList(), ShareLedger("owner")) }
    }
    @Test fun inputsAreDefensivelyCopiedAndDiagnosticsAreRedacted() {
        val faces = mutableListOf(john)
        val input = DetectedPhoto(PhotoRevision("private", "1"), faces)
        faces.clear()
        val plan = planner.plan("owner", listOf(input), refs, ShareLedger("owner"))
        assertEquals(1, plan.pendingByFriend["john"]?.size)
        assertEquals("DetectedPhoto(redacted)", input.toString())
        assertEquals("PhotoMatchPlan(redacted)", plan.toString())
    }
    @Test fun inputAndOutputCollectionsCannotBeMutatedByDownstreamCode() {
        val input = photo("private", john)
        assertThrows(UnsupportedOperationException::class.java) { (input.faces as MutableList).clear() }
        val plan = planner.plan("owner", listOf(input), refs, ShareLedger("owner"))
        assertThrows(UnsupportedOperationException::class.java) { (plan.pendingByFriend as MutableMap).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (plan.pendingByFriend.getValue("john") as MutableList).clear() }
        assertThrows(UnsupportedOperationException::class.java) { (plan.reviewRequired as MutableList).add(input.photo) }
    }

    @Test fun growingInputsCannotBypassTheDeclaredLimits() {
        fun <T> growing(count: Int, value: (Int) -> T): List<T> = object : AbstractList<T>() {
            private var first = true
            override val size: Int get() = if (first) { first = false; 1 } else count
            override fun get(index: Int): T = value(index)
        }
        val ledger = ShareLedger("owner")
        assertThrows(IllegalArgumentException::class.java) {
            planner.plan("owner", growing(257) { photo("photo$it") }, emptyList(), ledger)
        }
        assertThrows(IllegalArgumentException::class.java) {
            planner.plan("owner", emptyList(), growing(513) { FriendReference("friend$it", john) }, ledger)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DetectedPhoto(PhotoRevision("photo", "1"), growing(33) { john })
        }
    }

}
