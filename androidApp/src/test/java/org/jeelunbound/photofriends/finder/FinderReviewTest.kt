package org.jeelunbound.photofriends.finder

import org.jeelunbound.photofriends.core.PhotoRevision
import org.junit.Assert.*
import org.junit.Test

class FinderReviewTest {
    private fun hit(id: String, people: Set<String>, uncertain: Boolean = false) = FinderHit(
        FinderFile(null, { error("Review must not validate files") }) { error("Review must not read files") },
        PhotoRevision(id, "original"), 1, "image/jpeg", people, uncertain
    )

    private val first = hit("first", setOf("ada"))
    private val second = hit("second", setOf("sam"))
    private val group = hit("group", setOf("ada", "sam"))
    private val unsure = hit("unsure", setOf("ada"), true)
    private val review = FinderReview().apply { append(listOf(first, second, group, unsure)) }

    @Test fun clearingOnePersonPreservesSelectionsOutsideThatView() {
        review.show(FinderTab.PERSON, "sam")
        review.selectConfirmed()
        review.show(FinderTab.PERSON, "ada")
        assertEquals(1, review.selectedHere)
        assertEquals(1, review.outsideView)
        assertTrue(review.canSelectConfirmed)
        review.selectConfirmed()
        assertEquals(listOf(second, group, first), review.selected.toList())
        assertFalse(review.canSelectConfirmed)
        review.clearShown()
        assertEquals(setOf(second), review.selected)
        assertEquals(1, review.outsideView)
        assertEquals(0, review.selectedHere)
    }

    @Test fun uncertainPhotosRequireAnExplicitChoiceEvenInMixedResults() {
        review.show(FinderTab.UNCERTAIN)
        review.selectConfirmed()
        assertFalse(review.canSelectConfirmed)
        assertTrue(review.selected.isEmpty())
        review.setChecked(unsure, true)
        review.show(FinderTab.ALL)
        review.selectConfirmed()
        assertEquals(4, review.selected.size)
        review.show(FinderTab.UNCERTAIN)
        assertEquals(3, review.outsideView)
        review.clearShown()
        assertEquals(setOf(first, second, group), review.selected)
    }

    @Test fun selectedViewFollowsExportOrderAndNeverAddsIncomingMatches() {
        review.setChecked(group, true)
        review.setChecked(first, true)
        review.show(FinderTab.SELECTED)
        val later = hit("later", setOf("sam"))
        review.append(listOf(later))
        assertEquals(listOf(group, first), review.visible)
        review.setChecked(group, false)
        assertEquals(listOf(first), review.visible)
        assertEquals(review.selected.toList(), review.visible)
        assertFalse(review.canSelectConfirmed)
        review.clearShown()
        assertTrue(review.visible.isEmpty())
        review.show(FinderTab.PERSON, "sam")
        assertEquals(listOf(second, group, later), review.visible)
        assertTrue(review.selected.isEmpty())
    }

    @Test fun clearingTheSearchDropsEverySelectionAndFilter() {
        review.selectConfirmed()
        review.show(FinderTab.SELECTED)
        review.clear()
        assertEquals(FinderTab.ALL, review.tab)
        assertTrue(review.hits.isEmpty())
        assertTrue(review.visible.isEmpty())
        assertTrue(review.selected.isEmpty())
        assertEquals(0, review.outsideView)
        assertFalse(review.canSelectConfirmed)
    }
}
