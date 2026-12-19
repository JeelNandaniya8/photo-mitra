package org.jeelunbound.photofriends.core

import java.util.Collections
import kotlin.math.sqrt

/** Sensitive model output; never log, stringify, or send without recipient-bound encryption. */
class FaceEmbedding(modelVersion: String, values: FloatArray) {
    val modelVersion: String = modelVersion.also {
        require(it.isNotBlank() && it.length <= 128) { "Invalid model version" }
    }
    private val vector: DoubleArray

    init {
        require(values.isNotEmpty() && values.size <= 4096 && values.all(Float::isFinite)) {
            "Invalid embedding"
        }
        val magnitude = sqrt(values.sumOf { it.toDouble() * it.toDouble() })
        require(magnitude.isFinite() && magnitude > 0.0) { "Invalid embedding magnitude" }
        vector = DoubleArray(values.size) { values[it].toDouble() / magnitude }
    }

    /** Only for a caller-owned, transient inference result after its last comparison. */
    fun clearTransient() { vector.fill(0.0) }

    internal val dimension: Int get() = vector.size

    /** Narrow codec access. The caller owns this copy and must clear it after serialization. */
    internal fun copyNormalizedValues(): FloatArray = FloatArray(vector.size) { vector[it].toFloat() }

    internal fun cosine(other: FaceEmbedding): Double {
        require(modelVersion == other.modelVersion && vector.size == other.vector.size) {
            "Incompatible embedding models"
        }
        return vector.indices.sumOf { vector[it] * other.vector[it] }.coerceIn(-1.0, 1.0)
    }

    override fun toString(): String = "FaceEmbedding(redacted)"
}

data class FriendReference(val friendId: String, val embedding: FaceEmbedding) {
    init {
        require(friendId.isNotBlank() && friendId.length <= 256) { "Invalid friend identifier" }
    }
}

sealed interface FaceDecision {
    data class Match(val friendId: String, val score: Double) : FaceDecision
    class ReviewRequired internal constructor(candidateIds: List<String>) : FaceDecision {
        val candidateIds: List<String> = Collections.unmodifiableList(candidateIds.toList())
        override fun toString(): String = "ReviewRequired(redacted)"
    }
    data object NoMatch : FaceDecision
}

/**
 * Compares real embeddings supplied by an on-device model adapter, not image pixels.
 * No default threshold: device/model calibration is required before production use.
 */
class FaceMatchingPolicy(private val threshold: Double, private val ambiguityMargin: Double) {
    init {
        require(threshold.isFinite() && threshold in -1.0..1.0) { "Invalid threshold" }
        require(ambiguityMargin.isFinite() && ambiguityMargin in 0.0..2.0) { "Invalid margin" }
    }

    fun identify(face: FaceEmbedding, approvedFriends: List<FriendReference>): FaceDecision {
        require(approvedFriends.map { it.friendId }.distinct().size == approvedFriends.size) {
            "Duplicate friend reference"
        }
        val ranked = approvedFriends.map { it.friendId to face.cosine(it.embedding) }
            .sortedByDescending { it.second }
        val best = ranked.firstOrNull() ?: return FaceDecision.NoMatch
        if (best.second < threshold) return FaceDecision.NoMatch
        val runnerUp = ranked.getOrNull(1)
        if (runnerUp != null && best.second - runnerUp.second <= ambiguityMargin) {
            return FaceDecision.ReviewRequired(ranked.filter { (_, score) ->
                score >= threshold && best.second - score <= ambiguityMargin
            }.map { it.first })
        }
        return FaceDecision.Match(best.first, best.second)
    }
}
