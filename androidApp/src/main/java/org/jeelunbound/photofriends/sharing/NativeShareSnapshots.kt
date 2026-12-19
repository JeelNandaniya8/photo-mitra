package org.jeelunbound.photofriends.sharing

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.gallery.GalleryMatchJob
import org.jeelunbound.photofriends.gallery.MatchedGalleryPhoto
import org.jeelunbound.photofriends.gallery.MediaStorePhotoGuard

internal object NativeShareSnapshots {
    private const val TTL_MS = 10 * 60_000L
    private const val MAX_BATCHES = 8
    private const val MAX_BATCH_BYTES = 64L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private const val FREE_RESERVE_BYTES = 32L * 1024 * 1024
    private val batchName = Regex("[a-f0-9]{32}")
    private val itemName = Regex("0|[1-9][0-9]?")
    private val imageType = Regex("image/[a-zA-Z0-9.+_-]{1,80}")
    private val cleanup = Executors.newSingleThreadScheduledExecutor()
    // Session-only sources cannot reconstruct authorization after process death.
    // These checks hold no photo, biometric, Activity, credential or persisted source identifier.
    private val temporaryChecks = java.util.concurrent.ConcurrentHashMap<String, () -> Boolean>()

    private fun root(context: Context) = File(context.cacheDir, "native-share")
    fun authority(context: Context) = context.packageName + ".share-snapshots"
    private fun uri(context: Context, batch: String, item: String): Uri =
        Uri.Builder().scheme("content").authority(authority(context)).appendPath("snapshot")
            .appendPath(batch).appendPath(item).build()

    fun owns(context: Context, candidate: Uri): Boolean {
        val parts = candidate.pathSegments
        return parts.size == 3 && batchName.matches(parts[1]) && itemName.matches(parts[2]) &&
            candidate == uri(context, parts[1], parts[2])
    }

    class Batch internal constructor(
        private val folder: File,
        private val uris: Map<PhotoRevision, Uri>,
    ) {
        fun uri(photo: PhotoRevision): Uri = uris.getValue(photo)
        fun retain(photos: List<PhotoRevision>) {
            val pending = photos.toSet()
            for ((revision, uri) in uris) {
                if (revision !in pending) {
                    val item = requireNotNull(uri.lastPathSegment)
                    check(File(folder, item).delete())
                    check(File(folder, "$item.type").delete())
                }
            }
        }
        fun discard() { synchronized(NativeShareSnapshots) {
            temporaryChecks.remove(folder.name)
            folder.deleteRecursively()
        } }
    }

    @Synchronized
    fun stage(context: Context, photos: List<MatchedGalleryPhoto>, accountId: String?, checkActive: () -> Unit): Batch {
        require(photos.size in 1..100 && photos.map { it.photo }.distinct().size == photos.size)
        require(photos.all { it.metadata.size in 1..MediaStorePhotoGuard.MAX_ENCODED_BYTES.toLong() })
        val job = GalleryMatchJob()
        val media = MediaStorePhotoGuard(context)
        val scratch = ByteArray(32 * 1024)
        try {
            return stageReviewed(context, photos.map { it.photo }, photos.sumOf { it.metadata.size }, accountId, {
                checkActive()
                photos.forEach { media.requireScope(it.accessScope) }
            }) { index, output ->
                checkActive()
                val photo = photos[index]
                media.requireScope(photo.accessScope)
                val type = requireNotNull(context.contentResolver.getType(photo.uri))
                require(imageType.matches(type))
                check(media.revalidate(photo, job, scratch, output, checkActive))
                type
            }
        } finally { scratch.fill(0) }
    }

    @Synchronized
    fun stageReviewed(context: Context, photos: List<PhotoRevision>, size: Long, accountId: String?,
                      checkActive: () -> Unit, stillAllowed: (() -> Boolean)? = null,
                      write: (Int, java.io.OutputStream) -> String): Batch {
        require(photos.size in 1..100 && photos.distinct().size == photos.size && size > 0)
        require(size <= MAX_BATCH_BYTES)
        sweep(context)
        val root = root(context)
        check(root.isDirectory || root.mkdir())
        val retained = requireNotNull(root.listFiles())
        val reservedSize = size + (photos.size + 1) * 1024L
        check(retained.size < MAX_BATCHES && android.os.StatFs(root.absolutePath).availableBytes >= reservedSize + FREE_RESERVE_BYTES)
        check(retained.sumOf { folder ->
            requireNotNull(folder.listFiles()).sumOf { it.length() }
        } + reservedSize <= MAX_TOTAL_BYTES)

        val id = UUID.randomUUID().toString().replace("-", "")
        val partial = File(root, "pending-$id")
        val ready = File(root, id)
        check(partial.mkdir())
        var published = false
        try {
            var written = 0L
            val uris = photos.mapIndexed { index, photo ->
                val item = index.toString()
                val file = File(partial, item)
                val type = file.outputStream().use { write(index, it) }
                require(imageType.matches(type) && file.length() > 0)
                written += file.length()
                require(written <= size)
                File(partial, "$item.type").writeText(type)
                photo to uri(context, id, item)
            }.toMap()
            require(written == size)
            checkActive()
            val boot = bootCount(context)
            check(boot >= 0)
            val marker = if (stillAllowed == null) "$boot" else "session-$boot"
            File(partial, "ready").writeText("$marker\n${SystemClock.elapsedRealtime()}\n${accountId.orEmpty()}")
            if (stillAllowed != null) {
                check(stillAllowed())
                temporaryChecks[id] = stillAllowed
                val app = context.applicationContext
                cleanup.schedule({
                    temporaryChecks.remove(id)
                    sweep(app)
                }, TTL_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            check(partial.renameTo(ready))
            published = true
            return Batch(ready, uris)
        } finally {
            if (!published) {
                temporaryChecks.remove(id)
                partial.deleteRecursively()
            }
        }
    }

    data class Item(val file: File, val mime: String)

    fun item(context: Context, candidate: Uri): Item? {
        if (!owns(context, candidate)) return null
        val (_, batch, item) = candidate.pathSegments
        val folder = File(root(context), batch)
        return runCatching {
            val account = liveAccount(context, folder) ?: run {
                if (folder.exists()) sweepLater(context)
                return null
            }
            if (account.isNotEmpty() && FirebaseSignupGateway.get(context).verifiedAccess(account) == null) return null
            val file = File(folder, item)
            if (!file.isFile) return null
            val mime = File(folder, "$item.type").readText()
            if (!imageType.matches(mime)) return null
            Item(file, mime)
        }.getOrNull()
    }

    private fun bootCount(context: Context): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    /** Null means invalid, empty means an offline batch independent of a Firebase account. */
    private fun liveAccount(context: Context, folder: File): String? {
        val marker = File(folder, "ready")
        if (System.currentTimeMillis() - marker.lastModified() !in 0L until TTL_MS) return null
        val fields = runCatching { marker.readText().split('\n', limit = 3) }.getOrNull() ?: return null
        val boot = bootCount(context)
        if (fields.size != 3 || boot < 0 || fields[0].removePrefix("session-").toIntOrNull() != boot) return null
        if (fields[0].startsWith("session-") && runCatching { temporaryChecks[folder.name]?.invoke() }.getOrNull() != true)
            return null
        val created = fields[1].toLongOrNull() ?: return null
        return fields[2].takeIf { SystemClock.elapsedRealtime() - created in 0L until TTL_MS }
    }

    @Synchronized
    private fun sweep(context: Context, accountId: String? = null) {
        root(context).listFiles()?.forEach { folder ->
            val owner = if (batchName.matches(folder.name)) liveAccount(context, folder) else null
            if (owner == null || owner == accountId) {
                temporaryChecks.remove(folder.name)
                folder.deleteRecursively()
            }
        }
    }

    fun sweepLater(context: Context, accountId: String? = null) {
        val app = context.applicationContext
        cleanup.execute { runCatching { sweep(app, accountId) } }
    }
}
