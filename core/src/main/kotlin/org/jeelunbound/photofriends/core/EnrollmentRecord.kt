package org.jeelunbound.photofriends.core

import java.time.Instant

internal fun enrollmentIdentifier(value: String, maximum: Int): String = value.also {
    require(it.isNotBlank() && it.length <= maximum && it.none(Char::isISOControl)) { "Invalid enrollment context" }
    // Reject malformed UTF-16 rather than hashing different invalid identifiers to the same UTF-8 replacement.
    require(it.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == it) { "Invalid enrollment context" }
}

/** Explicit notice acceptance for LOCAL self-enrollment only, not identity proof or reference exchange. */
class EnrollmentConsent(version: String, val acceptedAt: Instant) {
    val version: String = enrollmentIdentifier(version, 128)
    init {
        require(acceptedAt >= Instant.EPOCH && acceptedAt <= Instant.parse("9999-12-31T23:59:59.999999999Z")) {
            "Invalid consent timestamp"
        }
    }
    override fun toString(): String = "EnrollmentConsent(redacted)"
}

/** The local enrollment feature supplies a scoped ownerId. A record does not authenticate a user. */
class EnrollmentRecord(ownerId: String, val embedding: FaceEmbedding, val consent: EnrollmentConsent) {
    val ownerId: String = enrollmentIdentifier(ownerId, 256)
    val modelVersion: String = enrollmentIdentifier(embedding.modelVersion, 128)
    init { require(embedding.dimension == TEMPLATE_DIMENSION) { "Enrollment requires a 128-value template" } }
    override fun toString(): String = "EnrollmentRecord(redacted)"

    companion object { const val TEMPLATE_DIMENSION = 128 }
}

/** Local-only persistence. replace may commit before reporting a key-cleanup/storage error: reload before retrying. */
interface EnrollmentStore {
    fun load(ownerId: String): EnrollmentRecord?
    fun replace(ownerId: String, record: EnrollmentRecord)
    fun delete(ownerId: String)
}
