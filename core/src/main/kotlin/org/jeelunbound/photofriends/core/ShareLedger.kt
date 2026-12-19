package org.jeelunbound.photofriends.core

import java.time.Instant

private fun checkedIdentifier(value: String): String {
    require(value.isNotBlank() && value.length <= 256 && value.none(Char::isISOControl)) {
        "Invalid identifier"
    }
    return value
}

/** A changed photo revision is independently pending, even when its media ID is reused. */
data class PhotoRevision(val mediaId: String, val revision: String) {
    init {
        checkedIdentifier(mediaId)
        checkedIdentifier(revision)
    }
}

data class SharedEntry(
    val recipientId: String,
    val photo: PhotoRevision,
    val operationId: String,
    val sharedAt: Instant,
)

data class ShareOperation(
    val id: String,
    val recipientId: String,
    val photos: Set<PhotoRevision>,
    val sharedAt: Instant,
)

data class LedgerSnapshot(
    val ownerId: String,
    val entries: List<SharedEntry>,
    val operations: List<ShareOperation>,
)

/**
 * Local intent ledger. This never represents a third-party delivery receipt.
 * Every read and mutation is explicitly scoped to its authenticated local account.
 */
class ShareLedger(private val ownerId: String) {
    private data class EntryKey(val recipientId: String, val photo: PhotoRevision)

    private val entries = mutableMapOf<EntryKey, SharedEntry>()
    private val operations = mutableMapOf<String, ShareOperation>()

    init {
        checkedIdentifier(ownerId)
    }

    /** Single-row scan hot path. Batch publication still rechecks the current ledger. */
    @Synchronized
    fun isPending(actorId: String, recipientId: String, photo: PhotoRevision): Boolean {
        authorize(actorId)
        validateRecipient(recipientId)
        return EntryKey(recipientId, photo) !in entries
    }

    @Synchronized
    fun pending(
        actorId: String,
        recipientId: String,
        candidates: Collection<PhotoRevision>,
    ): List<PhotoRevision> {
        authorize(actorId)
        validateRecipient(recipientId)
        return candidates.distinct().filter { EntryKey(recipientId, it) !in entries }
    }

    @Synchronized
    fun markShared(
        actorId: String,
        recipientId: String,
        selected: Collection<PhotoRevision>,
        operationId: String,
        now: Instant,
    ): ShareOperation {
        authorize(actorId)
        validateRecipient(recipientId)
        checkedIdentifier(operationId)
        require(selected.isNotEmpty() && selected.size <= MAX_BATCH_SIZE) { "Invalid batch size" }
        val photos = selected.toSet()
        operations[operationId]?.let { existing ->
            require(existing.recipientId == recipientId && existing.photos == photos) {
                "Operation identifier already used for different content"
            }
            return existing.copy(photos = existing.photos.toSet())
        }
        val operation = ShareOperation(operationId, recipientId, photos, now)
        operations[operationId] = operation
        photos.forEach { photo ->
            entries[EntryKey(recipientId, photo)] = SharedEntry(recipientId, photo, operationId, now)
        }
        return operation.copy(photos = operation.photos.toSet())
    }

    /** Undo an intent or a failed handoff without undoing a more recent resend. */
    @Synchronized
    fun undo(actorId: String, operationId: String): Int {
        authorize(actorId)
        checkedIdentifier(operationId)
        val operation = operations.remove(operationId) ?: return 0
        var restored = 0
        operation.photos.forEach { photo ->
            val key = EntryKey(operation.recipientId, photo)
            if (entries[key]?.operationId == operationId) {
                entries.remove(key)
                restored++
            }
        }
        return restored
    }

    @Synchronized
    fun snapshot(actorId: String): LedgerSnapshot {
        authorize(actorId)
        return LedgerSnapshot(
            ownerId,
            entries.values.toList(),
            operations.values.map { it.copy(photos = it.photos.toSet()) },
        )
    }

    internal fun authorize(actorId: String) {
        require(actorId == ownerId) { "Account does not own this ledger" }
    }

    private fun validateRecipient(recipientId: String) {
        checkedIdentifier(recipientId)
        require(recipientId != ownerId) { "Recipient must be another account" }
    }

    companion object {
        // Resource bound only; actual share-target limits are checked by the Android adapter.
        const val MAX_BATCH_SIZE = 1_000

        fun restore(expectedOwnerId: String, snapshot: LedgerSnapshot): ShareLedger {
            require(snapshot.ownerId == expectedOwnerId) { "Snapshot belongs to another account" }
            val ledger = ShareLedger(expectedOwnerId)
            snapshot.operations.forEach { operation ->
                require(operation.id !in ledger.operations) { "Duplicate operation in snapshot" }
                ledger.markShared(
                    expectedOwnerId,
                    operation.recipientId,
                    operation.photos,
                    operation.id,
                    operation.sharedAt,
                )
            }
            val persistedEntries = snapshot.entries.associateBy {
                EntryKey(it.recipientId, it.photo)
            }
            require(persistedEntries.size == snapshot.entries.size) { "Duplicate entry in snapshot" }
            persistedEntries.forEach { (key, entry) ->
                val operation = ledger.operations[entry.operationId]
                    ?: throw IllegalArgumentException("Entry has no corresponding operation")
                require(
                    entry.recipientId == operation.recipientId &&
                        entry.photo in operation.photos && entry.sharedAt == operation.sharedAt,
                ) { "Entry does not match its operation" }
                ledger.validateRecipient(key.recipientId)
            }
            // Restoring current entries must not depend on historical operation iteration order.
            ledger.entries.clear()
            ledger.entries.putAll(persistedEntries)
            return ledger
        }
    }
}
