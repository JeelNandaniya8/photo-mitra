package org.jeelunbound.photofriends.storage

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import kotlin.math.roundToInt

/** Local profile photo selection. Stores only an Android document URI, never image bytes. */
internal class AccountAvatarStore(context: Context) {
    private val resolver = context.contentResolver
    private val preferences = context.getSharedPreferences("account-avatar-uris", Context.MODE_PRIVATE)

    fun load(owner: String): Uri? = preferences.getString(owner, null)?.let(Uri::parse)

    fun replace(owner: String, uri: Uri?) = synchronized(LOCK) {
        val previous = load(owner)
        if (uri == previous && (uri == null || granted(uri))) return@synchronized
        require(uri == null || uri.scheme == "content")
        if (uri == null && previous != null &&
            preferences.all.none { (key, value) -> key != owner && value == previous.toString() } && granted(previous)
        ) resolver.releasePersistableUriPermission(previous, READ)
        val acquired = uri != null && !granted(uri)
        if (acquired) resolver.takePersistableUriPermission(requireNotNull(uri), READ)
        val edit = preferences.edit()
        if (uri == null) edit.remove(owner) else edit.putString(owner, uri.toString())
        if (!edit.commit()) {
            if (acquired) releaseIfUnused(requireNotNull(uri))
            error("Could not save profile photo")
        }
        if (uri != null) previous?.let(::releaseIfUnused)
    }

    fun thumbnail(uri: Uri): Bitmap? {
        if (!granted(uri)) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height).coerceAtLeast(1)
            val scale = minOf(1.0, 256.0 / longest)
            decoder.setTargetSize(
                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                (info.size.height * scale).roundToInt().coerceAtLeast(1),
            )
        }
    }

    private fun granted(uri: Uri) = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    private fun releaseIfUnused(uri: Uri) {
        if (uri.toString() !in preferences.all.values && granted(uri)) {
            resolver.releasePersistableUriPermission(uri, READ)
        }
    }

    private companion object {
        val LOCK = Any()
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    }
}
