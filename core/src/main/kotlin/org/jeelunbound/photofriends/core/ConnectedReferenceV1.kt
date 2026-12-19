package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import kotlin.math.abs

/** Candidate wire format. Only the authenticated envelope carries identities and revision metadata. */
object ConnectedReferenceV1 {
    const val WIRE_MODEL = "pm-sface-reference-v1"
    const val EMBEDDING_MODEL = "ocv413-sface1-0ba9fbfa01b5270c96627c4ef784da859931e02f04419c829e83484087c34e79"
    private const val MAGIC = 0x504d5231 // PMR1
    private const val BYTES = Int.SIZE_BYTES + EnrollmentRecord.TEMPLATE_DIMENSION * Float.SIZE_BYTES

    fun encode(embedding: FaceEmbedding): ByteArray {
        require(embedding.modelVersion == EMBEDDING_MODEL && embedding.dimension == EnrollmentRecord.TEMPLATE_DIMENSION)
        val values = embedding.copyNormalizedValues()
        return try {
            ByteBuffer.allocate(BYTES).putInt(MAGIC).apply {
                values.forEach { putFloat(if (it == 0f) 0f else it) }
            }.array()
        } finally { values.fill(0f) }
    }

    fun decode(payload: ByteArray): FaceEmbedding {
        require(payload.size == BYTES)
        val buffer = ByteBuffer.wrap(payload)
        require(buffer.int == MAGIC)
        val values = FloatArray(EnrollmentRecord.TEMPLATE_DIMENSION)
        try {
            for (i in values.indices) {
                val value = buffer.float
                require(value.isFinite() && value.toRawBits() != Int.MIN_VALUE)
                values[i] = value
            }
            require(abs(values.sumOf { it.toDouble() * it.toDouble() } - 1.0) <= 0.00001)
            return FaceEmbedding(EMBEDDING_MODEL, values)
        } finally { values.fill(0f) }
    }
}
