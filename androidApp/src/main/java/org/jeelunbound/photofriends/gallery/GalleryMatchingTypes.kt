package org.jeelunbound.photofriends.gallery

import android.net.Uri
import android.os.CancellationSignal
import java.io.Closeable
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.jeelunbound.photofriends.core.PhotoRevision

/** A real MediaStore image revision. Contains no face features or inferred identity diagnostics. */
class MatchedGalleryPhoto internal constructor(
    val uri: Uri,
    val photo: PhotoRevision,
    val dateMillis: Long,
    internal val metadata: MediaImageMetadata,
    internal val sha256: String,
    internal val accessScope: String,
) {
    override fun toString(): String = "MatchedGalleryPhoto(redacted)"
}

class GalleryMatchResult internal constructor(
    pendingByFriend: Map<String, List<MatchedGalleryPhoto>>,
    reviewByFriend: Map<String, List<MatchedGalleryPhoto>>,
    val scannedCount: Int,
    val unavailableCount: Int,
    val truncated: Boolean,
    val referencesVersion: String,
) {
    val pendingByFriend: Map<String, List<MatchedGalleryPhoto>> = Collections.unmodifiableMap(
        pendingByFriend.mapValues { Collections.unmodifiableList(it.value.toList()) },
    )
    val reviewByFriend: Map<String, List<MatchedGalleryPhoto>> = Collections.unmodifiableMap(
        reviewByFriend.mapValues { Collections.unmodifiableList(it.value.toList()) },
    )
    val reviewRequired: List<MatchedGalleryPhoto> = Collections.unmodifiableList(
        this.reviewByFriend.values.asSequence().flatten().distinctBy { it.photo }.toList(),
    )
    override fun toString(): String = "GalleryMatchResult(redacted)"
}

enum class GalleryMatchFailure {
    NO_ACCESS, ACCESS_CHANGED, REFERENCES_CHANGED, SOURCE_CHANGED,
    INVALID_REQUEST, MODEL_UNAVAILABLE, CANCELLED, BUSY, CLOSED, FAILED,
}

sealed interface GalleryMatchOutcome {
    class Success(val result: GalleryMatchResult) : GalleryMatchOutcome {
        override fun toString(): String = "GalleryMatchOutcome.Success(redacted)"
    }
    class Failure(val reason: GalleryMatchFailure) : GalleryMatchOutcome
}

/** Cancels OS reads immediately; already-running native inference is discarded once it relinquishes the bitmap. */
class GalleryMatchJob internal constructor() {
    internal val signal = CancellationSignal()
    internal val cancelled = AtomicBoolean()
    private val input = AtomicReference<Closeable?>()
    fun cancel() {
        cancelled.set(true)
        signal.cancel()
        try { input.getAndSet(null)?.close() } catch (_: Exception) { }
    }
    internal fun track(value: Closeable) {
        input.set(value)
        if (cancelled.get()) { try { input.getAndSet(null)?.close() } catch (_: Exception) { }; check() }
    }
    internal fun untrack(value: Closeable) { input.compareAndSet(value, null) }
    internal fun check() { if (cancelled.get()) throw GalleryScanAbort(GalleryMatchFailure.CANCELLED) }
}

internal class GalleryScanAbort(val reason: GalleryMatchFailure) : IllegalStateException("Gallery scan unavailable")
