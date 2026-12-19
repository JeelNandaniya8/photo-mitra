package org.jeelunbound.photofriends.gallery

import android.content.Context
import android.content.ContentUris
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import java.util.Collections
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.core.DetectedPhoto
import org.jeelunbound.photofriends.core.FaceMatchingPolicy
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.core.GalleryIndexPlanner
import org.jeelunbound.photofriends.core.GalleryListingKind
import org.jeelunbound.photofriends.core.GalleryPageBudget
import org.jeelunbound.photofriends.core.PhotoMatchPlanner
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.core.ShareLedger
import org.jeelunbound.photofriends.vision.FaceAnalysisException
import org.jeelunbound.photofriends.vision.FaceObservation
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer

/**
 * Real on-device gallery-to-reference matching. No vectors, photos or match results are written to disk.
 * The caller supplies explicitly enrolled/approved references and a calibrated policy; no threshold is invented here.
 * `currentReferencesVersion` must be thread-safe and change when references/consent are replaced or revoked.
 * Results are suggestions, not identity/liveness proof. UI must revalidate before preview/Send and clear on access loss.
 */
class AndroidGalleryMatcher internal constructor(
    context: Context,
    private val pageSize: Int = PAGE_SIZE,
    private val analyzePhoto: (Bitmap) -> List<FaceObservation>,
) : AutoCloseable {
    constructor(context: Context) : this(context.applicationContext, analyzePhoto = { bitmap ->
        OpenCvFaceAnalyzer.get(context.applicationContext).analyze(bitmap)
    })

    init { require(pageSize in 1..PAGE_SIZE) }

    private val application = context.applicationContext
    private val media = MediaStorePhotoGuard(application)
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(1))
    private val lock = Any()
    private val jobs = mutableSetOf<GalleryMatchJob>()
    private var closed = false
    private var scanCache: CompletedScan? = null

    private class PhotoMatch(val suggestedFriends: Set<String>, val reviewFriends: Set<String>)

    private class CompletedScan(
        val ownerId: String,
        val accessScope: String,
        val referencesVersion: String,
        val policy: FaceMatchingPolicy,
        val matches: Map<String, CachedMatch>,
    )

    private class CachedMatch(val metadata: MediaImageMetadata, val hash: String, val match: PhotoMatch)

    fun scan(
        ownerId: String,
        references: List<FriendReference>,
        policy: FaceMatchingPolicy,
        ledger: ShareLedger,
        referencesVersion: String,
        currentReferencesVersion: () -> String,
        maxPhotos: Int = MAX_PHOTOS,
        photoAllowed: (android.net.Uri) -> Boolean = { true },
        onBatch: (GalleryMatchResult) -> Unit = {},
        callback: (GalleryMatchOutcome) -> Unit,
    ): GalleryMatchJob {
        val job = GalleryMatchJob()
        val approved = try {
            require(maxPhotos in 1..MAX_PHOTOS && references.size in 1..MAX_REFERENCES)
            require(referencesVersion.isNotBlank() && referencesVersion.length <= 128 && referencesVersion.none(Char::isISOControl))
            val snapshot = ArrayList<FriendReference>()
            for (reference in references) {
                require(snapshot.size < MAX_REFERENCES)
                require(reference.friendId != ownerId && reference.friendId.none(Char::isISOControl))
                require(reference.embedding.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION)
                snapshot.add(reference)
            }
            require(snapshot.map { it.friendId }.distinct().size == snapshot.size)
            require(snapshot.isNotEmpty())
            ledger.pending(ownerId, snapshot.first().friendId, emptyList()) // Authorize before any photo read.
            Collections.unmodifiableList(snapshot)
        } catch (_: Exception) {
            main.post { callback(GalleryMatchOutcome.Failure(GalleryMatchFailure.INVALID_REQUEST)) }
            return job
        }
        submit(job, { callback(GalleryMatchOutcome.Failure(it)) }) {
            val previous = synchronized(lock) { scanCache.also { scanCache = null } }
            var buffer: ByteArray? = null
            val outcome = try {
                job.check()
                checkReferences(referencesVersion, currentReferencesVersion)
                val scope = media.accessScope() ?: throw GalleryScanAbort(GalleryMatchFailure.NO_ACCESS)
                val reusable = previous?.takeIf {
                    it.ownerId == ownerId && it.accessScope == scope &&
                        it.referencesVersion == referencesVersion && it.policy === policy
                }?.matches.orEmpty()
                val nextMatches = linkedMapOf<String, CachedMatch>()
                val budget = GalleryPageBudget(maxPhotos)
                val pending = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
                val review = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
                var scanned = 0
                var unavailable = 0
                var after: MediaImageMetadata? = null
                var newestFirst = true
                var newlyListed = emptyList<Long>()
                var hasMore: Boolean
                val scratch by lazy { ByteArray(32 * 1024) }
                val planner = PhotoMatchPlanner(policy)
                val emptyLedger = ShareLedger(ownerId)
                do {
                    job.check(); media.requireScope(scope); checkReferences(referencesVersion, currentReferencesVersion)
                    val limit = if (newestFirst) minOf(FIRST_PAGE_SIZE, pageSize) else pageSize
                    val listing = media.list(minOf(limit, budget.remaining), after, job, newestFirst, newlyListed)
                    hasMore = listing.kind == GalleryListingKind.PAGE
                    if (newestFirst) {
                        newlyListed = listing.photos.map { ContentUris.parseId(it.uri) }
                        newestFirst = false
                    } else {
                        after = listing.photos.lastOrNull()
                    }
                    val page = budget.admit(listing.photos) { it.uri.toString() }
                    val batchPending = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
                    val batchReview = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
                    val batchCache = linkedMapOf<String, CachedMatch>()
                    for (metadata in page) {
                        job.check(); media.requireScope(scope); checkReferences(referencesVersion, currentReferencesVersion)
                        if (!photoAllowed(metadata.uri)) continue
                        var usedBytes = 0
                        val bytes = buffer ?: ByteArray(MediaStorePhotoGuard.MAX_ENCODED_BYTES + 1).also { buffer = it }
                        try {
                            val before = media.current(metadata, job)
                            if (before == null || !metadata.sameRevision(before)) { unavailable++; continue }
                            val encoded = media.readEncoded(before, job, bytes)
                            usedBytes = encoded.byteCount
                            val revision = before.revision(encoded.sha256)
                            // Provider metadata is only a hint; unchanged bytes are still required.
                            val cached = reusable[revision.mediaId]?.takeIf {
                                it.metadata.sameRevision(before) && it.hash == encoded.sha256
                            }
                            val match = cached?.match ?: run {
                                val bitmap = media.decode(encoded, job, bytes)
                                val faces = try { analyzePhoto(bitmap) } finally { bitmap.recycle() }
                                val plan = planner.plan(ownerId, listOf(DetectedPhoto(revision, faces.map { it.embedding })), approved, emptyLedger)
                                PhotoMatch(plan.pendingByFriend.keys, plan.reviewByFriend.keys)
                            }
                            job.check(); media.requireScope(scope); checkReferences(referencesVersion, currentReferencesVersion)
                            val actual = media.current(before, job)
                            if (actual == null || !before.sameRevision(actual)) { unavailable++; continue }
                            if (nextMatches.size + batchCache.size < MAX_CACHED_DECISIONS) {
                                batchCache[revision.mediaId] = CachedMatch(before, encoded.sha256, match)
                            }
                            val row = MatchedGalleryPhoto(before.uri, revision, before.dateMillis, before, encoded.sha256, scope)
                            for (friend in match.suggestedFriends) {
                                if (ledger.isPending(ownerId, friend, revision)) {
                                    batchPending.getOrPut(friend) { mutableListOf() }.add(row)
                                }
                            }
                            for (friend in match.reviewFriends) {
                                if (ledger.isPending(ownerId, friend, revision)) {
                                    batchReview.getOrPut(friend) { mutableListOf() }.add(row)
                                }
                            }
                        } catch (error: FaceAnalysisException) {
                            if (error.reason == FaceAnalysisException.Reason.MODEL_UNAVAILABLE) throw GalleryScanAbort(GalleryMatchFailure.MODEL_UNAVAILABLE)
                            unavailable++
                        } catch (_: java.io.IOException) { job.check(); unavailable++ }
                        catch (_: IllegalArgumentException) { unavailable++ }
                        finally {
                            bytes.fill(0, toIndex = if (usedBytes > 0) usedBytes else bytes.size)
                            scanned++
                        }
                    }
                    for (row in (batchPending.values.flatten() + batchReview.values.flatten()).distinctBy { it.photo.mediaId }) {
                        job.check(); checkReferences(referencesVersion, currentReferencesVersion)
                        if (!media.revalidate(row, job, scratch)) throw GalleryScanAbort(GalleryMatchFailure.SOURCE_CHANGED)
                    }
                    fun stillPending(byFriend: Map<String, List<MatchedGalleryPhoto>>) =
                        byFriend.mapValues { (friend, photos) ->
                            val revisions = ledger.pending(ownerId, friend, photos.map { it.photo }).toSet()
                            photos.filter { it.photo in revisions }
                        }.filterValues { it.isNotEmpty() }
                    val suggestedBatch = stillPending(batchPending)
                    val reviewBatch = stillPending(batchReview)
                    job.check(); media.requireScope(scope); checkReferences(referencesVersion, currentReferencesVersion)
                    nextMatches.putAll(batchCache)
                    synchronized(lock) {
                        if (!closed && !job.cancelled.get()) {
                            scanCache = CompletedScan(ownerId, scope, referencesVersion, policy, nextMatches)
                        }
                    }
                    suggestedBatch.forEach { (friend, photos) -> pending.getOrPut(friend) { mutableListOf() }.addAll(photos) }
                    reviewBatch.forEach { (friend, photos) -> review.getOrPut(friend) { mutableListOf() }.addAll(photos) }
                    if (hasMore && budget.remaining > 0) {
                        val delta = GalleryMatchResult(suggestedBatch, reviewBatch, scanned, unavailable, true, referencesVersion)
                        main.post { if (!job.cancelled.get()) onBatch(delta) }
                    }
                } while (hasMore && budget.remaining > 0)
                GalleryMatchOutcome.Success(GalleryMatchResult(pending, review, scanned, unavailable, hasMore, referencesVersion))
            } catch (error: GalleryScanAbort) {
                if (error.reason != GalleryMatchFailure.CANCELLED) synchronized(lock) { scanCache = null }
                GalleryMatchOutcome.Failure(error.reason)
            } catch (_: SecurityException) {
                synchronized(lock) { scanCache = null }
                GalleryMatchOutcome.Failure(GalleryMatchFailure.ACCESS_CHANGED)
            } catch (_: OperationCanceledException) {
                if (!job.cancelled.get()) synchronized(lock) { scanCache = null }
                GalleryMatchOutcome.Failure(if (job.cancelled.get()) GalleryMatchFailure.CANCELLED else GalleryMatchFailure.ACCESS_CHANGED)
            } catch (_: Exception) {
                synchronized(lock) { scanCache = null }
                GalleryMatchOutcome.Failure(GalleryMatchFailure.FAILED)
            } finally { buffer?.fill(0) }
            main.post {
                callback(if (job.cancelled.get()) GalleryMatchOutcome.Failure(GalleryMatchFailure.CANCELLED) else outcome)
            }
        }
        return job
    }

    /** Check on the thumbnail or handoff worker immediately before using this individual row. */
    fun revalidate(photo: MatchedGalleryPhoto, version: String, currentVersion: () -> String): Boolean {
        check(Looper.myLooper() != Looper.getMainLooper())
        val job = GalleryMatchJob()
        synchronized(lock) { if (closed) return false; jobs.add(job) }
        return try {
            checkReferences(version, currentVersion)
            val valid = media.revalidate(photo, job)
            checkReferences(version, currentVersion)
            job.check()
            valid
        } catch (_: Exception) { false }
        finally { synchronized(lock) { jobs.remove(job) } }
    }

    private fun submit(job: GalleryMatchJob, reject: (GalleryMatchFailure) -> Unit, block: () -> Unit) {
        synchronized(lock) {
            if (closed) { main.post { reject(GalleryMatchFailure.CLOSED) }; return }
            jobs.add(job)
            try {
                worker.execute { try { block() } finally { synchronized(lock) { jobs.remove(job) } } }
            } catch (_: RejectedExecutionException) {
                jobs.remove(job)
                main.post { reject(GalleryMatchFailure.BUSY) }
            }
        }
    }
    private fun checkReferences(expected: String, current: () -> String) {
        val actual = try { current() } catch (_: Exception) { throw GalleryScanAbort(GalleryMatchFailure.REFERENCES_CHANGED) }
        if (actual != expected) throw GalleryScanAbort(GalleryMatchFailure.REFERENCES_CHANGED)
    }

    internal fun clearCache() = synchronized(lock) { scanCache = null }

    override fun close() {
        synchronized(lock) {
            closed = true
            scanCache = null
            jobs.toList().forEach(GalleryMatchJob::cancel)
            worker.shutdown() // Cancelled queued work still delivers a terminal callback and releases owned buffers.
        }
    }
    companion object {
        const val MAX_PHOTOS = GalleryIndexPlanner.MAX_ENTRIES
        internal const val FIRST_PAGE_SIZE = 8
        internal const val PAGE_SIZE = 32
        private const val MAX_CACHED_DECISIONS = 4096
        const val MAX_REFERENCES = 128
    }
}
