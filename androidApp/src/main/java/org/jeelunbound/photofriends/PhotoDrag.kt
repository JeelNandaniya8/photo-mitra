package org.jeelunbound.photofriends

import kotlin.math.abs

/** Lock the axis after Android detects a scroll. Only a deliberate release commits it. */
internal enum class PhotoDrag {
    PAGE, VERTICAL;

    enum class Result { PREVIOUS, NEXT, DISMISS, RETURN }

    fun release(dx: Float, dy: Float, vx: Float, vy: Float, width: Int, height: Int,
                minimum: Int, fast: Int): Result {
        if (width <= 0 || height <= 0) return Result.RETURN
        return when (this) {
            PAGE -> {
                val flick = if (dx < 0) vx < -fast else vx > fast
                when {
                    abs(dx) <= minimum || abs(dx) <= abs(dy) -> Result.RETURN
                    abs(dx) <= width * .2f && !flick -> Result.RETURN
                    dx < 0 -> Result.NEXT
                    else -> Result.PREVIOUS
                }
            }
            VERTICAL -> if (dy > minimum && dy > abs(dx) && (dy > height * .17f || vy > fast))
                Result.DISMISS else Result.RETURN
        }
    }

    companion object {
        fun start(dx: Float, dy: Float) = if (abs(dx) > abs(dy)) PAGE else VERTICAL
    }
}
