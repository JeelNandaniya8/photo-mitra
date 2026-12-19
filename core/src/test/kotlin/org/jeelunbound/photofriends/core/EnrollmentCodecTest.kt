package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Synthetic vectors only. These tests do not measure real face recognition or verify a person's identity. */
class EnrollmentCodecTest {
    private val accepted = Instant.parse("2026-11-21T00:00:00.123456789Z")
    private fun record(owner: String = "owner", model: String = "test-model", version: String = "local-enrollment-v1", dimension: Int = 128) =
        EnrollmentRecord(owner, FaceEmbedding(model, FloatArray(dimension) { if (it == 0) 3f else if (it == 1) 4f else 0f }), EnrollmentConsent(version, accepted))

    @Test fun roundTripPreservesOwnerModelConsentAndTemplate() {
        val original = record()
        val encoded = EnrollmentCodec.encode(original)
        try {
            val restored = EnrollmentCodec.decode("owner", encoded)
            assertEquals(original.ownerId, restored.ownerId)
            assertEquals(original.modelVersion, restored.modelVersion)
            assertEquals(original.consent.version, restored.consent.version)
            assertEquals(accepted, restored.consent.acceptedAt)
            assertArrayEquals(original.embedding.copyNormalizedValues(), restored.embedding.copyNormalizedValues(), .000001f)
        } finally { encoded.fill(0) }
    }
    @Test fun anotherOwnerCannotDecodeTheRecord() {
        val encoded = EnrollmentCodec.encode(record())
        try { assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("another", encoded) } }
        finally { encoded.fill(0) }
    }
    @Test fun everyTruncatedPrefixAndTrailingBytesAreRejected() {
        val encoded = EnrollmentCodec.encode(record())
        try {
            for (size in 0 until encoded.size) {
                val truncated = encoded.copyOf(size)
                try { assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("owner", truncated) } }
                finally { truncated.fill(0) }
            }
            val trailing = encoded + 0.toByte()
            try { assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("owner", trailing) } }
            finally { trailing.fill(0) }
        } finally { encoded.fill(0) }
    }
    @Test fun malformedHeaderFloatDimensionAndTimestampAreRejected() {
        val original = EnrollmentCodec.encode(record())
        val buffer = ByteBuffer.wrap(original)
        buffer.int
        repeat(3) { val size = buffer.short.toInt() and 0xffff; buffer.position(buffer.position() + size) }
        val timestamp = buffer.position()
        val dimensions = timestamp + Long.SIZE_BYTES + Int.SIZE_BYTES
        val vectors = dimensions + Short.SIZE_BYTES
        fun rejects(change: (ByteBuffer) -> Unit) {
            val bytes = original.copyOf()
            try { change(ByteBuffer.wrap(bytes)); assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("owner", bytes) } }
            finally { bytes.fill(0) }
        }
        try {
            rejects { it.putInt(0, 0) }
            rejects { it.putShort(dimensions, 127) }
            rejects { it.putInt(timestamp + Long.SIZE_BYTES, 1_000_000_000) }
            rejects { it.putFloat(vectors, Float.NaN) }
            rejects { b -> repeat(128) { b.putFloat(vectors + it * Float.SIZE_BYTES, 0f) } }
            rejects { it.putShort(Int.SIZE_BYTES, Short.MAX_VALUE) }
        } finally { original.fill(0) }
        assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("owner", ByteArray(EnrollmentCodec.MAX_BYTES + 1)) }
    }
    @Test fun malformedUtf8IsRejectedWithoutReplacementCharacters() {
        val encoded = EnrollmentCodec.encode(record())
        try {
            encoded[Int.SIZE_BYTES + Short.SIZE_BYTES] = 0xc0.toByte()
            assertThrows(IllegalArgumentException::class.java) { EnrollmentCodec.decode("owner", encoded) }
        } finally { encoded.fill(0) }
    }
    @Test fun identifierAndTemplateBoundsAreEnforced() {
        assertThrows(IllegalArgumentException::class.java) { record(owner = " ") }
        assertThrows(IllegalArgumentException::class.java) { record(owner = "a".repeat(257)) }
        assertThrows(IllegalArgumentException::class.java) { record(owner = "owner\u0000") }
        assertThrows(IllegalArgumentException::class.java) { record(owner = "\uD800") }
        assertThrows(IllegalArgumentException::class.java) { record(model = "a".repeat(129)) }
        assertThrows(IllegalArgumentException::class.java) { record(version = "a".repeat(129)) }
        assertThrows(IllegalArgumentException::class.java) { record(dimension = 127) }
        assertThrows(IllegalArgumentException::class.java) { record(dimension = 129) }
    }
    @Test fun maximumUnicodeIdentifiersStillFitTheBoundedFormat() {
        val original = record(owner = "界".repeat(256), model = "模".repeat(128), version = "同".repeat(128))
        val encoded = EnrollmentCodec.encode(original)
        try {
            assertTrue(encoded.size < EnrollmentCodec.MAX_BYTES)
            assertEquals(original.modelVersion, EnrollmentCodec.decode(original.ownerId, encoded).modelVersion)
        } finally { encoded.fill(0) }
    }
    @Test fun consentMustBeExplicitVersionedAndHaveABoundedTimestamp() {
        assertThrows(IllegalArgumentException::class.java) { EnrollmentConsent("", accepted) }
        assertThrows(IllegalArgumentException::class.java) { EnrollmentConsent("v1", Instant.EPOCH.minusNanos(1)) }
        assertThrows(IllegalArgumentException::class.java) { EnrollmentConsent("v1", Instant.MAX) }
    }
    @Test fun copiedTemplateCannotMutateTheStoredEmbeddingAndDiagnosticsAreRedacted() {
        val original = record()
        original.embedding.copyNormalizedValues().fill(0f)
        val match = FaceMatchingPolicy(.9, .05).identify(original.embedding, listOf(FriendReference("friend", record().embedding)))
        assertTrue(match is FaceDecision.Match)
        assertEquals("EnrollmentRecord(redacted)", original.toString())
        assertEquals("EnrollmentConsent(redacted)", original.consent.toString())
    }
}
