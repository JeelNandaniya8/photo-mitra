package org.jeelunbound.photofriends.core

import java.time.Instant

/** Must commit atomically or throw without replacing the previous snapshot. */
interface LedgerStore {
    fun load(ownerId: String): LedgerSnapshot
    fun save(ownerId: String, snapshot: LedgerSnapshot)
}

fun interface ShareHandoff {
    /** Launches the OS share interface. Success means launch, never recipient delivery. */
    fun launch(photos: List<PhotoRevision>)
}

sealed interface ShareResult {
    data class Opened(val operationId: String) : ShareResult
    data object NothingPending : ShareResult
    data object StorageUnavailable : ShareResult
    data object HandoffUnavailable : ShareResult
    data class RecoveryRequired(val operationId: String) : ShareResult
}

/** One instance per local account; serialize read/change/commit/handoff as one operation. */
class ShareFlow(private val ownerId: String, private val store: LedgerStore) {
    @Synchronized
    fun send(
        recipientId: String,
        candidates: Collection<PhotoRevision>,
        operationId: String,
        now: Instant,
        handoff: ShareHandoff,
    ): ShareResult {
        val ledger: ShareLedger
        val selected: List<PhotoRevision>
        try {
            ledger = ShareLedger.restore(ownerId, store.load(ownerId))
            selected = ledger.pending(ownerId, recipientId, candidates)
            if (selected.isEmpty()) return ShareResult.NothingPending
            ledger.markShared(ownerId, recipientId, selected, operationId, now)
            store.save(ownerId, ledger.snapshot(ownerId))
        } catch (_: Exception) {
            // Do not expose storage paths, identifiers, keys or serialized content in errors.
            return ShareResult.StorageUnavailable
        }
        try {
            handoff.launch(selected)
        } catch (_: Exception) {
            ledger.undo(ownerId, operationId)
            return try {
                store.save(ownerId, ledger.snapshot(ownerId))
                ShareResult.HandoffUnavailable
            } catch (_: Exception) {
                ShareResult.RecoveryRequired(operationId)
            }
        }
        return ShareResult.Opened(operationId)
    }

    @Synchronized
    fun undo(operationId: String): Int {
        val ledger = ShareLedger.restore(ownerId, store.load(ownerId))
        val restored = ledger.undo(ownerId, operationId)
        store.save(ownerId, ledger.snapshot(ownerId))
        return restored
    }
}
