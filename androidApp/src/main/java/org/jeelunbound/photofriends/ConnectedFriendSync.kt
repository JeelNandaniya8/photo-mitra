package org.jeelunbound.photofriends

import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.auth.ConnectedDeviceKeys
import org.jeelunbound.photofriends.auth.ReferenceKeyVault
import org.jeelunbound.photofriends.auth.FriendRequestFailure
import org.jeelunbound.photofriends.auth.RelayJobs
import org.jeelunbound.photofriends.auth.RelayClock
import org.jeelunbound.photofriends.auth.RelayLease
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.core.ReferenceHpke
import org.jeelunbound.photofriends.pairing.PairedFriend
import org.jeelunbound.photofriends.gallery.AndroidGalleryMatcher
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.json.JSONObject
import org.jeelunbound.photofriends.auth.ConnectedSession
import org.jeelunbound.photofriends.auth.ConnectedTransferGate
import org.jeelunbound.photofriends.auth.FriendEndpoint
import org.jeelunbound.photofriends.auth.MatchableReferencePayloadProfile
import org.jeelunbound.photofriends.auth.ReferenceRelay

internal class ConnectedFriendSync(
    private val context: Context,
    private val session: ConnectedSession,
    private val profile: MatchableReferencePayloadProfile,
    private val permitsPeer: (String) -> Boolean,
    private val permitsPhoto: (Uri) -> Boolean,
) : ConnectedInboxSource, AutoCloseable {
    private class Authorized(val friend: PairedFriend, val lease: RelayLease)
    private val main = Handler(Looper.getMainLooper())
    private val onlineLock = Any()
    private val worker = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val uid = session.uid
    private val boot = RelayClock.read(context).boot
    @Volatile private var closed = false
    @Volatile private var epoch = 0L
    @Volatile private var active = emptyMap<String, Authorized>()
    @Volatile private var statuses = emptyMap<String, Int>()
    @Volatile private var relay: ReferenceRelay? = null
    @Volatile private var monitors = 0
    private var attempt = 0
    private var busy = false
    private var lastStarted: Long? = null
    private var requested = false
    private val retry = Runnable { requestSync() }
    init { check(ConnectedTransferGate.allows(context) && session.active()) }

    private val auth = session.watch {
        if (!eligible()) {
            active = emptyMap()
            relay = null
            notifyChanged()
        }
    }
    private var observingClock = false
    private val expiry = Runnable { scheduleExpiry() }
    private val clockChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = scheduleExpiry()
    }

    private fun scheduleExpiry() {
        main.removeCallbacks(expiry)
        if (closed || monitors == 0) return
        expireKnown()
        val now = SystemClock.elapsedRealtime()
        val deadline = active.values.minOfOrNull { it.lease.start.elapsed + it.lease.duration } ?: return
        main.postDelayed(expiry, (deadline - now).coerceAtLeast(1))
    }

    private fun watchClock() {
        if (observingClock) return
        val events = IntentFilter(Intent.ACTION_TIME_CHANGED).apply { addAction(Intent.ACTION_SCREEN_ON) }
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(clockChanges, events, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(clockChanges, events)
        observingClock = true
    }

    private fun stopWatchingClock() {
        if (!observingClock) return
        context.unregisterReceiver(clockChanges)
        observingClock = false
    }

    @Synchronized private fun expireKnown() {
        val allowed = allowed()
        if (active.size == allowed.size) return
        val dropped = active.values.filterNot { it.friend.id in allowed }
        active = allowed
        statuses = statuses + dropped.associate { it.friend.name to R.string.connected_reference_expired }
        notifyChanged()
    }

    override val ownerId: String get() = "connected-" + ReferenceHpke.fingerprint("$uid:$epoch".toByteArray())
    private fun eligible() = !closed && ConnectedTransferGate.allows(context) && session.active()
    private fun time() = RelayClock(SystemClock.elapsedRealtime(), System.currentTimeMillis(), boot)
    private fun allowed(): Map<String, Authorized> {
        if (!eligible()) return emptyMap()
        val now = time()
        return active.filterValues { it.lease.permits(it.lease.scope, it.lease.message, now) }
    }

    override fun snapshot() = ConnectedInboxSnapshot(allowed().values.map { it.friend },
        if (eligible()) statuses else mapOf("" to R.string.connected_reference_expired))
    override fun revisions() = allowed().mapValues { it.value.friend.revision }
    override fun photoAllowed(uri: Uri) = eligible() && permitsPhoto(uri)
    override fun observe(onChange: () -> Unit): AutoCloseable {
        listeners.add(onChange)
        return AutoCloseable { listeners.remove(onChange) }
    }
    private fun notifyChanged() { main.post { listeners.forEach { it() } } }

    override fun monitor(sync: Boolean): AutoCloseable {
        check(Looper.myLooper() == main.looper)
        monitors++
        watchClock()
        scheduleExpiry()
        if (sync && (active.isEmpty() || lastStarted?.let { SystemClock.elapsedRealtime() - it < 15_000 } != true)) refresh()
        return AutoCloseable {
            if (--monitors == 0) {
                main.removeCallbacks(retry)
                main.removeCallbacks(expiry)
                stopWatchingClock()
            }
        }
    }

    fun refresh() {
        main.post {
            attempt = 0
            main.removeCallbacks(retry)
            requestSync()
        }
    }

    override fun scanSettled() = Unit

    override fun matcher() = AndroidGalleryMatcher(context)

    fun setConsent(api: FriendEndpoint, peer: String, enabled: Boolean) {
        check(eligible() && permitsPeer(peer) && peer != uid)
        val body = JSONObject().put("peer", peer)
        val trust = api.call("trust", body)
        val device = trust.getJSONObject("self").getLong("epoch")
        val keys = requireNotNull(ConnectedDeviceKeys.read(uid, device))
        val scope = JSONObject(trust.getJSONObject("scope").toString()).put("peer", peer)
            .put("operation", if (enabled) "grant" else "revoke").put("fingerprint", trust.getJSONObject("peer").getString("fingerprint"))
        if (enabled) {
            check(EncryptedEnrollmentStore(context).load(LocalFaceReferenceActivity.accountOwner(uid)) != null)
            val revision = requireNotNull(profile.localVersion())
            val payload = requireNotNull(profile.outbound(revision))
            try { profile.validate(uid, revision, payload) } finally { payload.fill(0) }
            check(ReferenceKeyVault(context, uid, device).pinned(peer) == ConnectedDeviceKeys.pinRecord(trust))
            if (trust.optString("reference") != revision) {
                RelayJobs.cancel(context, uid, device, inbound = false)
                ConnectedDeviceKeys.proof(context, api, uid, device, keys,
                    JSONObject().put("operation", "publish").put("reference", revision))
            } else if (trust.getBoolean("consent")) return
            check(profile.localVersion() == revision)
            scope.put("reference", revision)
        }
        ConnectedDeviceKeys.proof(context, api, uid, device, keys, scope)
        if (!enabled) RelayJobs.cancel(context, uid, device, peer, false)
        refresh()
    }

    private fun requestSync() {
        if (!eligible() || monitors == 0) return
        if (busy) { requested = true; return }
        busy = true
        lastStarted = SystemClock.elapsedRealtime()
        session.endpoint { endpoint ->
            if (!eligible() || monitors == 0) { busy = false; return@endpoint }
            if (endpoint == null) {
                markNetworkUnavailable()
                finishSync(pending = true)
                return@endpoint
            }
            worker.execute {
                val pending = try { synchronized(onlineLock) { synchronize(endpoint) } }
                catch (failure: FriendRequestFailure) {
                    if (failure.denied) {
                        relay?.let { transport -> active.keys.forEach { discard(it, transport) } }
                        replace(emptyMap(), mapOf("" to R.string.connected_reference_expired))
                    }
                    if (!failure.denied) markNetworkUnavailable()
                    !failure.denied
                } catch (_: Exception) {
                    replace(emptyMap(), mapOf("" to R.string.connected_reference_expired))
                    false
                }
                main.post { finishSync(pending) }
            }
        }
    }

    @Synchronized private fun markNetworkUnavailable() {
        replace(allowed(), statuses + ("" to R.string.connected_reference_online))
    }

    private fun finishSync(pending: Boolean) {
        busy = false
        if (!eligible() || monitors == 0) { requested = false; return }
        if (requested) { requested = false; requestSync() }
        else if (pending && attempt < RETRY.size) main.postDelayed(retry, RETRY[attempt++])
        scheduleExpiry()
    }

    private fun synchronize(api: FriendEndpoint): Boolean {
        if (!eligible() || monitors == 0) return false
        val account = api.call("list")
        val device = account.getLong("deviceEpoch")
        val enrolled = EncryptedEnrollmentStore(context).load(LocalFaceReferenceActivity.accountOwner(uid))
        if (device <= 0 || enrolled == null) {
            replace(emptyMap(), mapOf("" to if (device <= 0) R.string.connected_reference_wait_keys else R.string.connected_reference_enroll))
            return false
        }
        if (epoch != device) { replace(emptyMap(), emptyMap()); epoch = device }
        val transport = ReferenceRelay(context, session, api, device, profile)
        relay = transport
        val seen = mutableSetOf<String>()
        val next = linkedMapOf<String, Authorized>()
        val labels = linkedMapOf<String, Int>()
        var retryNeeded = false
        var page = account
        // Bound directory work while preserving authoritative checks on every loaded friend.
        for (pageIndex in 0 until 3) {
            val people = page.getJSONArray("people")
            for (i in 0 until people.length()) {
                if (!eligible() || monitors == 0) return false
                val person = people.getJSONObject(i)
                val peer = person.getString("uid")
                if (peer == uid || !permitsPeer(peer)) continue
                seen.add(peer)
                val name = person.getString("name")
                val old = active[peer]
                val result = try {
                    if (person.getString("state") != "FRIEND") {
                        discard(peer, transport)
                        if (person.getString("state") in setOf("INCOMING", "OUTGOING")) R.string.connected_reference_wait_friend
                        else R.string.connected_reference_expired
                    } else {
                        val peerBody = JSONObject().put("peer", peer)
                        val trust = try { api.call("trust", peerBody) } catch (failure: FriendRequestFailure) {
                            if (!failure.denied) throw failure
                            null
                        }
                        val pinned = trust != null && ReferenceKeyVault(context, uid, device).pinned(peer) ==
                            ConnectedDeviceKeys.pinRecord(trust)
                        if (trust?.getBoolean("approved") != true || !trust.optBoolean("peerApproved") || !pinned) {
                            discard(peer, transport)
                            R.string.connected_reference_wait_keys
                        } else {
                            val outbound = if (trust.optBoolean("consent")) bindingOrNull(transport, peer, false) else null
                            if (outbound != null && outbound.stage in setOf("new", "prepared")) {
                                if (outbound.reference == profile.localVersion()) transport.send(peer, outbound)
                            }
                            val inbound = bindingOrNull(transport, peer, true)
                            when {
                                inbound == null -> {
                                    discard(peer, transport)
                                    R.string.connected_reference_wait_consent
                                }
                                inbound.stage == "expired" -> {
                                    discard(peer, transport)
                                    R.string.connected_reference_expired
                                }
                                inbound.stage == "new" || inbound.stage == "prepared" -> {
                                    discard(peer, transport)
                                    retryNeeded = true
                                    if (old == null) R.string.connected_reference_pending else R.string.connected_reference_update
                                }
                                else -> {
                                    if (old?.lease?.scope != inbound.scope) discard(peer, transport, keepInstalled = true)
                                    val reusable = old?.takeIf {
                                        inbound.stage == "acknowledged" && it.lease.scope == inbound.scope &&
                                            it.lease.permits(inbound.scope, it.lease.message, time()) &&
                                            transport.installed(peer, inbound)
                                    }
                                    if (reusable != null) next[peer] = reusable
                                    else {
                                        transport.receive(peer, inbound)
                                        val lease = requireNotNull(transport.lease(peer))
                                        val stored = transport.readInstalled(peer, inbound.scope)
                                        try {
                                            val embedding = profile.decode(peer, inbound.reference, stored)
                                            require(embedding.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION)
                                            next[peer] = Authorized(PairedFriend(peer, name, FriendReference(peer, embedding),
                                                inbound.scope), lease)
                                        } finally { stored.fill(0) }
                                    }
                                    R.string.connected_reference_active
                                }
                            }
                        }
                    }
                } catch (failure: FriendRequestFailure) {
                    if (failure.denied) {
                        discard(peer, transport)
                        R.string.connected_reference_expired
                    } else {
                        if (old != null && active[peer] === old) next[peer] = old
                        retryNeeded = true
                        R.string.connected_reference_online
                    }
                } catch (_: Exception) {
                    discard(peer, transport)
                    R.string.connected_reference_update
                }
                labels[name] = result
            }
            if (pageIndex == 2 || page.isNull("cursor")) break
            page = api.call("list", JSONObject().put("cursor", page.getString("cursor")))
        }
        (active.keys - seen).forEach { discard(it, transport) }
        replace(next, labels)
        return retryNeeded
    }

    private fun bindingOrNull(transport: ReferenceRelay, peer: String, inbound: Boolean) =
        try { transport.binding(peer, inbound) } catch (failure: FriendRequestFailure) {
            if (failure.denied) null else throw failure
        }

    @Synchronized private fun discard(peer: String, transport: ReferenceRelay, keepInstalled: Boolean = false) {
        if (peer in active) { active = active - peer; notifyChanged() }
        if (!keepInstalled && eligible()) transport.invalidate(peer)
    }

    @Synchronized private fun replace(next: Map<String, Authorized>, labels: Map<String, Int>) {
        if (!eligible()) return
        val changed = active.mapValues { it.value.friend.revision } != next.mapValues { it.value.friend.revision } || statuses != labels
        active = next.toMap()
        statuses = labels.toMap()
        if (changed) notifyChanged()
    }

    override fun preflight(friend: String, revision: String): Boolean = synchronized(onlineLock) {
        if (revisions()[friend] != revision) return@synchronized false
        check(Looper.myLooper() != main.looper)
        val response = CompletableFuture<FriendEndpoint?>()
        session.endpoint { response.complete(it) }
        val endpoint = try { response.get(8, TimeUnit.SECONDS) }
        catch (_: java.util.concurrent.TimeoutException) { null }
        catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return@synchronized false
        }
        if (endpoint == null) {
            markNetworkUnavailable()
            return@synchronized false
        }
        if (revisions()[friend] != revision) return@synchronized false
        val transport = ReferenceRelay(context, session, endpoint, epoch, profile)
        try {
            val allowed = transport.preflight(friend, revision) && revisions()[friend] == revision
            if (!allowed) discard(friend, transport)
            allowed
        } catch (failure: FriendRequestFailure) {
            if (failure.denied) discard(friend, transport) else markNetworkUnavailable()
            false
        } catch (_: Exception) {
            discard(friend, transport)
            false
        }
    }

    override fun close() {
        closed = true
        active = emptyMap()
        relay = null
        auth.close()
        main.removeCallbacks(retry)
        main.removeCallbacks(expiry)
        main.post { stopWatchingClock() }
        worker.shutdownNow()
        notifyChanged()
    }

    companion object { private val RETRY = longArrayOf(2_000, 8_000, 30_000) }
}
