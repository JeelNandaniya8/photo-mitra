package org.jeelunbound.photofriends.gallery

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import org.jeelunbound.photofriends.core.GalleryListingKind
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.previewSampleSize

internal class MediaImageMetadata(
    val uri: Uri, val size: Long, val modified: Long?, val generation: Long,
    val dateMillis: Long, val storeVersion: String,
) {
    fun sameRevision(other: MediaImageMetadata) = uri == other.uri && size == other.size &&
        modified == other.modified && generation == other.generation && storeVersion == other.storeVersion
    fun revision(hash: String) = PhotoRevision(uri.toString(), "$storeVersion:$generation:${modified ?: 0}:$size:$hash")
    override fun toString(): String = "MediaImageMetadata(redacted)"
}

internal class MediaListing(val photos: List<MediaImageMetadata>, val kind: GalleryListingKind)
internal class EncodedMediaImage(val byteCount: Int, val sha256: String)

/** OS-access plus exact-content guard. Metadata alone is never treated as continuing read permission. */
internal class MediaStorePhotoGuard(private val context: Context) {
    private val resolver = context.contentResolver
    fun accessScope(): String? {
        val full = context.checkSelfPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        val selected = Build.VERSION.SDK_INT >= 34 && context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        return when { full -> "full"; selected -> "selected"; else -> null }
    }
    fun requireScope(expected: String) {
        if (accessScope() != expected) throw GalleryScanAbort(GalleryMatchFailure.ACCESS_CHANGED)
    }
    fun list(limit: Int, after: MediaImageMetadata?, job: GalleryMatchJob, newestFirst: Boolean, alreadyListed: List<Long>): MediaListing {
        job.check()
        val modified = MediaStore.Images.Media.DATE_MODIFIED
        val id = MediaStore.Images.Media._ID
        val sortDate = if (newestFirst) MediaStore.Images.Media.DATE_ADDED else modified
        val conditions = mutableListOf(selection())
        val parameters = mutableListOf<String>()
        if (after != null) {
            val afterId = ContentUris.parseId(after.uri).toString()
            val date = after.modified
            if (date == null) {
                conditions.add("($modified IS NULL AND $id < ?)")
                parameters.add(afterId)
            } else {
                conditions.add("($modified < ? OR ($modified = ? AND $id < ?) OR $modified IS NULL)")
                parameters.addAll(listOf(date.toString(), date.toString(), afterId))
            }
        }
        if (alreadyListed.isNotEmpty()) {
            conditions.add("$id NOT IN (${alreadyListed.joinToString { "?" }})")
            parameters.addAll(alreadyListed.map(Long::toString))
        }
        val options = Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit + 1)
            // The structured Android sort appends DESC only to its final column.
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "$sortDate DESC, $id DESC")
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, conditions.joinToString(" AND "))
            if (parameters.isNotEmpty()) putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, parameters.toTypedArray())
        }
        val rows = mutableListOf<MediaImageMetadata>()
        val storeVersions = mutableMapOf<String, String>()
        var truncated = false
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        requireNotNull(resolver.query(collection, projection(), options, job.signal)).use { cursor ->
            while (cursor.moveToNext()) {
                job.check()
                if (rows.size == limit) { truncated = true; break }
                rows.add(metadata(cursor, storeVersions))
            }
        }
        return MediaListing(rows, if (truncated) GalleryListingKind.PAGE else GalleryListingKind.COMPLETE)
    }
    fun current(photo: MediaImageMetadata, job: GalleryMatchJob): MediaImageMetadata? {
        job.check()
        require(photo.uri.scheme == "content" && photo.uri.authority == "media")
        val args = Bundle().apply {
            putInt(ContentResolver.QUERY_ARG_LIMIT, 1)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection())
        }
        return requireNotNull(resolver.query(photo.uri, projection(), args, job.signal)).use { cursor ->
            if (cursor.moveToFirst()) metadata(cursor) else null
        }
    }
    fun readEncoded(photo: MediaImageMetadata, job: GalleryMatchJob, buffer: ByteArray): EncodedMediaImage {
        val count = read(photo, job, buffer)
        val digest = MessageDigest.getInstance("SHA-256").apply { update(buffer, 0, count) }.digest().hex()
        job.check()
        return EncodedMediaImage(count, digest)
    }
    fun decode(encoded: EncodedMediaImage, job: GalleryMatchJob, buffer: ByteArray): Bitmap {
        job.check()
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(buffer, 0, encoded.byteCount))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSampleSize(previewSampleSize(info.size.width, info.size.height))
        }
        if (job.cancelled.get()) { bitmap.recycle(); job.check() }
        return bitmap
    }
    fun revalidate(photo: MatchedGalleryPhoto, job: GalleryMatchJob, scratch: ByteArray = ByteArray(32 * 1024),
                   snapshot: OutputStream? = null, checkActive: () -> Unit = {}): Boolean {
        requireScope(photo.accessScope)
        val before = current(photo.metadata, job) ?: return false
        if (!photo.metadata.sameRevision(before)) return false
        if (before.size !in 1..MAX_ENCODED_BYTES.toLong()) return false
        val verifier = MessageDigest.getInstance("SHA-256")
        var size = 0L
        try {
            requireNotNull(resolver.openAssetFileDescriptor(before.uri, "r", job.signal)).use { fd ->
                fd.createInputStream().use { input ->
                    job.track(input)
                    try {
                        while (true) {
                            job.check()
                            checkActive()
                            val count = input.read(scratch)
                            if (count == -1) break
                            size += count
                            if (size > before.size) return false
                            verifier.update(scratch, 0, count)
                            snapshot?.write(scratch, 0, count)
                        }
                    } finally { job.untrack(input) }
                }
            }
        } finally { scratch.fill(0) }
        if (size != before.size) return false
        val digest = verifier.digest().hex()
        val after = current(before, job) ?: return false
        requireScope(photo.accessScope)
        return before.sameRevision(after) && digest == photo.sha256
    }

    fun stillReadable(photo: MatchedGalleryPhoto, job: GalleryMatchJob): Boolean {
        requireScope(photo.accessScope)
        val current = current(photo.metadata, job) ?: return false
        if (!photo.metadata.sameRevision(current)) return false
        return resolver.openAssetFileDescriptor(current.uri, "r", job.signal)?.use {
            requireScope(photo.accessScope)
            true
        } ?: false
    }
    private fun read(photo: MediaImageMetadata, job: GalleryMatchJob, buffer: ByteArray): Int {
        job.check()
        require(buffer.size == MAX_ENCODED_BYTES + 1)
        require(photo.size <= MAX_ENCODED_BYTES) { "Image exceeds scan limit" }
        var count = 0
        requireNotNull(resolver.openAssetFileDescriptor(photo.uri, "r", job.signal)).use { descriptor ->
            descriptor.createInputStream().use { input ->
                job.track(input)
                try {
                    while (true) {
                        job.check()
                        val read = input.read(buffer, count, buffer.size - count)
                        if (read < 0) break
                        count += read
                        require(count <= MAX_ENCODED_BYTES) { "Image exceeds scan limit" }
                    }
                } finally { job.untrack(input) }
            }
        }
        require(count > 0) { "Empty image" }
        return count
    }
    private fun metadata(cursor: Cursor, versions: MutableMap<String, String>? = null): MediaImageMetadata {
        fun long(name: String) = cursor.getLong(cursor.getColumnIndexOrThrow(name)).also { require(it >= 0) }
        val id = long(MediaStore.Images.Media._ID)
        val volume = requireNotNull(cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.VOLUME_NAME)))
        require(Regex("[A-Za-z0-9_-]{1,80}").matches(volume))
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volume), id)
        val modifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
        val modified = if (cursor.isNull(modifiedColumn)) null else long(MediaStore.Images.Media.DATE_MODIFIED)
        val size = long(MediaStore.Images.Media.SIZE)
        val added = long(MediaStore.Images.Media.DATE_ADDED).coerceAtMost(System.currentTimeMillis().coerceAtLeast(0) / 1000)
        val generation = if (Build.VERSION.SDK_INT >= 30) long(MediaStore.Images.Media.GENERATION_MODIFIED) else 0L
        val versionHash = versions?.getOrPut(volume) { versionHash(volume) } ?: versionHash(volume)
        return MediaImageMetadata(uri, size, modified, generation, added * 1000, versionHash)
    }
    private fun versionHash(volume: String): String {
        val version = requireNotNull(if (Build.VERSION.SDK_INT >= 30) MediaStore.getVersion(context, volume) else MediaStore.getVersion(context))
        return MessageDigest.getInstance("SHA-256").digest(version.toByteArray(Charsets.UTF_8)).hex().take(16)
    }
    private fun projection() = arrayOf(
        MediaStore.Images.Media._ID, MediaStore.Images.Media.VOLUME_NAME,
        MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.DATE_ADDED,
    ) + if (Build.VERSION.SDK_INT >= 30) arrayOf(MediaStore.Images.Media.GENERATION_MODIFIED) else emptyArray()
    private fun selection() = MediaStore.Images.Media.IS_PENDING + "=0" +
        if (Build.VERSION.SDK_INT >= 30) " AND " + MediaStore.Images.Media.IS_TRASHED + "=0" else ""
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    companion object { const val MAX_ENCODED_BYTES = 16 * 1024 * 1024 }
}
