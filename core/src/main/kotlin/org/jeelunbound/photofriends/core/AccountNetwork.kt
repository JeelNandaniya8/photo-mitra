package org.jeelunbound.photofriends.core

import java.util.IdentityHashMap
import java.util.Locale
import java.util.UUID

@JvmInline
value class AccountId(val value: String)

data class AccountProfile(val id: AccountId, val name: String)

enum class Relationship { NONE, INCOMING, OUTGOING, FRIEND, BLOCKED, UNAVAILABLE }
enum class RelationshipAction { REQUEST, ACCEPT, DECLINE, CANCEL, REMOVE, BLOCK, UNBLOCK }

interface NetworkSession

data class NetworkPerson(val profile: AccountProfile, val relationship: Relationship)

/** Authentication at the provider boundary must resolve the actor from the session. */
interface FriendNetwork {
    fun find(session: NetworkSession, exactHandle: String): NetworkPerson?
    fun people(session: NetworkSession): List<NetworkPerson>
    fun change(session: NetworkSession, other: AccountId, action: RelationshipAction): Boolean
}

sealed interface ContactAccess {
    data object Denied : ContactAccess
    data object Allowed : ContactAccess
}

/** A production implementation needs a separately authorized, privacy-preserving discovery protocol. */
interface ContactDiscovery {
    fun discover(session: NetworkSession, access: ContactAccess): List<NetworkPerson>
}

interface FaceReferencePolicy {
    fun setReferencePermission(session: NetworkSession, friend: AccountId, allowed: Boolean): Boolean
    fun canMatch(session: NetworkSession, friend: AccountId): Boolean
}

enum class AccountDeletion { UNAVAILABLE, REAUTHENTICATION_REQUIRED, PENDING, COMPLETED }

/**
 * A future authenticated service derives the owner from the current provider session, requires
 * recent reauthentication, and makes the request idempotent. Completion covers account-owned
 * remote data and grants. Device cleanup is scoped separately.
 */
fun interface AccountDeletionGateway {
    suspend fun requestDeletion(): AccountDeletion
}

/** Synthetic fixtures only. No credentials, contact details, device keys or embeddings are accepted here. */
class SyntheticAccountNetwork(namesByHandle: Map<String, String>) : FriendNetwork, ContactDiscovery, FaceReferencePolicy {
    private class SyntheticSession : NetworkSession
    private data class Direction(val from: AccountId, val to: AccountId)
    private val profiles = namesByHandle.mapValues { (_, name) ->
        AccountProfile(AccountId(UUID.randomUUID().toString()), SignupInputs.name(name))
    }
    private val sessions = IdentityHashMap<NetworkSession, AccountId>()
    private val requests = mutableSetOf<Direction>()
    private val friends = mutableSetOf<Set<AccountId>>()
    private val blocks = mutableSetOf<Direction>()
    private val referenceVersions = mutableMapOf<AccountId, UUID>()
    private val grants = mutableMapOf<Direction, UUID>()

    @Synchronized
    fun openSyntheticSession(handle: String): NetworkSession? = profiles[handle]?.let { person ->
        SyntheticSession().also { sessions[it] = person.id }
    }

    @Synchronized
    fun signOut(session: NetworkSession) { sessions.remove(session) }

    @Synchronized
    fun profile(session: NetworkSession): AccountProfile? = sessions[session]?.let(::profileFor)

    override fun find(session: NetworkSession, exactHandle: String): NetworkPerson? = synchronized(this) {
        val actor = sessions[session] ?: return null
        val profile = profiles[exactHandle.trim().lowercase(Locale.ROOT)] ?: return null
        val state = relationship(actor, profile.id)
        if (profile.id == actor || state == Relationship.UNAVAILABLE) null else NetworkPerson(profile, state)
    }

    override fun people(session: NetworkSession): List<NetworkPerson> = synchronized(this) {
        val actor = sessions[session] ?: return emptyList()
        profiles.values.mapNotNull { profile ->
            if (profile.id == actor) null else when (val state = relationship(actor, profile.id)) {
                Relationship.NONE, Relationship.UNAVAILABLE -> null
                else -> NetworkPerson(profile, state)
            }
        }.sortedBy { it.profile.name }
    }

    override fun discover(session: NetworkSession, access: ContactAccess): List<NetworkPerson> = synchronized(this) {
        if (access != ContactAccess.Allowed) return emptyList()
        val actor = sessions[session] ?: return emptyList()
        val handle = profiles.entries.firstOrNull { it.value.id == actor }?.key ?: return emptyList()
        SYNTHETIC_CONTACTS[handle].orEmpty().mapNotNull { find(session, it) }
    }

    override fun change(session: NetworkSession, other: AccountId, action: RelationshipAction): Boolean = synchronized(this) {
        val actor = sessions[session] ?: return false
        if (other == actor || profileFor(other) == null) return false
        val from = Direction(actor, other)
        val to = Direction(other, actor)
        val pair = setOf(actor, other)
        val state = relationship(actor, other)
        when (action) {
            RelationshipAction.REQUEST -> state == Relationship.NONE && requests.add(from)
            RelationshipAction.ACCEPT -> state == Relationship.INCOMING && requests.remove(to) && friends.add(pair)
            RelationshipAction.DECLINE -> state == Relationship.INCOMING && requests.remove(to)
            RelationshipAction.CANCEL -> state == Relationship.OUTGOING && requests.remove(from)
            RelationshipAction.REMOVE -> state == Relationship.FRIEND && friends.remove(pair).also { revokeBetween(from, to) }
            RelationshipAction.BLOCK -> state != Relationship.UNAVAILABLE && blocks.add(from).also {
                if (it) {
                    requests.remove(from)
                    requests.remove(to)
                    friends.remove(pair)
                    revokeBetween(from, to)
                }
            }
            RelationshipAction.UNBLOCK -> blocks.remove(from)
        }
    }

    /** Each new or withdrawn reference invalidates prior consent grants from this owner. */
    @Synchronized
    fun setSyntheticEnrollment(session: NetworkSession, enrolled: Boolean): Boolean {
        val actor = sessions[session] ?: return false
        if (enrolled) referenceVersions[actor] = UUID.randomUUID() else referenceVersions.remove(actor)
        grants.keys.removeAll { it.from == actor }
        return true
    }

    @Synchronized
    fun isEnrolled(session: NetworkSession): Boolean = sessions[session] in referenceVersions

    override fun setReferencePermission(session: NetworkSession, friend: AccountId, allowed: Boolean): Boolean = synchronized(this) {
        val owner = sessions[session] ?: return false
        if (relationship(owner, friend) != Relationship.FRIEND) return false
        val grant = Direction(owner, friend)
        if (allowed) grants[grant] = referenceVersions[owner] ?: return false else grants.remove(grant)
        true
    }

    override fun canMatch(session: NetworkSession, friend: AccountId): Boolean = synchronized(this) {
        val viewer = sessions[session] ?: return false
        val version = referenceVersions[friend] ?: return false
        referenceVersions.containsKey(viewer) && relationship(viewer, friend) == Relationship.FRIEND &&
            grants[Direction(friend, viewer)] == version
    }

    @Synchronized
    fun hasGranted(session: NetworkSession, friend: AccountId): Boolean =
        sessions[session]?.let { Direction(it, friend) in grants } ?: false

    private fun profileFor(id: AccountId) = profiles.values.firstOrNull { it.id == id }

    private fun relationship(actor: AccountId, other: AccountId): Relationship = when {
        Direction(actor, other) in blocks -> Relationship.BLOCKED
        Direction(other, actor) in blocks -> Relationship.UNAVAILABLE
        setOf(actor, other) in friends -> Relationship.FRIEND
        Direction(actor, other) in requests -> Relationship.OUTGOING
        Direction(other, actor) in requests -> Relationship.INCOMING
        else -> Relationship.NONE
    }

    private fun revokeBetween(from: Direction, to: Direction) {
        grants.remove(from)
        grants.remove(to)
    }

    companion object {
        val FIXTURES = mapOf("asha" to "Asha Patel", "dev" to "Dev Shah", "mira" to "Mira Joshi")
        private val SYNTHETIC_CONTACTS = mapOf("asha" to listOf("dev"), "dev" to listOf("asha"))
    }
}
