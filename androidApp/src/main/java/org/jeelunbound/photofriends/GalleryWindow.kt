package org.jeelunbound.photofriends

/** In body coordinates. Hysteresis keeps recent thumbnails on small reverse scrolls. */
internal enum class GalleryWindow {
    VISIBLE, NEAR, RETAIN, OUTSIDE;

    companion object {
        fun classify(top: Int, bottom: Int, scroll: Int, height: Int): GalleryWindow {
            if (height <= 0 || bottom <= top) return OUTSIDE
            val end = scroll + height
            return when {
                bottom > scroll && top < end -> VISIBLE
                bottom > scroll - height / 2 && top < end + height / 2 -> NEAR
                bottom > scroll - height && top < end + height -> RETAIN
                else -> OUTSIDE
            }
        }
    }
}
