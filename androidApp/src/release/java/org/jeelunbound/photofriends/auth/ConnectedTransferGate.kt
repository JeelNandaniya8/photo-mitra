package org.jeelunbound.photofriends.auth

import android.content.Context

/** Real connected exchange requires a separately reviewed release composition. */
internal object ConnectedTransferGate {
    fun allows(context: Context): Boolean = false
}
