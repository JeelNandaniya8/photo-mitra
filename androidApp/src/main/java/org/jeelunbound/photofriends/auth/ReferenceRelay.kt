package org.jeelunbound.photofriends.auth

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import org.jeelunbound.photofriends.core.ReferenceDevice
import org.jeelunbound.photofriends.core.ReferenceEnvelope
import org.jeelunbound.photofriends.core.ReferenceHeader
import org.jeelunbound.photofriends.core.ReferenceHpke
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class RelayClock(val elapsed: Long, val wall: Long, val boot: Int) {
    companion object {
        fun read(context: Context) = RelayClock(SystemClock.elapsedRealtime(), System.currentTimeMillis(),
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1))
    }
    fun elapsedSince(start: RelayClock): Long? {
        if (boot < 0 || boot != start.boot || elapsed < start.elapsed || wall < start.wall) return null
        val elapsedDelta = elapsed - start.elapsed
        return elapsedDelta.takeIf { kotlin.math.abs((wall - start.wall) - it) <= 2_000 }
    }
}

internal data class RelayLease(
    val scope: String, val message: String, val start: RelayClock, val duration: Long,
) {
    init { require(duration in 1..86_400_000) }

    fun permits(scope: String, message: String, now: RelayClock) =
        this.scope == scope && this.message == message && now.elapsedSince(start)?.let { it < duration } == true
}

/** Wire profile and application entry points are supplied independently of device storage. */
internal interface ReferencePayloadProfile {
    val wireModel: String
    fun localVersion(): String?
    fun outbound(revision: String): ByteArray?
    fun validate(sender: String, revision: String, payload: ByteArray)
}

internal interface MatchableReferencePayloadProfile : ReferencePayloadProfile {
    fun decode(sender: String, revision: String, payload: ByteArray): org.jeelunbound.photofriends.core.FaceEmbedding
}

/** Application relay shared by build variants. The device and authority gates apply to every use. */
internal class ReferenceRelay(
    private val context: Context,
    private val session: ConnectedSession,
    private val endpoint: FriendEndpoint,
    private val epoch: Long,
    private val profile: ReferencePayloadProfile?,
    private val clock: () -> RelayClock = { RelayClock.read(context) },
) {
    private val uid = session.uid
    private val vault = ReferenceKeyVault(context, uid, epoch)
    private val leases = mutableMapOf<String, RelayLease>()
    init { check(ConnectedTransferGate.allows(context) && session.active()) }

    private fun eligible() = ConnectedTransferGate.allows(context) && session.active()

    internal class Binding(val scope: String, val fields: JSONArray, val stage: String) {
        val reference get() = fields.getString(6)
    }

    private fun <T : Any> current(block: () -> T): T {
        check(eligible())
        return requireNotNull(session.withCurrent(block))
    }

    fun binding(peer: String, inbound: Boolean): Binding {
        check(eligible())
        val value = endpoint.call("relayStatus", JSONObject().put("peer", peer).put("inbound", inbound))
        val tuple = value.getJSONArray("binding")
        val own = tuple.getJSONArray(if (inbound) 1 else 0)
        val friend = tuple.getJSONArray(if (inbound) 0 else 1)
        require(tuple.length() == 7 && own.getString(0) == uid && own.getLong(1) == epoch && friend.getString(0) == peer)
        check(eligible())
        val stage = value.getString("stage")
        require(stage in setOf("new", "prepared", "queued", "acknowledged", "expired"))
        return Binding(value.getString("scope"), tuple, stage)
    }

    private fun operation(op: String, peer: String, scope: String, message: String? = null,
                          digest: String? = null, packet: String? = null): JSONObject {
        check(eligible())
        val input = JSONObject().put("operation", op).put("peer", peer).put("scope", scope)
        if (message != null) input.put("message", message)
        if (digest != null) input.put("digest", digest)
        val keys = current { requireNotNull(ConnectedDeviceKeys.read(uid, epoch)) }
        return ConnectedDeviceKeys.proof(context, endpoint, uid, epoch, keys, input, packet)
            .also { check(eligible()) }
    }

    private fun header(bytes: JSONArray, binding: Binding): ReferenceHeader {
        require(bytes.length() == 13 && bytes.getString(0) == "photo-mitra.reference" && bytes.getInt(1) == 1)
        require((0 until binding.fields.length()).all { binding.fields.getString(it) == bytes.getString(it + 2) })
        fun device(i: Int) = bytes.getJSONArray(i).let { ReferenceDevice(it.getString(0), it.getLong(1), it.getString(2), it.getString(3)) }
        val model = bytes.getString(9)
        require(model == requireNotNull(profile).wireModel)
        return ReferenceHeader(device(2), device(3), UUID.fromString(bytes.getString(4)), bytes.getLong(5),
            UUID.fromString(bytes.getString(6)), bytes.getLong(7), UUID.fromString(bytes.getString(8)),
            model, UUID.fromString(bytes.getString(10)), bytes.getLong(11), bytes.getLong(12))
    }

    @Synchronized fun send(peer: String, binding: Binding = binding(peer, false)): String {
        require(binding.stage == "new" || binding.stage == "prepared" || binding.stage == "queued" ||
            binding.stage == "acknowledged")
        val prepared = operation("relayPrepare", peer, binding.scope).getJSONArray("header")
        val expected = header(prepared, binding)
        val message = expected.message.toString()
        val packet = current {
            val pin = JSONArray(requireNotNull(vault.pinned(peer)))
            require(pin.getString(0) == expected.relationship.toString() && pin.getLong(1) == expected.relationshipVersion &&
                pin.getLong(2) == epoch && pin.getLong(3) == expected.recipient.epoch &&
                ReferenceHpke.fingerprint(decode(pin.getString(4))) == expected.recipient.signingId)
            val prior = vault.relayRecord(peer, true)
            if (prior?.optString("message") == message) prior.getString("packet") else {
                val key = requireNotNull(ConnectedDeviceKeys.read(uid, epoch))
                require(ReferenceHpke.fingerprint(key.public.encoded) == expected.sender.signingId &&
                    ReferenceHpke.fingerprint(vault.withSecret(ReferenceHpke::publicKey)) == expected.sender.encryptionId)
                val payload = requireNotNull(requireNotNull(profile).outbound(binding.reference))
                try {
                    requireNotNull(profile).validate(uid, binding.reference, payload)
                    val encoded = encode(ReferenceEnvelope.seal(expected, key.private, decode(pin.getString(5)), payload))
                    vault.saveRelay(peer, true, JSONObject().put("scope", binding.scope).put("message", message).put("packet", encoded))
                    encoded
                } finally { payload.fill(0) }
            }
        }
        val work = RelayWork(uid, epoch, peer, binding.scope, message, false)
        current { RelayJobs.enqueue(context, work) }
        operation("relayUpload", peer, binding.scope, message, ReferenceHpke.fingerprint(decode(packet)), packet)
        RelayJobs.cancel(context, uid, exact = work)
        return message
    }

    @Synchronized fun receive(peer: String): String = onlineInbound(peer) {
        receive(peer, binding(peer, true))
    }

    @Synchronized fun receive(peer: String, binding: Binding): String = onlineInbound(peer) {
        if (binding.stage != "queued" && binding.stage != "acknowledged") throw FriendRequestFailure("FAILED_PRECONDITION")
        // The committed reference is its receipt. A new process can ACK it without another download.
        val receipt = installedReceipt(peer, binding) ?: install(peer, binding)
        val message = receipt.getString("message")
        if (binding.stage == "queued") {
            val work = RelayWork(uid, epoch, peer, binding.scope, message, true)
            current { RelayJobs.enqueue(context, work) }
            operation("relayAck", peer, binding.scope, message, receipt.getString("digest"))
            RelayJobs.cancel(context, uid, exact = work)
        }
        requestLease(peer, binding.scope, message)
        message
    }

    private fun install(peer: String, binding: Binding): JSONObject {
        require(binding.stage == "queued")
        val response = operation("relayFetch", peer, binding.scope)
        val expected = header(response.getJSONArray("header"), binding)
        return current {
            val packet = decode(response.getString("packet"))
            val digest = response.getString("digest")
            require(ReferenceHpke.fingerprint(packet) == digest)
            val payload = vault.openPinned(packet, expected, response.getLong("serverTime")) { _, _ -> true }
            try {
                requireNotNull(profile).validate(peer, binding.reference, payload)
                JSONObject().put("scope", binding.scope).put("message", expected.message.toString())
                    .put("digest", digest).put("payload", encode(payload))
                    .also { vault.saveRelay(peer, false, it) }
            } finally { payload.fill(0) }
        }
    }

    @Synchronized fun repair(work: RelayWork) {
        check(work.account == uid && work.epoch == epoch)
        val row = current {
            java.util.Optional.ofNullable(vault.relayRecord(work.peer, !work.inbound)?.takeIf {
                it.optString("scope") == work.scope && it.optString("message") == work.message
            })
        }.orElse(null) ?: return
        val binding = binding(work.peer, work.inbound)
        if (binding.scope != work.scope) return
        val remote = binding.fields.getJSONArray(if (work.inbound) 0 else 1)
        current {
            val pin = JSONArray(requireNotNull(vault.pinned(work.peer)))
            require(pin.getString(0) == binding.fields.getString(2) && pin.getLong(1) == binding.fields.getLong(3) &&
                pin.getLong(2) == epoch && pin.getLong(3) == remote.getLong(1) &&
                ReferenceHpke.fingerprint(decode(pin.getString(4))) == remote.getString(2) &&
                ReferenceHpke.fingerprint(decode(pin.getString(5))) == remote.getString(3))
        }
        if (work.inbound && binding.stage == "queued") {
            operation("relayAck", work.peer, work.scope, work.message, row.getString("digest"))
        } else if (!work.inbound && binding.stage == "prepared") {
            val packet = row.getString("packet")
            operation("relayUpload", work.peer, work.scope, work.message, ReferenceHpke.fingerprint(decode(packet)), packet)
        }
    }

    @Synchronized fun renew(peer: String) = onlineInbound(peer) {
        val binding = binding(peer, true)
        require(binding.stage == "acknowledged")
        val receipt = requireNotNull(installedReceipt(peer, binding))
        requestLease(peer, binding.scope, receipt.getString("message"))
    }

    @Synchronized fun lease(peer: String): RelayLease? = leases[peer]?.takeIf { eligible() }

    @Synchronized fun installed(peer: String, binding: Binding): Boolean = installedReceipt(peer, binding) != null

    private fun installedReceipt(peer: String, binding: Binding): JSONObject? = current {
        val row = vault.relayRecord(peer, false)?.takeIf { it.optString("scope") == binding.scope }
        if (row != null) {
            val payload = decode(row.getString("payload"))
            try { requireNotNull(profile).validate(peer, binding.reference, payload) } finally { payload.fill(0) }
        }
        java.util.Optional.ofNullable(row)
    }.orElse(null)

    private fun requestLease(peer: String, scope: String, message: String) {
        val started = clock()
        val response = operation("relayLease", peer, scope, message)
        leases[peer] = leaseResponse(response, scope, message, started)
    }

    @Synchronized fun readInstalled(peer: String, scope: String): ByteArray = current {
        val lease = requireNotNull(leases[peer])
        require(lease.permits(scope, lease.message, clock()))
        val row = requireNotNull(vault.relayRecord(peer, false))
        require(row.getString("scope") == scope && row.getString("message") == lease.message)
        decode(row.getString("payload"))
    }

    /** Live authorization for one friend/reference before the existing Android handoff. */
    @Synchronized fun preflight(peer: String, expectedScope: String? = null): Boolean = onlineInbound(peer) {
        val binding = binding(peer, true)
        if (expectedScope != null && binding.scope != expectedScope) { invalidate(peer); return@onlineInbound false }
        if (binding.stage != "acknowledged") { invalidate(peer); return@onlineInbound false }
        val message = requireNotNull(installedReceipt(peer, binding)).getString("message")
        val started = clock()
        val response = operation("relayPreflight", peer, binding.scope, message)
        leaseResponse(response, binding.scope, message, started)
        true
    }

    @Synchronized fun availableOffline(peer: String): Boolean {
        if (!eligible()) { leases.clear(); return false }
        val lease = leases[peer] ?: return false
        if (!lease.permits(lease.scope, lease.message, clock())) { leases.remove(peer); return false }
        return session.withCurrent {
            val record = vault.relayRecord(peer, false)
            record?.optString("scope") == lease.scope && record.optString("message") == lease.message
        } == true
    }

    private fun leaseResponse(response: JSONObject, scope: String, message: String, started: RelayClock): RelayLease {
        require(response.getString("scope") == scope && response.getString("message") == message)
        val duration = response.getLong("expires") - response.getLong("serverTime")
        return RelayLease(scope, message, started, duration)
            .also { require(it.permits(scope, message, clock())) }
    }

    @Synchronized fun invalidate(peer: String) {
        leases.remove(peer)
        RelayJobs.cancel(context, uid, epoch, peer, true)
        session.withCurrent { vault.forgetRelay(peer, false) }
    }

    private inline fun <T> onlineInbound(peer: String, work: () -> T): T = try { work() }
    catch (failure: FriendRequestFailure) {
        if (failure.denied) invalidate(peer)
        throw failure
    }

    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(encoded: String) = Base64.decode(encoded, Base64.NO_WRAP)
}
