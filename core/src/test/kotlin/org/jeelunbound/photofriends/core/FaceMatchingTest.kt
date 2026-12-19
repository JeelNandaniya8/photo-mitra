package org.jeelunbound.photofriends.core

import org.junit.Assert.*
import org.junit.Test

/** Synthetic vectors test policy only; these are not real-photo accuracy results. */
class FaceMatchingTest {
    private fun vector(vararg values: Float) = FaceEmbedding("test-model-v1", values)
    private val policy = FaceMatchingPolicy(threshold = 0.8, ambiguityMargin = 0.05)

    @Test fun `strong unique reference matches only the approved friend`() {
        val result = policy.identify(
            vector(1f, 0f),
            listOf(FriendReference("john", vector(1f, 0f)), FriendReference("mohan", vector(0f, 1f))),
        )
        assertEquals(FaceDecision.Match("john", 1.0), result)
    }

    @Test fun `ambiguous friends need review rather than an automatic match`() {
        val result = policy.identify(vector(1f, 0f), listOf(
            FriendReference("john", vector(1f, 0f)), FriendReference("mohan", vector(1f, 0.01f)),
            FriendReference("other", vector(0f, 1f)),
        )) as FaceDecision.ReviewRequired
        assertEquals(listOf("john", "mohan"), result.candidateIds)
    }

    @Test fun `a close runner up below threshold triggers review without becoming a candidate`() {
        val result = policy.identify(vector(1f, 0f), listOf(
            FriendReference("plausible", vector(.82f, .572f)),
            FriendReference("below-threshold", vector(.78f, .626f)),
        )) as FaceDecision.ReviewRequired
        assertEquals(listOf("plausible"), result.candidateIds)
    }

    @Test fun `low confidence and missing references yield no match`() {
        assertEquals(FaceDecision.NoMatch, policy.identify(vector(1f, 0f), emptyList()))
        assertEquals(FaceDecision.NoMatch, policy.identify(vector(1f, 0f), listOf(FriendReference("john", vector(0f, 1f)))))
    }

    @Test fun `different models and malformed vectors are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { vector(Float.NaN, 0f) }
        assertThrows(IllegalArgumentException::class.java) { vector(0f, 0f) }
        assertThrows(IllegalArgumentException::class.java) {
            policy.identify(vector(1f, 0f), listOf(FriendReference("john", FaceEmbedding("another", floatArrayOf(1f, 0f)))))
        }
        assertThrows(IllegalArgumentException::class.java) {
            policy.identify(vector(1f, 0f), listOf(FriendReference("john", vector(1f, 0f, 0f))))
        }
    }

    @Test fun `input array cannot mutate a stored biometric reference and diagnostics redact it`() {
        val raw = floatArrayOf(1f, 0f)
        val reference = FaceEmbedding("test-model-v1", raw)
        raw[0] = 0f
        raw[1] = 1f
        assertEquals(FaceDecision.Match("john", 1.0), policy.identify(vector(1f, 0f), listOf(FriendReference("john", reference))))
        assertEquals("FaceEmbedding(redacted)", reference.toString())
    }
}
