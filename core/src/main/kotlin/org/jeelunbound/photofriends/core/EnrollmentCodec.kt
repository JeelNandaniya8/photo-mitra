package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.time.Instant

/** Bounded private-record serialization; callers must encrypt immediately and clear returned plaintext bytes. */
object EnrollmentCodec {
    const val MAX_BYTES = 4096
    private const val MAGIC = 0x50464531 // PFE1

    fun encode(record: EnrollmentRecord): ByteArray {
        val working = ByteArray(MAX_BYTES)
        val values = record.embedding.copyNormalizedValues()
        return try {
            val buffer = ByteBuffer.wrap(working)
            buffer.putInt(MAGIC)
            buffer.putIdentifier(record.ownerId)
            buffer.putIdentifier(record.modelVersion)
            buffer.putIdentifier(record.consent.version)
            buffer.putLong(record.consent.acceptedAt.epochSecond)
            buffer.putInt(record.consent.acceptedAt.nano)
            buffer.putShort(EnrollmentRecord.TEMPLATE_DIMENSION.toShort())
            values.forEach(buffer::putFloat)
            working.copyOf(buffer.position())
        } finally {
            working.fill(0)
            values.fill(0f)
        }
    }

    fun decode(expectedOwnerId: String, encoded: ByteArray): EnrollmentRecord {
        enrollmentIdentifier(expectedOwnerId, 256)
        require(encoded.size in 1..MAX_BYTES) { "Invalid enrollment data" }
        val values = FloatArray(EnrollmentRecord.TEMPLATE_DIMENSION)
        return try {
            val buffer = ByteBuffer.wrap(encoded)
            require(buffer.int == MAGIC)
            val owner = buffer.readIdentifier(256)
            require(owner == expectedOwnerId)
            val model = buffer.readIdentifier(128)
            val consent = buffer.readIdentifier(128)
            val seconds = buffer.long
            val nanos = buffer.int
            require(nanos in 0..999_999_999)
            require(buffer.short.toInt() == EnrollmentRecord.TEMPLATE_DIMENSION)
            require(buffer.remaining() == EnrollmentRecord.TEMPLATE_DIMENSION * Float.SIZE_BYTES)
            for (index in values.indices) values[index] = buffer.float
            EnrollmentRecord(owner, FaceEmbedding(model, values), EnrollmentConsent(consent, Instant.ofEpochSecond(seconds, nanos.toLong())))
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid enrollment data")
        } finally {
            values.fill(0f)
        }
    }

    private fun ByteBuffer.putIdentifier(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        try { putShort(bytes.size.toShort()); put(bytes) } finally { bytes.fill(0) }
    }

    private fun ByteBuffer.readIdentifier(maximum: Int): String {
        val length = short.toInt() and 0xffff
        require(length in 1..maximum * 3 && remaining() >= length)
        val bytes = ByteArray(length)
        return try {
            get(bytes)
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            enrollmentIdentifier(decoder.decode(ByteBuffer.wrap(bytes)).toString(), maximum)
        } finally { bytes.fill(0) }
    }
}
