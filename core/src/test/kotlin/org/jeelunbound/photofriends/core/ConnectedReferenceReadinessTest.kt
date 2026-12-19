package org.jeelunbound.photofriends.core

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ConnectedReferenceReadinessTest {
    private val vector = FloatArray(128).apply { this[0] = 1f }
    private val model = ConnectedReferenceV1.EMBEDDING_MODEL

    @Test fun wireCodecRoundTripsOnlyTheFixedModelVector() {
        val encoded = ConnectedReferenceV1.encode(FaceEmbedding(model, vector))
        assertEquals(516, encoded.size)
        assertArrayEquals(encoded, ConnectedReferenceV1.encode(ConnectedReferenceV1.decode(encoded)))
        assertThrows(IllegalArgumentException::class.java) {
            ConnectedReferenceV1.encode(FaceEmbedding("different-model", vector))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConnectedReferenceV1.encode(FaceEmbedding(model, floatArrayOf(1f)))
        }
    }

    @Test fun wireCodecRejectsInvalidVersionsSizesAndVectors() {
        val bytes = ConnectedReferenceV1.encode(FaceEmbedding(model, vector))
        fun replaced(index: Int, bits: Int) = bytes.copyOf().also { ByteBuffer.wrap(it).putInt(index, bits) }
        val invalid = listOf(bytes.copyOf(515), bytes.copyOf(517), replaced(0, 0),
            replaced(4, Float.NaN.toRawBits()), replaced(4, Float.POSITIVE_INFINITY.toRawBits()),
            replaced(4, 0), replaced(8, (-0.0f).toRawBits()), replaced(8, 0.1f.toRawBits()))
        invalid.forEach { payload ->
            assertThrows(IllegalArgumentException::class.java) { ConnectedReferenceV1.decode(payload) }
        }
    }

    @Test fun liveDevicePrerequisitesRejectUnapprovedOrWrappedSoftwareKeys() {
        val device = ReferenceDevice("fixture", 2, "a".repeat(64), "b".repeat(64))
        val hardware = ReferenceKeyProtection.HARDWARE_NON_EXPORTABLE
        val supported = ReferenceDeviceEvidence(device, 31, hardware, hardware)
        assertTrue(ReferenceDeviceEligibility.permits(device, device, supported))
        assertFalse(ReferenceDeviceEligibility.permits(device, null, supported))
        assertFalse(ReferenceDeviceEligibility.permits(device, device, null))
        assertFalse(ReferenceDeviceEligibility.permits(device, device.copy(epoch = 1), supported))
        assertFalse(ReferenceDeviceEligibility.permits(device, device,
            ReferenceDeviceEvidence(device.copy(encryptionId = "c".repeat(64)), 31, hardware, hardware)))
        for (api in 29..30) {
            assertFalse(ReferenceDeviceEligibility.permits(device, device,
                ReferenceDeviceEvidence(device, api, hardware, hardware)))
        }
        for (unapproved in ReferenceKeyProtection.entries.filter { it != hardware }) {
            assertFalse(ReferenceDeviceEligibility.permits(device, device,
                ReferenceDeviceEvidence(device, 31, hardware, unapproved)))
            assertFalse(ReferenceDeviceEligibility.permits(device, device,
                ReferenceDeviceEvidence(device, 31, unapproved, hardware)))
        }
    }
}
