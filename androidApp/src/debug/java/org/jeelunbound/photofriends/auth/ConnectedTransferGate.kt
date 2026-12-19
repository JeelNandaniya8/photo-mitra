package org.jeelunbound.photofriends.auth

import android.content.Context

/** This source set only permits the isolated local build. There is no production switch. */
internal object ConnectedTransferGate {
    fun allows(context: Context): Boolean =
        LocalAuth.enabled && LocalAuth.friendEndpoint != null && context.packageName.endsWith(".authlocal")
}
