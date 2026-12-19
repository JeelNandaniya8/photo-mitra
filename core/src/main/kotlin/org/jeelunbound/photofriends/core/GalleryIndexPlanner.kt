package org.jeelunbound.photofriends.core

import java.util.Collections

private fun indexKey(value: String, maximum: Int = 256): String = value.also {
    require(it.isNotBlank() && it.length <= maximum && it.none(Char::isISOControl)) { "Invalid index context" }
}

/** PAGE never asserts that photos absent from this page were deleted or lost permission. */
enum class GalleryListingKind { PAGE, COMPLETE }

/** Bounds the rows visited by a scan and admits a media ID only once, even if its sort key moves. */
class GalleryPageBudget(private val maximum: Int = GalleryIndexPlanner.MAX_ENTRIES) {
    init { require(maximum in 1..GalleryIndexPlanner.MAX_ENTRIES) }
    private val seen = HashSet<String>()
    var remaining: Int = maximum
        private set

    fun <T> admit(page: List<T>, mediaId: (T) -> String): List<T> {
        require(page.size <= remaining)
        remaining -= page.size
        return page.filter { seen.add(mediaId(it)) }
    }
}

class GalleryListing(photos: List<PhotoRevision>, accessScope: String, val kind: GalleryListingKind) {
    val accessScope = indexKey(accessScope)
    val photos: List<PhotoRevision> = Collections.unmodifiableList(boundedSnapshot(photos, GalleryIndexPlanner.MAX_ENTRIES))
    init { require(this.photos.distinctBy { it.mediaId }.size == this.photos.size) { "Duplicate media identifier" } }
    override fun toString(): String = "GalleryListing(redacted)"
}

class IndexedPhoto(val photo: PhotoRevision, modelVersion: String) {
    val modelVersion = indexKey(modelVersion, 128)
    override fun toString(): String = "IndexedPhoto(redacted)"
}

/** Metadata only. A future embedding cache still needs encrypted storage and fresh OS-access checks. */
class GalleryIndexSnapshot(ownerId: String, accessScope: String, entries: List<IndexedPhoto>) {
    val ownerId = indexKey(ownerId)
    val accessScope = indexKey(accessScope)
    val entries: List<IndexedPhoto> = Collections.unmodifiableList(boundedSnapshot(entries, GalleryIndexPlanner.MAX_ENTRIES))
    init { require(this.entries.distinctBy { it.photo.mediaId }.size == this.entries.size) { "Duplicate cached media identifier" } }
    override fun toString(): String = "GalleryIndexSnapshot(redacted)"
}

class GalleryScanPlan internal constructor(
    toScan: List<PhotoRevision>,
    invalidateCached: List<PhotoRevision>,
    retain: List<IndexedPhoto>,
) {
    val toScan: List<PhotoRevision> = Collections.unmodifiableList(toScan.toList())
    /** Invalidates recognition-cache entries only, never original photos or sharing history. */
    val invalidateCached: List<PhotoRevision> = Collections.unmodifiableList(invalidateCached.toList())
    /** Retained metadata is not evidence that a URI can currently be read. */
    val retain: List<IndexedPhoto> = Collections.unmodifiableList(retain.toList())
    override fun toString(): String = "GalleryScanPlan(redacted)"
}

class ScanTicket(ownerId: String, val photo: PhotoRevision, accessScope: String, modelVersion: String) {
    val ownerId = indexKey(ownerId)
    val accessScope = indexKey(accessScope)
    val modelVersion = indexKey(modelVersion, 128)
    override fun toString(): String = "ScanTicket(redacted)"
}

/** Pure metadata planning. It does not read photos, run a model, or store embeddings. */
class GalleryIndexPlanner {
    fun plan(actorId: String, previous: GalleryIndexSnapshot, current: GalleryListing, modelVersion: String): GalleryScanPlan {
        require(actorId == previous.ownerId) { "Account does not own this index" }
        indexKey(modelVersion, 128)
        val sameScope = previous.accessScope == current.accessScope
        val cached = previous.entries.associateBy { it.photo.mediaId }
        val listed = current.photos.associateBy { it.mediaId }
        val scan = current.photos.filter { photo ->
            val existing = cached[photo.mediaId]
            !sameScope || existing?.photo != photo || existing.modelVersion != modelVersion
        }
        val retain = mutableListOf<IndexedPhoto>()
        val invalidate = mutableListOf<PhotoRevision>()
        previous.entries.forEach { entry ->
            val visible = listed[entry.photo.mediaId]
            val reusable = sameScope && entry.modelVersion == modelVersion &&
                (visible == entry.photo || (visible == null && current.kind == GalleryListingKind.PAGE))
            if (reusable) retain.add(entry) else invalidate.add(entry.photo)
        }
        return GalleryScanPlan(scan, invalidate, retain)
    }

    /**
     * A store must evaluate this using fresh access/revision state under the same lock
     * as its cache write. This predicate alone is not an atomic permission boundary.
     */
    fun acceptsResult(
        actorId: String,
        ticket: ScanTicket,
        currentAccessScope: String,
        currentModelVersion: String,
        currentPhoto: PhotoRevision?,
    ): Boolean {
        require(actorId == ticket.ownerId) { "Account does not own this scan" }
        return ticket.accessScope == currentAccessScope && ticket.modelVersion == currentModelVersion && ticket.photo == currentPhoto
    }

    companion object { const val MAX_ENTRIES = 20_000 }
}
