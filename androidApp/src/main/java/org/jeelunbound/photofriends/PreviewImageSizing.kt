package org.jeelunbound.photofriends

/** Long arithmetic also handles hostile image headers near Int.MAX_VALUE. */
internal fun previewSampleSize(width: Int, height: Int): Int {
    require(width > 0 && height > 0) { "Invalid image dimensions" }
    return ((maxOf(width, height).toLong() + 2047L) / 2048L).toInt().coerceAtLeast(1)
}
