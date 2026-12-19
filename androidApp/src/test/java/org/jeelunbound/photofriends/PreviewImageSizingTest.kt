package org.jeelunbound.photofriends

import org.junit.Assert.*
import org.junit.Test

class PreviewImageSizingTest {
    @Test fun extremeHeadersCannotOverflowTheDownsampleBound() {
        for (edge in listOf(1, 2048, 2049, 4096, Int.MAX_VALUE)) {
            val factor = previewSampleSize(edge, 1)
            assertTrue(factor >= 1)
            assertTrue((edge.toLong() + factor - 1) / factor <= 2048)
        }
    }
    @Test fun portraitAndLandscapeUseTheLongestEdge() {
        assertEquals(3, previewSampleSize(4097, 100))
        assertEquals(3, previewSampleSize(100, 4097))
    }
    @Test(expected = IllegalArgumentException::class)
    fun invalidDimensionsAreRejected() { previewSampleSize(0, 100) }
}
