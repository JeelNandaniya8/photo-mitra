package org.jeelunbound.photofriends

import android.content.Context
import org.jeelunbound.photofriends.auth.FriendEndpoint

internal object LocalConnectedInbox {
    fun source(context: Context): ConnectedInboxSource? = null
    fun refresh(context: Context) = Unit
    fun setConsent(context: Context, endpoint: FriendEndpoint, peer: String, enabled: Boolean): Unit = error("Unavailable")
}
