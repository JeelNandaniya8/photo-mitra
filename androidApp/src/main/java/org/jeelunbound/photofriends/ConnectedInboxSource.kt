package org.jeelunbound.photofriends

import android.net.Uri
import org.jeelunbound.photofriends.pairing.PairedFriend
import org.jeelunbound.photofriends.gallery.AndroidGalleryMatcher

/** Connected views use a separate owner, and only live snapshots can enter a scan. */
internal interface ConnectedInboxSource {
    val ownerId: String
    fun snapshot(): ConnectedInboxSnapshot
    fun revisions(): Map<String, String>
    fun observe(onChange: () -> Unit): AutoCloseable
    fun monitor(sync: Boolean = true): AutoCloseable
    fun matcher(): AndroidGalleryMatcher
    fun scanSettled()
    fun photoAllowed(uri: Uri): Boolean
    fun preflight(friend: String, revision: String): Boolean
}

internal class ConnectedInboxSnapshot(
    val friends: List<PairedFriend>,
    val statuses: Map<String, Int>,
)
