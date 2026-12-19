package org.jeelunbound.photofriends

import org.junit.Assert.*
import org.junit.Test

class GalleryScrollStateTest {
    @Test fun leavingSampleDoesNotMoveTheDeviceLibrary() {
        val saved = GalleryScrollState().remember(false, 120).remember(true, 830)
        assertEquals(120, saved.offsetFor(false))
        assertEquals(830, saved.offsetFor(true))
    }
    @Test fun restoringBothPositionsSurvivesRecreation() {
        val before = GalleryScrollState().remember(false, 192).remember(true, 641)
        val restored = GalleryScrollState.restore(before.deviceOffset, before.sampleOffset)
        assertEquals(192, restored.offsetFor(false))
        assertEquals(641, restored.offsetFor(true))
    }
    @Test fun negativeRestoredPositionsAreClampedIndependently() {
        assertEquals(GalleryScrollState(0, 85), GalleryScrollState.restore(-1, 85))
        assertEquals(GalleryScrollState(13, 0), GalleryScrollState.restore(13, Int.MIN_VALUE))
    }
    @Test fun transientNegativeScrollDoesNotDamageOtherSource() {
        assertEquals(GalleryScrollState(65, 0), GalleryScrollState(65, 90).remember(true, -4))
    }
    @Test fun savedSnapshotsRemainUnchangedAfterFurtherScrolling() {
        val snapshot = GalleryScrollState(10, 20)
        val next = snapshot.remember(false, 300)
        assertEquals(10, snapshot.deviceOffset)
        assertEquals(300, next.deviceOffset)
    }
    @Test fun maximumOffsetDoesNotOverflow() {
        val restored = GalleryScrollState.restore(Int.MAX_VALUE, Int.MAX_VALUE)
        assertEquals(Int.MAX_VALUE, restored.offsetFor(false))
        assertEquals(Int.MAX_VALUE, restored.offsetFor(true))
    }
}
