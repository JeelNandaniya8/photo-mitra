package org.jeelunbound.photofriends.sharing

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.jeelunbound.photofriends.R
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.core.ShareHandoff

class AndroidShareHandoff(
    private val activity: Activity,
    private val resolvePhoto: (PhotoRevision) -> Uri,
) : ShareHandoff {
    override fun launch(photos: List<PhotoRevision>) {
        require(photos.isNotEmpty() && photos.size <= 100) { "Invalid platform share batch" }
        val uris = ArrayList(photos.map(resolvePhoto))
        require(uris.all { NativeShareSnapshots.owns(activity, it) }) { "Unsupported photo URI" }
        val clip = ClipData(activity.getString(R.string.share_photos), arrayOf("image/*"), ClipData.Item(uris.first()))
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        val single = uris.size == 1
        val intent = Intent(if (single) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = "image/*"
            if (single) putExtra(Intent.EXTRA_STREAM, uris.first())
            else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.share_photos)))
    }
}
