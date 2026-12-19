package org.jeelunbound.photofriends

/** Separate positions prevent sample browsing from moving the user's actual library. */
internal data class GalleryScrollState(val deviceOffset: Int = 0, val sampleOffset: Int = 0) {
    init { require(deviceOffset >= 0 && sampleOffset >= 0) }

    fun offsetFor(sample: Boolean): Int = if (sample) sampleOffset else deviceOffset

    fun remember(sample: Boolean, offset: Int): GalleryScrollState =
        if (sample) copy(sampleOffset = offset.coerceAtLeast(0))
        else copy(deviceOffset = offset.coerceAtLeast(0))

    companion object {
        fun restore(deviceOffset: Int, sampleOffset: Int) =
            GalleryScrollState(deviceOffset.coerceAtLeast(0), sampleOffset.coerceAtLeast(0))
    }
}
