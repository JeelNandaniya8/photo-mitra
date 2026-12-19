package org.jeelunbound.photofriends.core

import java.util.Collections

/** Model-adapter input. Face vectors stay transient and are never included in diagnostics. */
class DetectedPhoto(val photo: PhotoRevision, faces: List<FaceEmbedding>) {
    val faces: List<FaceEmbedding>
    init {
        this.faces = Collections.unmodifiableList(boundedSnapshot(faces, PhotoMatchPlanner.MAX_FACES_PER_PHOTO))
    }
    override fun toString(): String = "DetectedPhoto(redacted)"
}

class PhotoMatchPlan internal constructor(
    pendingByFriend: Map<String, List<PhotoRevision>>,
    reviewRequired: List<PhotoRevision>,
    reviewByFriend: Map<String, List<PhotoRevision>>,
    unmatched: List<PhotoRevision>,
) {
    val pendingByFriend: Map<String, List<PhotoRevision>> = Collections.unmodifiableMap(pendingByFriend.mapValues { Collections.unmodifiableList(it.value.toList()) })
    val reviewRequired: List<PhotoRevision> = Collections.unmodifiableList(reviewRequired.toList())
    val reviewByFriend: Map<String, List<PhotoRevision>> = Collections.unmodifiableMap(reviewByFriend.mapValues { Collections.unmodifiableList(it.value.toList()) })
    val unmatched: List<PhotoRevision> = Collections.unmodifiableList(unmatched.toList())
    override fun toString(): String = "PhotoMatchPlan(redacted)"
}

/**
 * Connects on-device model outputs to the existing per-friend intent ledger.
 * This is not an image detector or a model-accuracy result. Inputs must come from
 * an actual model and an authenticated, currently approved friend-reference list.
 * Planning never marks a photo shared or changes the ledger.
 */
class PhotoMatchPlanner(private val policy: FaceMatchingPolicy) {
    fun plan(
        actorId: String,
        photos: List<DetectedPhoto>,
        approvedFriends: List<FriendReference>,
        ledger: ShareLedger,
    ): PhotoMatchPlan {
        ledger.authorize(actorId)
        require(photos.size <= MAX_PHOTOS_PER_BATCH) { "Photo batch too large" }
        require(approvedFriends.size <= MAX_FRIEND_REFERENCES) { "Friend batch too large" }
        val batch = boundedSnapshot(photos, MAX_PHOTOS_PER_BATCH)
        val references = boundedSnapshot(approvedFriends, MAX_FRIEND_REFERENCES)
        require(batch.map { it.photo.mediaId }.distinct().size == batch.size) { "Duplicate photo in batch" }
        require(references.map { it.friendId }.distinct().size == references.size) { "Duplicate friend reference" }
        require(references.all { it.friendId != actorId && it.friendId.none(Char::isISOControl) }) { "Invalid friend reference" }
        val comparisons = batch.sumOf { it.faces.size.toLong() } * references.size
        require(comparisons <= MAX_COMPARISONS) { "Match batch too large; process smaller chunks" }

        val candidates = linkedMapOf<String, MutableList<PhotoRevision>>()
        val manualCandidates = linkedMapOf<String, MutableList<PhotoRevision>>()
        val review = mutableListOf<PhotoRevision>()
        val unmatched = mutableListOf<PhotoRevision>()
        for (photo in batch) {
            val people = linkedSetOf<String>()
            val uncertainPeople = linkedSetOf<String>()
            for (face in photo.faces) {
                when (val decision = policy.identify(face, references)) {
                    is FaceDecision.Match -> people.add(decision.friendId)
                    is FaceDecision.ReviewRequired -> uncertainPeople.addAll(decision.candidateIds)
                    FaceDecision.NoMatch -> Unit
                }
            }
            when {
                // Conservative policy: one ambiguous face keeps the entire photo out
                // of automatic preselection until the user has reviewed it.
                uncertainPeople.isNotEmpty() -> {
                    review.add(photo.photo)
                    (people + uncertainPeople).forEach { friend ->
                        manualCandidates.getOrPut(friend) { mutableListOf() }.add(photo.photo)
                    }
                }
                people.isEmpty() -> unmatched.add(photo.photo)
                else -> people.forEach { friend -> candidates.getOrPut(friend) { mutableListOf() }.add(photo.photo) }
            }
        }
        fun pendingFor(byFriend: Map<String, List<PhotoRevision>>) =
            byFriend.mapValues { (friend, revisions) -> ledger.pending(actorId, friend, revisions) }
                .filterValues { it.isNotEmpty() }
        return PhotoMatchPlan(pendingFor(candidates), review, pendingFor(manualCandidates), unmatched)
    }

    companion object {
        const val MAX_PHOTOS_PER_BATCH = 256
        const val MAX_FACES_PER_PHOTO = 32
        const val MAX_FRIEND_REFERENCES = 512
        const val MAX_COMPARISONS = 16_384L
    }
}
