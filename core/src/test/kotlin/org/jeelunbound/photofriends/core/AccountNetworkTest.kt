package org.jeelunbound.photofriends.core

import org.junit.Assert.*
import org.junit.Test

class AccountNetworkTest {
    private val network = SyntheticAccountNetwork(SyntheticAccountNetwork.FIXTURES)
    private val asha = requireNotNull(network.openSyntheticSession("asha"))
    private val dev = requireNotNull(network.openSyntheticSession("dev"))
    private val mira = requireNotNull(network.openSyntheticSession("mira"))
    private val ashaId = requireNotNull(network.profile(asha)).id
    private val devId = requireNotNull(network.profile(dev)).id

    @Test fun requestTransitionsRequireTheCorrectParties() {
        assertTrue(network.change(asha, devId, RelationshipAction.REQUEST))
        assertFalse(network.change(asha, devId, RelationshipAction.REQUEST))
        assertFalse(network.change(dev, ashaId, RelationshipAction.REQUEST))
        assertFalse(network.change(asha, devId, RelationshipAction.ACCEPT))
        assertFalse(network.change(mira, devId, RelationshipAction.ACCEPT))
        assertEquals(Relationship.INCOMING, network.people(dev).single().relationship)
        assertTrue(network.change(dev, ashaId, RelationshipAction.DECLINE))
        assertTrue(network.people(asha).isEmpty())
        assertTrue(network.change(asha, devId, RelationshipAction.REQUEST))
        assertTrue(network.change(asha, devId, RelationshipAction.CANCEL))
        assertFalse(network.change(dev, ashaId, RelationshipAction.ACCEPT))
        acceptFriend()
        assertEquals(Relationship.FRIEND, network.people(asha).single().relationship)
    }

    @Test fun expiredAndForeignSessionsCannotReadOrMutate() {
        val foreign = requireNotNull(SyntheticAccountNetwork(SyntheticAccountNetwork.FIXTURES).openSyntheticSession("asha"))
        val forged = object : NetworkSession {
            override fun hashCode() = asha.hashCode()
            override fun equals(other: Any?) = other === asha
        }
        assertNull(network.find(forged, "dev"))
        assertNull(network.find(foreign, "dev"))
        assertFalse(network.change(foreign, devId, RelationshipAction.REQUEST))
        assertFalse(network.setSyntheticEnrollment(foreign, true))
        network.signOut(asha)
        assertNull(network.profile(asha))
        assertTrue(network.people(asha).isEmpty())
        assertFalse(network.change(asha, devId, RelationshipAction.REQUEST))
        val restored = requireNotNull(network.openSyntheticSession("asha"))
        assertEquals(ashaId, network.profile(restored)?.id)
        assertNotEquals(ashaId, devId)
    }

    @Test fun enrollmentAndDirectionAreRequiredForVersionedMatching() {
        acceptFriend()
        assertFalse(network.setReferencePermission(asha, devId, true))
        assertTrue(network.setSyntheticEnrollment(asha, true))
        assertTrue(network.setReferencePermission(asha, devId, true))
        assertFalse(network.canMatch(dev, ashaId))
        assertTrue(network.setSyntheticEnrollment(dev, true))
        assertTrue(network.canMatch(dev, ashaId))
        assertFalse(network.canMatch(asha, devId))
        assertFalse(network.canMatch(mira, ashaId))
        assertTrue(network.setSyntheticEnrollment(asha, true))
        assertFalse(network.canMatch(dev, ashaId))
        assertTrue(network.setReferencePermission(asha, devId, true))
        assertTrue(network.setReferencePermission(asha, devId, false))
        assertFalse(network.canMatch(dev, ashaId))
        assertTrue(network.setReferencePermission(asha, devId, true))
        assertTrue(network.setSyntheticEnrollment(asha, false))
        assertFalse(network.canMatch(dev, ashaId))
        assertEquals(Relationship.FRIEND, network.people(dev).single().relationship)
    }

    @Test fun removalAndBlockingDiscardGrantsAndPreventRequestsUntilUnblocked() {
        acceptFriend()
        network.setSyntheticEnrollment(asha, true)
        network.setSyntheticEnrollment(dev, true)
        network.setReferencePermission(asha, devId, true)
        assertTrue(network.change(dev, ashaId, RelationshipAction.REMOVE))
        assertFalse(network.hasGranted(asha, devId))
        acceptFriend()
        assertFalse(network.canMatch(dev, ashaId))
        network.setReferencePermission(asha, devId, true)
        assertTrue(network.change(asha, devId, RelationshipAction.BLOCK))
        assertFalse(network.hasGranted(asha, devId))
        assertNull(network.find(dev, "asha"))
        assertTrue(network.discover(dev, ContactAccess.Allowed).isEmpty())
        assertFalse(network.change(dev, ashaId, RelationshipAction.REQUEST))
        assertFalse(network.change(dev, ashaId, RelationshipAction.UNBLOCK))
        assertTrue(network.change(asha, devId, RelationshipAction.UNBLOCK))
        assertEquals(Relationship.NONE, network.find(dev, "asha")?.relationship)
    }

    @Test fun permissionDenialKeepsExactManualDiscoveryAvailable() {
        assertTrue(network.discover(asha, ContactAccess.Denied).isEmpty())
        assertNull(network.find(asha, "de"))
        assertNull(network.find(asha, "asha"))
        assertEquals(devId, network.find(asha, " Dev ")?.profile?.id)
        assertEquals(listOf(devId), network.discover(asha, ContactAccess.Allowed).map { it.profile.id })
        assertTrue(network.people(asha).isEmpty())
    }

    private fun acceptFriend() {
        assertTrue(network.change(asha, devId, RelationshipAction.REQUEST))
        assertTrue(network.change(dev, ashaId, RelationshipAction.ACCEPT))
    }
}
