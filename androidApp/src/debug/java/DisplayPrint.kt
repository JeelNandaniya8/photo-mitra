package org.jeelunbound.photofriends

import android.content.Context

// Instrumentation explicitly assigns fictional artwork to local test friends.
// No name lookup, gallery access, portrait inference or connected account access.
internal fun Context.displayPrint(id: String, version: String): Int? {
    if (packageName !in setOf("org.jeelunbound.photofriends.preview6","org.jeelunbound.photofriends.preview6tour")) return null
    return when (getSharedPreferences("preview-cast",0).getInt(id + version,-1)) {
        0 -> R.drawable.cast_0
        1 -> R.drawable.cast_1
        2 -> R.drawable.cast_2
        3 -> R.drawable.cast_3
        4 -> R.drawable.cast_4
        5 -> R.drawable.cast_5
        else -> null
    }
}
