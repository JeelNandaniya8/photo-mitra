package org.jeelunbound.photofriends

import org.jeelunbound.photofriends.PhotoDrag.Result
import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewInteractionTest {
    @Test fun scrollWindowSeparatesWorkFromRetention() {
        fun band(top: Int, bottom: Int) = GalleryWindow.classify(top, bottom, 800, 800)
        assertEquals(GalleryWindow.VISIBLE, band(790, 801))
        assertEquals(GalleryWindow.VISIBLE, band(1599, 1800))
        assertEquals(GalleryWindow.NEAR, band(1600, 1800))
        assertEquals(GalleryWindow.NEAR, band(390, 401))
        assertEquals(GalleryWindow.RETAIN, band(2000, 2200))
        assertEquals(GalleryWindow.RETAIN, band(0, 400))
        assertEquals(GalleryWindow.OUTSIDE, band(2400, 2600))
        assertEquals(GalleryWindow.OUTSIDE, band(-300, 0))
        assertEquals(GalleryWindow.OUTSIDE, band(900, 900))
    }

    @Test fun longPageOnlyRequestsVisibleAndAdjacentRows() {
        val bands = List(60) { index ->
            val top = (index / 3) * 200
            GalleryWindow.classify(top, top + 200, 1600, 800)
        }
        assertEquals(12, bands.count { it == GalleryWindow.VISIBLE })
        assertEquals(12, bands.count { it == GalleryWindow.NEAR })
        assertEquals(24, bands.count { it == GalleryWindow.OUTSIDE })
    }

    private fun PhotoDrag.end(x: Int, y: Int, vx: Int = 0, vy: Int = 0) =
        release(x.toFloat(), y.toFloat(), vx.toFloat(), vy.toFloat(), 400, 800, 36, 740)

    @Test fun diagonalDriftCannotTurnPagingIntoDismissal() {
        val page = PhotoDrag.start(-19f, 4f)
        assertEquals(Result.RETURN, page.end(-20, 220))
        assertEquals(Result.NEXT, page.end(-130, 12))
        assertEquals(Result.PREVIOUS, page.end(130, 12))
    }

    @Test fun shortFlickNeedsDistanceAndMatchingVelocity() {
        assertEquals(Result.RETURN, PhotoDrag.PAGE.end(14, 0, 1200))
        assertEquals(Result.RETURN, PhotoDrag.PAGE.end(44, 0, -1200))
        assertEquals(Result.PREVIOUS, PhotoDrag.PAGE.end(44, 0, 1200))
    }

    @Test fun onlyDownwardPullCanClose() {
        val pull = PhotoDrag.start(2f, 18f)
        assertEquals(Result.RETURN, pull.end(220, 30))
        assertEquals(Result.RETURN, pull.end(0, -200))
        assertEquals(Result.RETURN, pull.end(0, 80))
        assertEquals(Result.DISMISS, pull.end(0, 80, vy = 920))
        assertEquals(Result.DISMISS, pull.end(0, 160))
    }
}
