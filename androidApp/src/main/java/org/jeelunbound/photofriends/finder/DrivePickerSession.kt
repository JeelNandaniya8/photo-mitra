package org.jeelunbound.photofriends.finder

import android.os.SystemClock

/**
 * Single-use contract for a future, approved Android AuthorizationClient adapter.
 * No account identifiers or tokens are persisted. Drive authorization is independent
 * of Photo Mitra sign-in. The caller supplies the current Finder scope check.
 */
internal class DrivePickerSession(
    private val control: SearchControl,
    private val ownerActive: () -> Boolean,
    private val provider: Provider,
    private val clock: () -> Long = SystemClock::elapsedRealtime
) : AutoCloseable {
    interface Provider {
        // SDK operations must be tied to the account chosen for this request.
        fun clearToken(token: String)
        fun revokeAccess(): Boolean
    }

    class Request internal constructor() {
        val scope = DRIVE_FILE
        val consent = true
        val selectAccount = true
        val includePriorScopes = false
        val allowFolders = false
        val allowMultiple = true
    }

    class Response(val token: String, val granted: Set<String>, val pickedFileIds: String,
                   val expiresAtElapsedMs: Long)

    private var pending: Request? = null
    private var token: String? = null
    private var expires = 0L
    private var closed = false
    private var source: DrivePhotos? = null
    private var granted = false

    @Synchronized fun begin(): Request {
        check(!closed && pending == null && token == null && ownerActive() && !control.cancelled)
        return Request().also { pending = it }
    }

    /** Consume only the SDK's response to this instance's pending explicit action. */
    @Synchronized fun finish(request: Request, result: Response?,
                             transport: (() -> String?) -> DriveTransport): DrivePhotos? {
        if (pending !== request || closed) throw AccessLost()
        pending = null
        if (result == null) { close(); return null }
        val ids = result.pickedFileIds
        val now = clock()
        token = result.token
        granted = true
        if (control.cancelled || !ownerActive() || result.granted != setOf(DRIVE_FILE) ||
            result.token.length !in 1..8192 || result.token.any { it.code !in 33..126 } ||
            result.expiresAtElapsedMs <= now || ids.length !in 1..200_999 || ids.count { it==',' } >= 1000) {
            close()
            throw AccessLost()
        }
        expires = minOf(result.expiresAtElapsedMs,now+3_600_000L)
        val selected = ids.split(',').distinct()
        try {
            selected.forEach(::validId)
            val api = transport(::current)
            val scoped = DriveTransport { path, query, key ->
                if (path !in selected || current() == null) throw AccessLost()
                val reply = api.get(path,query,key)
                if (current() == null || reply.code == 401) {
                    reply.body.fill(0)
                    close()
                    throw AccessLost()
                }
                reply
            }
            return DrivePhotos.picked(selected,scoped,control,expires-now,::close).also { source = it }
        } catch (_: Exception) {
            close()
            throw AccessLost()
        }
    }

    @Synchronized private fun current(): String? {
        if (closed || control.cancelled || clock() >= expires || !ownerActive()) {
            close()
            return null
        }
        return token
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        pending = null
        val old = token
        token = null
        source?.invalidate()
        source = null
        control.cancel()
        if (!old.isNullOrBlank()) runCatching { provider.clearToken(old) }
    }

    // Explicit disconnect only. A failed provider revocation remains retryable.
    @Synchronized fun disconnect(): Boolean {
        close()
        if (granted && runCatching { provider.revokeAccess() }.getOrDefault(false)) granted = false
        return !granted
    }

    companion object { const val DRIVE_FILE = "https://www.googleapis.com/auth/drive.file" }
}
