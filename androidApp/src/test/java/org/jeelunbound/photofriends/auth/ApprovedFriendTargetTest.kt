package org.jeelunbound.photofriends.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovedFriendTargetTest {
    @Test fun onlyRecognizedEnvironmentsGetAProjectScopedHttpsUrl() {
        assertEquals("https://us-central1-photo-mitra-stage-fixture.cloudfunctions.net/friendNetworkHttps",
            ApprovedFriendTarget.url("photo-mitra-stage-fixture", "staging")?.toExternalForm())
        assertNull(ApprovedFriendTarget.url("photo-mitra-stage-fixture", "development"))
        for (project in listOf("", "demo-photo-mitra-auth", "127.0.0.1", "https://example.invalid", "stage@sample")) {
            assertNull(ApprovedFriendTarget.url(project, "production"))
        }
    }

    @Test fun cloudCallsHaveAnExplicitMetadataAllowlistAndSafeHeaderTokens() {
        assertTrue(ApprovedFriendTarget.allows("deleteBegin"))
        assertTrue(ApprovedFriendTarget.allows("change"))
        listOf("deleteStep", "trust", "challenge", "prove", "relayStatus", "contacts").forEach {
            assertFalse(ApprovedFriendTarget.allows(it))
        }
        assertTrue(ApprovedFriendTarget.token("fixture.signed-claim.token"))
        assertFalse(ApprovedFriendTarget.token(""))
        assertFalse(ApprovedFriendTarget.token("fixture\r\nHeader: synthetic"))
        assertFalse(ApprovedFriendTarget.token("a".repeat(8193)))
    }
}
