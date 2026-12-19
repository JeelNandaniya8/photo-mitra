package org.jeelunbound.photofriends.auth

import android.content.Intent
import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.jeelunbound.photofriends.FixtureContactAccount
import org.jeelunbound.photofriends.LocalContactDiscovery
import org.jeelunbound.photofriends.normalizeContactPhone
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.jeelunbound.photofriends.FictionalCatalog
import org.jeelunbound.photofriends.FictionalFriendSync
import org.jeelunbound.photofriends.LocalConnectedInbox
import org.jeelunbound.photofriends.MainActivity
import org.jeelunbound.photofriends.storage.EncryptedLedgerStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import android.util.Base64
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.ConnectedFriendActivity
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.R
import org.jeelunbound.photofriends.core.EnrollmentConsent
import org.jeelunbound.photofriends.core.EnrollmentCodec
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.SignupActivity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConnectedFriendJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val gateway = FirebaseSignupGateway.get(context)
    private val fixture = InstrumentationRegistry.getArguments().getString("friendRunId").orEmpty()

    @Before fun isolatedBackendOnly() {
        assumeTrue(gateway.connectedFriends && context.packageName.endsWith(".authlocal"))
        require(fixture.matches(Regex("[a-z0-9]{4,12}")))
    }

    @Test fun authenticatedPeopleSendsRequest() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            signIn(screen, "bravo")
            screen.onActivity { it.startActivity(Intent(it, ConnectedFriendActivity::class.java)) }
            visibleText("bravo_$fixture")
            val username = requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "network_username")), 12000))
            username.text = "alpha_$fixture"
            label(R.string.network_search).click()
            visibleText("alpha_$fixture")
            label(R.string.network_request).click()
            label(R.string.network_outgoing)
        }
    }

    @Test fun processRestartAndAccountSwitchKeepConnectedDataScoped() {
        assertNotNull(gateway.verifiedAccess())
        ActivityScenario.launch(ConnectedFriendActivity::class.java).use {
            visibleText("bravo_$fixture")
            label(R.string.network_outgoing)
        }
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            signIn(screen, "alpha")
            screen.onActivity { it.startActivity(Intent(it, ConnectedFriendActivity::class.java)) }
            visibleText("alpha_$fixture")
            label(R.string.network_incoming)
            label(R.string.network_accept).click()
            label(R.string.connected_compare)
        }
    }

    @Test fun resumesDeletionAndPreservesLocalOfflineScope() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            signIn(screen, "alpha")
            val access = requireNotNull(gateway.verifiedAccess())
            val store = EncryptedEnrollmentStore(context)
            val owner = LocalFaceReferenceActivity.accountOwner(access.userId)
            val offline = LocalFaceReferenceActivity.LOCAL_OWNER
            val addedOffline = store.load(offline) == null
            fun fixtureFor(id: String) = EnrollmentRecord(id,
                FaceEmbedding("synthetic-test-model", FloatArray(128) { if (it == 0) 1f else 0f }),
                EnrollmentConsent("synthetic-test-consent", Instant.now()))
            store.replace(owner, fixtureFor(owner))
            if (addedOffline) store.replace(offline, fixtureFor(offline))
            val original = requireNotNull(store.load(offline)).consent.acceptedAt
            try {
                val tokenReady = CountDownLatch(1)
                var token: String? = null
                screen.onActivity { gateway.getFriendToken(access) { token = it; tokenReady.countDown() } }
                assertTrue(tokenReady.await(10, TimeUnit.SECONDS))
                val interrupted = LocalFriendEndpoint(requireNotNull(token)).call("deleteBegin")
                assertEquals("pending", interrupted.getString("phase"))
                screen.recreate()
                val completed = CountDownLatch(1)
                var result: SignupKind? = null
                screen.onActivity {
                    gateway.deleteLocalAccount(access) { result = it.kind; completed.countDown() }
                }
                assertTrue(completed.await(30, TimeUnit.SECONDS))
                assertEquals(SignupKind.DELETED, result)
                assertNull(gateway.currentSession())
                assertNull(store.load(owner))
                assertEquals(original, store.load(offline)?.consent?.acceptedAt)
                signIn(screen, "bravo")
                screen.onActivity { it.startActivity(Intent(it, ConnectedFriendActivity::class.java)) }
                visibleText("bravo_$fixture")
            } finally {
                if (addedOffline) store.delete(offline)
            }
        }
    }

    @Test fun registersAnAndroidKeystoreSigningKey() {
        val user = InstrumentationRegistry.getArguments().getString("registrationUser") ?: "bravo"
        ActivityScenario.launch(SignupActivity::class.java).use { signIn(it, user) }
        val access = requireNotNull(gateway.verifiedAccess())
        val ready = CountDownLatch(1)
        var token: String? = null
        instrumentation.runOnMainSync { gateway.getFriendToken(access) { token = it; ready.countDown() } }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        val endpoint = LocalFriendEndpoint(requireNotNull(token))
        val prior = endpoint.call("list")
        assertEquals("${user}_$fixture", prior.getJSONObject("profile").getString("username"))
        val epoch = prior.getLong("deviceEpoch")
        if (epoch > 0 && ConnectedDeviceKeys.read(access.userId, epoch) == null) {
            endpoint.call("deviceRevoke", JSONObject().put("epoch", epoch))
        }
        val key = ConnectedDeviceKeys.create(access.userId, epoch + 1)
        val input = JSONObject().put("operation", "register").put("replace", epoch > 0)
            .put("key", Base64.encodeToString(key.public.encoded, Base64.NO_WRAP))
        ConnectedDeviceKeys.proof(context, endpoint, access.userId, epoch, key, input)
        assertEquals(epoch + 1, endpoint.call("list").getLong("deviceEpoch"))
        assertNotNull(ConnectedDeviceKeys.read(access.userId, epoch + 1))
    }

    private data class RelayActor(val access: VerifiedAccountAccess, val endpoint: LocalFriendEndpoint, val epoch: Long)

    private fun relayActor(screen: ActivityScenario<SignupActivity>, user: String): RelayActor {
        signIn(screen, user)
        val access = requireNotNull(gateway.verifiedAccess())
        val ready = CountDownLatch(1)
        var token: String? = null
        screen.onActivity { gateway.getFriendToken(access) { token = it; ready.countDown() } }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        val endpoint = LocalFriendEndpoint(requireNotNull(token))
        val epoch = endpoint.call("list").getLong("deviceEpoch")
        return RelayActor(access, endpoint, epoch)
    }

    private fun register(actor: RelayActor): RelayActor {
        val uid = actor.access.userId
        val key = ConnectedDeviceKeys.create(uid, 1)
        ConnectedDeviceKeys.proof(context, actor.endpoint, uid, 0, key, JSONObject().put("operation", "register")
            .put("replace", false).put("key", Base64.encodeToString(key.public.encoded, Base64.NO_WRAP)))
        return actor.copy(epoch = 1)
    }

    private fun signed(actor: RelayActor, input: JSONObject): JSONObject = ConnectedDeviceKeys.proof(
        context, actor.endpoint, actor.access.userId, actor.epoch,
        requireNotNull(ConnectedDeviceKeys.read(actor.access.userId, actor.epoch)), input)

    private fun trust(actor: RelayActor, peer: String) = actor.endpoint.call("trust", JSONObject().put("peer", peer))
    private fun bound(operation: String, peer: String, trust: JSONObject) = JSONObject(trust.getJSONObject("scope").toString())
        .put("operation", operation).put("peer", peer).put("fingerprint", trust.getJSONObject("peer").getString("fingerprint"))
        .apply { if (operation == "grant") put("reference", trust.getString("reference")) }

    private fun approve(actor: RelayActor, peer: String, trust: JSONObject) {
        signed(actor, bound("approve", peer, trust))
        ReferenceKeyVault(context, actor.access.userId, actor.epoch).pin(peer, ConnectedDeviceKeys.pinRecord(trust))
    }

    private enum class PairedRole(val account: String, val peerAccount: String, val actions: Set<String>) {
        SENDER("alpha", "bravo", setOf("queue", "revoke")),
        RECEIVER("bravo", "alpha", setOf("receive", "verify-revoked")),
    }

    @Test fun independentPairedDeviceRole() {
        val args = InstrumentationRegistry.getArguments()
        val role = when (args.getString("pairedRole")) {
            "sender" -> PairedRole.SENDER
            "receiver" -> PairedRole.RECEIVER
            null -> { assumeTrue("Requires an explicit paired-device role", false); return }
            else -> error("Invalid paired-device role")
        }
        val action = requireNotNull(args.getString("pairedAction"))
        require(action in setOf("register", "compare", "pin") || action in role.actions)
        require(gateway.localConnectedFriends)
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val actor = relayActor(screen, role.account)
            val uid = actor.access.userId
            val account = actor.endpoint.call("list")
            assertEquals("${role.account}_$fixture", account.getJSONObject("profile").getString("username"))
            val people = account.getJSONArray("people")
            val person = (0 until people.length()).map(people::getJSONObject).single {
                it.getString("username") == "${role.peerAccount}_$fixture" && it.getString("state") == "FRIEND"
            }
            val peer = person.getString("uid")
            // Both fixtures start at epoch 1. Reject a device that contains the other role's keys.
            assertNull(ConnectedDeviceKeys.read(peer, 1))
            assertFalse(runCatching { ReferenceKeyVault(context, peer, 1).withSecret { true } }.isSuccess)
            if (action == "register") {
                assertEquals(0L, actor.epoch)
                val registered = register(actor)
                assertEquals(1L, registered.endpoint.call("list").getLong("deviceEpoch"))
                val key = requireNotNull(ConnectedDeviceKeys.read(uid, registered.epoch))
                instrumentation.sendStatus(2, fixtureKeyProtection(uid, registered.epoch, key))
                return@use
            }
            assertEquals(1L, actor.epoch)
            val key = requireNotNull(ConnectedDeviceKeys.read(uid, actor.epoch))
            val trust = trust(actor, peer)
            assertEquals(1L, trust.getJSONObject("peer").getLong("epoch"))
            val vault = ReferenceKeyVault(context, uid, actor.epoch)
            when (action) {
                "compare", "pin" -> {
                    val number = ConnectedDeviceKeys.safetyNumber(context, uid, key, peer, trust)
                    if (action == "compare") {
                        instrumentation.sendStatus(2, android.os.Bundle().apply { putString("paired_safety_number", number) })
                    } else {
                        assertEquals("Confirm the independently compared safety number", number,
                            args.getString("pairedSafetyNumber")?.replace("-", " "))
                        approve(actor, peer, trust)
                        assertEquals(ConnectedDeviceKeys.pinRecord(trust), vault.pinned(peer))
                    }
                }
                "queue", "revoke", "receive", "verify-revoked" -> runPairedRelayAction(role, action, actor, peer, trust, vault)
                else -> error("Invalid paired-device action")
            }
        }
    }

    private fun runPairedRelayAction(role: PairedRole, action: String, actor: RelayActor, peer: String,
                                    peerTrust: JSONObject, vault: ReferenceKeyVault) {
        val uid = actor.access.userId
        val isSender = role == PairedRole.SENDER
        val sender = if (isSender) uid else peer
        val revision = UUID.nameUUIDFromBytes("paired-$fixture".toByteArray(Charsets.UTF_8)).toString()
        val profile = fictionalRelayProfile(sender, revision, isSender)
        var fetches = 0
        var acknowledgements = 0
        val observed = object : FriendEndpoint by actor.endpoint {
            override fun call(operation: String, body: JSONObject): JSONObject {
                if (operation == "challenge") when (body.optString("operation")) {
                    "relayFetch" -> fetches++
                    "relayAck" -> acknowledgements++
                }
                return actor.endpoint.call(operation, body)
            }
        }
        val relay = ReferenceRelay(context, LocalConnectedSession(gateway, actor.access), observed, actor.epoch, profile)
        when (action) {
            "queue" -> {
                assertTrue(peerTrust.getBoolean("approved") && peerTrust.getBoolean("peerApproved"))
                assertEquals(ConnectedDeviceKeys.pinRecord(peerTrust), vault.pinned(peer))
                signed(actor, JSONObject().put("operation", "publish").put("reference", revision))
                signed(actor, bound("grant", peer, trust(actor, peer)))
                val message = relay.send(peer)
                val binding = relay.binding(peer, false)
                assertEquals(revision, binding.reference)
                assertEquals("queued", binding.stage)
                assertEquals(message, vault.relayRecord(peer, true)?.getString("message"))
                assertNull(vault.relayRecord(peer, false))
            }
            "revoke" -> signed(actor, bound("revoke", peer, peerTrust))
            "receive" -> {
                assertNull(vault.relayRecord(peer, false))
                assertFalse(relay.availableOffline(peer))
                val binding = relay.binding(peer, true)
                assertEquals(revision, binding.reference)
                assertEquals("queued", binding.stage)
                val message = relay.receive(peer, binding)
                assertEquals(message, relay.receive(peer))
                assertEquals(1, fetches)
                assertEquals(1, acknowledgements)
                assertTrue(relay.availableOffline(peer))
                assertTrue(relay.preflight(peer, binding.scope))
                assertNull(vault.relayRecord(peer, true))
            }
            "verify-revoked" -> {
                assertNotNull(vault.relayRecord(peer, false))
                assertEquals("PERMISSION_DENIED",
                    (runCatching { relay.preflight(peer) }.exceptionOrNull() as? FriendRequestFailure)?.status)
                assertFalse(relay.availableOffline(peer))
                assertNull(vault.relayRecord(peer, false))
                assertEquals("PERMISSION_DENIED",
                    (runCatching { relay.receive(peer) }.exceptionOrNull() as? FriendRequestFailure)?.status)
                assertEquals(0, fetches)
                assertEquals(0, acknowledgements)
            }
            else -> error("Invalid paired relay action")
        }
    }

    @Test fun syntheticRelayStagesAndRetries() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val a = register(relayActor(screen, "alpha"))
            val b = register(relayActor(screen, "bravo"))
            val aUid = a.access.userId; val bUid = b.access.userId
            val aTrust = trust(a, bUid); val bTrust = trust(b, aUid)
            val aKey = requireNotNull(ConnectedDeviceKeys.read(aUid, 1))
            val bKey = requireNotNull(ConnectedDeviceKeys.read(bUid, 1))
            assertEquals(ConnectedDeviceKeys.safetyNumber(context, aUid, aKey, bUid, aTrust),
                ConnectedDeviceKeys.safetyNumber(context, bUid, bKey, aUid, bTrust))
            approve(b, aUid, bTrust)
            val activeA = relayActor(screen, "alpha")
            approve(activeA, bUid, aTrust)
            signed(activeA, JSONObject().put("operation", "publish").put("reference", UUID.randomUUID().toString()))
            signed(activeA, bound("grant", bUid, trust(activeA, bUid)))
            val sender = SyntheticReferenceRelay(context, gateway, activeA.access, activeA.endpoint, 1)
            assertEquals(sender.send(bUid), sender.send(bUid))
        }
    }

    @Test fun expiredSyntheticRelayIsDenied() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val a = relayActor(screen, "alpha")
            val b = relayActor(screen, "bravo")
            val receiver = SyntheticReferenceRelay(context, gateway, b.access, b.endpoint, 1)
            val failure = runCatching { receiver.receive(a.access.userId) }.exceptionOrNull() as? FriendRequestFailure
            assertEquals("FAILED_PRECONDITION", failure?.status)
            assertFalse(receiver.availableOffline(a.access.userId))
        }
    }

    @Test fun syntheticRelayInstallsAcknowledgesAndRevokes() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val a = relayActor(screen, "alpha")
            val b = relayActor(screen, "bravo")
            val peer = a.access.userId
            var clock = RelayClock(1_000, 10_000, 2)
            fun receiver() = SyntheticReferenceRelay(context, gateway, b.access, b.endpoint, 1) { clock }
            val installed = receiver()
            val id = installed.receive(peer)
            assertEquals(id, installed.receive(peer))
            assertTrue(installed.availableOffline(peer))
            assertTrue(installed.preflight(peer))
            val reopened = receiver()
            assertFalse(reopened.availableOffline(peer))
            reopened.renew(peer)
            assertTrue(reopened.availableOffline(peer))
            clock = RelayClock(86_401_000, 86_410_000, 2)
            assertFalse(reopened.availableOffline(peer))
            reopened.renew(peer)
            clock = clock.copy(wall = clock.wall - 1)
            assertFalse(reopened.availableOffline(peer))
            reopened.renew(peer)
            clock = clock.copy(boot = 3, elapsed = 1)
            assertFalse(reopened.availableOffline(peer))
            reopened.renew(peer)
            assertTrue(reopened.availableOffline(peer))
            relayActor(screen, "alpha")
            assertFalse(reopened.availableOffline(peer))
            assertNotNull(ReferenceKeyVault(context, b.access.userId, 1).relayRecord(peer, false))
            val activeB = relayActor(screen, "bravo")
            var withdrewAfterChallenge = false
            val withdrawBeforeProof = object : FriendEndpoint by activeB.endpoint {
                override fun call(operation: String, body: JSONObject): JSONObject {
                    val response = activeB.endpoint.call(operation, body)
                    if (operation == "challenge" && body.optString("operation") == "relayPreflight") {
                        signed(a, bound("revoke", b.access.userId, trust(a, b.access.userId)))
                        withdrewAfterChallenge = true
                    }
                    return response
                }
            }
            val current = SyntheticReferenceRelay(context, gateway, activeB.access, withdrawBeforeProof, 1)
            current.renew(peer)
            assertTrue(current.availableOffline(peer))
            val error = runCatching { current.preflight(peer) }.exceptionOrNull() as? FriendRequestFailure
            assertTrue("Withdrawal happened after the live challenge and before proof", withdrewAfterChallenge)
            assertEquals("PERMISSION_DENIED", error?.status)
            assertFalse(current.availableOffline(peer))
            assertNull(ReferenceKeyVault(context, b.access.userId, 1).relayRecord(peer, false))
            assertEquals("PERMISSION_DENIED", (runCatching { current.receive(peer) }.exceptionOrNull() as? FriendRequestFailure)?.status)
        }
    }

    @Test fun sharedRelayResumesPendingAcknowledgementWithoutFetchingAgain() {
        val args = InstrumentationRegistry.getArguments()
        val foreground = args.getString("leaveForegroundAck") == "true"
        fun actor(user: String) = ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, user) }
        val a = register(actor("alpha"))
        val b = register(actor("bravo"))
        val peer = a.access.userId
        val recipient = b.access.userId
        approve(b, peer, trust(b, peer))
        val sender = actor("alpha")
        approve(sender, recipient, trust(sender, recipient))
        val revision = if (foreground) foregroundRevision() else UUID.randomUUID().toString()
        signed(sender, JSONObject().put("operation", "publish").put("reference", revision))
        signed(sender, bound("grant", recipient, trust(sender, recipient)))
        fun relay(actor: RelayActor, endpoint: FriendEndpoint = actor.endpoint): ReferenceRelay {
            if (!foreground) return SyntheticReferenceRelay(context, gateway, actor.access, endpoint, actor.epoch)
            val profile = fictionalRelayProfile(peer, revision, actor.access.userId == peer)
            return ReferenceRelay(context, LocalConnectedSession(gateway, actor.access), endpoint, actor.epoch, profile)
        }
        if (InstrumentationRegistry.getArguments().getString("leaveDurableUpload") == "true") {
            val interruptedUpload = object : FriendEndpoint by sender.endpoint {
                override fun call(operation: String, body: JSONObject): JSONObject {
                    if (operation == "challenge" && body.optString("operation") == "relayUpload")
                        throw FriendRequestFailure("UNAVAILABLE")
                    return sender.endpoint.call(operation, body)
                }
            }
            val relay = SyntheticReferenceRelay(context, gateway, sender.access, interruptedUpload, sender.epoch)
            assertEquals("UNAVAILABLE", (runCatching { relay.send(recipient) }.exceptionOrNull() as? FriendRequestFailure)?.status)
            val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
            val job = scheduler.allPendingJobs.single { it.service.className == RelayJobService::class.java.name }
            assertFalse(requireNotNull(RelayWork.read(job.extras)).inbound)
            instrumentation.sendStatus(2, android.os.Bundle().apply { putInt("relay_job_id", job.id) })
            return
        }
        val message = relay(sender).send(recipient)
        val receiver = actor("bravo")
        val interrupted = object : FriendEndpoint by receiver.endpoint {
            override fun call(operation: String, body: JSONObject): JSONObject {
                if (operation == "challenge" && body.optString("operation") == "relayAck")
                    throw FriendRequestFailure("UNAVAILABLE")
                return receiver.endpoint.call(operation, body)
            }
        }
        val first = relay(receiver, interrupted)
        assertEquals("UNAVAILABLE", (runCatching { first.receive(peer) }.exceptionOrNull() as? FriendRequestFailure)?.status)
        assertFalse(first.availableOffline(peer))
        assertEquals(message, ReferenceKeyVault(context, recipient, receiver.epoch).relayRecord(peer, false)?.getString("message"))

        if (foreground || args.getString("leaveDurableAck") == "true") {
            val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
            val job = scheduler.allPendingJobs.single { it.service.className == RelayJobService::class.java.name }
            assertEquals(message, RelayWork.read(job.extras)?.message)
            if (foreground) {
                EncryptedEnrollmentStore(context).replace(
                    LocalFaceReferenceActivity.accountOwner(recipient), foregroundEnrollment(recipient))
                // Isolate foreground recovery from the otherwise eligible background job.
                scheduler.cancel(job.id)
                instrumentation.sendStatus(2, android.os.Bundle().apply { putInt("staging_pid", android.os.Process.myPid()) })
                return
            }
            if (InstrumentationRegistry.getArguments().getString("revokeBeforeRecovery") == "true") {
                signed(sender, bound("revoke", recipient, trust(sender, recipient)))
            }
            instrumentation.sendStatus(2, android.os.Bundle().apply { putInt("relay_job_id", job.id) })
            return
        }

        var fetches = 0
        val countFetch = object : FriendEndpoint by receiver.endpoint {
            override fun call(operation: String, body: JSONObject): JSONObject {
                if (operation == "challenge" && body.optString("operation") == "relayFetch") fetches++
                return receiver.endpoint.call(operation, body)
            }
        }
        val restarted = SyntheticReferenceRelay(context, gateway, receiver.access, countFetch, receiver.epoch)
        assertFalse(restarted.availableOffline(peer))
        assertEquals(message, restarted.receive(peer))
        assertEquals(message, restarted.receive(peer))
        assertEquals(0, fetches)
        assertTrue(restarted.availableOffline(peer))
        assertTrue(restarted.preflight(peer))
    }

    private fun foregroundRevision() = UUID.nameUUIDFromBytes("foreground-$fixture".toByteArray()).toString()

    private fun fictionalRelayProfile(owner: String, expectedRevision: String, outbound: Boolean): ReferencePayloadProfile =
        object : ReferencePayloadProfile {
            override val wireModel = "synthetic-relay-v1"
            override fun localVersion() = expectedRevision.takeIf { outbound }
            override fun outbound(revision: String) =
                if (outbound && revision == expectedRevision) EnrollmentCodec.encode(foregroundEnrollment(owner)) else null
            override fun validate(sender: String, revision: String, payload: ByteArray) {
                require(sender == owner && revision == expectedRevision)
                val expected = EnrollmentCodec.encode(foregroundEnrollment(owner))
                try { require(expected.contentEquals(payload)) } finally { expected.fill(0) }
            }
        }

    private fun foregroundEnrollment(uid: String): EnrollmentRecord {
        val embedding = FaceEmbedding(OpenCvFaceAnalyzer.MODEL_VERSION, FloatArray(128).apply { this[0] = 1f })
        return EnrollmentRecord(LocalFaceReferenceActivity.accountOwner(uid), embedding,
            EnrollmentConsent("fictional-v1", Instant.ofEpochSecond(120)))
    }

    @Test fun freshProcessReopensConnectionsAndAcknowledgesSavedReceipt() {
        val args = InstrumentationRegistry.getArguments()
        val originalPid = requireNotNull(args.getString("stagingPid")).toInt()
        val deliveryDeadline = requireNotNull(args.getString("deliveryDeadline")).toLong()
        assertNotEquals(originalPid, android.os.Process.myPid())
        val access = requireNotNull(gateway.verifiedAccess())
        val token = AtomicReference<String?>()
        val tokenReady = CountDownLatch(1)
        instrumentation.runOnMainSync { gateway.getFriendToken(access) { token.set(it); tokenReady.countDown() } }
        assertTrue(tokenReady.await(10, TimeUnit.SECONDS))
        val account = LocalFriendEndpoint(requireNotNull(token.get())).call("list")
        assertEquals("bravo_$fixture", account.getJSONObject("profile").getString("username"))
        val peer = account.getJSONArray("people").getJSONObject(0).getString("uid")
        val epoch = account.getLong("deviceEpoch")
        val vault = ReferenceKeyVault(context, access.userId, epoch)
        val receipt = requireNotNull(vault.relayRecord(peer, false))
        val message = receipt.getString("message")
        val recoveredLease = AtomicReference<Long?>()
        val leaseChallenges = ConcurrentHashMap.newKeySet<String>()
        val revision = foregroundRevision()
        LocalConnectedInbox.installFixtures(FictionalCatalog(setOf(peer, access.userId),
            { uid, version -> if (uid == peer && version == revision) foregroundEnrollment(peer) else null },
            { false }, { null }, wrapEndpoint = { endpoint ->
                object : FriendEndpoint by endpoint {
                    override fun call(operation: String, body: JSONObject): JSONObject {
                        val response = endpoint.call(operation, body)
                        if (operation == "challenge" && body.optString("operation") == "relayLease")
                            leaseChallenges.add(response.getString("challengeId"))
                        if (operation == "prove" && leaseChallenges.remove(body.getString("challengeId")))
                            recoveredLease.set(response.getLong("expires"))
                        return response
                    }
                }
            }))
        try {
            assertTrue(requireNotNull(LocalConnectedInbox.source(context)).snapshot().friends.isEmpty())
            ActivityScenario.launch(ConnectedFriendActivity::class.java).use {
                visibleText("bravo_$fixture")
                assertTrue("Foreground Connections activates the saved reference", device.wait(
                    androidx.test.uiautomator.Condition<UiDevice, Boolean> {
                        LocalConnectedInbox.source(context)?.snapshot()?.friends?.singleOrNull()?.id == peer
                    }, 20_000))
                assertEquals(message, vault.relayRecord(peer, false)?.getString("message"))
                assertEquals(deliveryDeadline, recoveredLease.get())
            }
        } finally {
            LocalConnectedInbox.installFixtures(null)
            EncryptedEnrollmentStore(context).delete(LocalFaceReferenceActivity.accountOwner(access.userId))
            vault.forgetRelay(peer, false)
        }
    }

    @Test fun resumedUploadCanBeFetchedAfterInterruptedDownload() {
        val receiver = ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, "bravo") }
        val peer = receiver.endpoint.call("list").getJSONArray("people").getJSONObject(0).getString("uid")
        var fetches = 0
        val broken = object : FriendEndpoint by receiver.endpoint {
            override fun call(operation: String, body: JSONObject): JSONObject {
                if (operation == "challenge" && body.optString("operation") == "relayFetch" && ++fetches == 1)
                    throw FriendRequestFailure("UNAVAILABLE")
                return receiver.endpoint.call(operation, body)
            }
        }
        val relay = SyntheticReferenceRelay(context, gateway, receiver.access, broken, receiver.epoch)
        assertEquals("UNAVAILABLE", (runCatching { relay.receive(peer) }.exceptionOrNull() as? FriendRequestFailure)?.status)
        assertNull(ReferenceKeyVault(context, receiver.access.userId, receiver.epoch).relayRecord(peer, false))
        relay.receive(peer)
        assertEquals(2, fetches)
        assertTrue(relay.availableOffline(peer))
    }

    @Test fun durableAckDoesNotRestoreOfflineAuthorization() {
        val args = InstrumentationRegistry.getArguments()
        val expired = args.getString("expectExpiredRelay") == "true"
        val manualRepair = args.getString("repairRestoredReceipt") == "true"
        if (expired || manualRepair) ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, "bravo") }
        val access = requireNotNull(gateway.verifiedAccess())
        val ready = CountDownLatch(1)
        var token: String? = null
        instrumentation.runOnMainSync { gateway.getFriendToken(access) { token = it; ready.countDown() } }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        val endpoint = LocalFriendEndpoint(requireNotNull(token))
        val account = endpoint.call("list")
        assertEquals("bravo_$fixture", account.getJSONObject("profile").getString("username"))
        val peer = account.getJSONArray("people").getJSONObject(0).getString("uid")
        val relay = SyntheticReferenceRelay(context, gateway, access, endpoint, account.getLong("deviceEpoch"))
        assertFalse(relay.availableOffline(peer))
        val binding = relay.binding(peer, true)
        if (manualRepair) {
            // This is an explicit probe of the saved receipt with no OS dispatch.
            assertEquals("queued", binding.stage)
            val epoch = account.getLong("deviceEpoch")
            val receipt = requireNotNull(ReferenceKeyVault(context, access.userId, epoch).relayRecord(peer, false))
            assertEquals(binding.scope, receipt.getString("scope"))
            relay.repair(RelayWork(access.userId, epoch, peer, binding.scope, receipt.getString("message"), true))
            assertEquals("acknowledged", relay.binding(peer, true).stage)
            assertFalse(relay.availableOffline(peer))
            return
        }
        if (expired) {
            assertEquals("expired", binding.stage)
            assertTrue(runCatching { relay.renew(peer) }.isFailure)
            assertFalse(relay.availableOffline(peer))
            return
        }
        assertEquals("acknowledged", binding.stage)
        relay.renew(peer)
        assertTrue(relay.availableOffline(peer))

        val epoch = account.getLong("deviceEpoch")
        val receipt = requireNotNull(ReferenceKeyVault(context, access.userId, epoch).relayRecord(peer, false))
        val scheduler = context.getSystemService(android.app.job.JobScheduler::class.java)
        RelayJobs.enqueue(context, RelayWork(access.userId, epoch, peer, binding.scope, receipt.getString("message"), true))
        val old = scheduler.allPendingJobs.single { it.service.className == RelayJobService::class.java.name }
        ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, "alpha") }
        assertFalse(RelayJobs.valid(context, old.extras))
        assertNull(scheduler.getPendingJob(old.id))
        assertFalse(relay.availableOffline(peer))
    }

    @Test fun fictionalReferencesAutomaticallyDriveConnectedPhotoReview() {
        val artwork = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val left = Bitmap.createBitmap(artwork, 0, 0, artwork.width / 2, artwork.height)
        val right = Bitmap.createBitmap(artwork, artwork.width / 2, 0, artwork.width / 2, artwork.height)
        val analyzer = OpenCvFaceAnalyzer.get(context)
        val leftFace = requireNotNull(analyzer.analyzeSingleFace(left)).embedding
        val rightFace = requireNotNull(analyzer.analyzeSingleFace(right)).embedding
        val photos = ConcurrentHashMap.newKeySet<Uri>()
        val known = ConcurrentHashMap<Pair<String, String>, EnrollmentRecord>()
        val own = ConcurrentHashMap<String, String>()
        val enrollments = EncryptedEnrollmentStore(context)
        val users = mutableListOf<String>()
        val calls = AtomicInteger()
        val completedScans = AtomicInteger()
        val blockScan = AtomicBoolean()
        val blocked = CountDownLatch(1)
        val continueScan = CountDownLatch(1)
        val preflightAction = AtomicReference<(() -> Unit)?>(null)
        val preflightRevoked = CountDownLatch(1)
        fun addPhoto(bitmap: Bitmap): Uri {
            val resolver = context.contentResolver
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "fictional-connected-${UUID.randomUUID()}.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            photos.add(uri)
            requireNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
            return uri
        }
        fun enrollment(uid: String, embedding: FaceEmbedding, version: String = UUID.randomUUID().toString()) {
            val owner = LocalFaceReferenceActivity.accountOwner(uid)
            val record = EnrollmentRecord(owner, embedding, EnrollmentConsent("fictional-v1", Instant.ofEpochSecond(120)))
            enrollments.replace(owner, record)
            known[uid to version] = record
            own[uid] = version
        }
        fun await(label: String, condition: () -> Boolean) =
            assertTrue(label, device.wait(androidx.test.uiautomator.Condition<UiDevice, Boolean> { condition() }, 35_000))
        fun monitor(source: FictionalFriendSync): AutoCloseable {
            lateinit var handle: AutoCloseable
            instrumentation.runOnMainSync { handle = source.monitor() }
            return AutoCloseable { instrumentation.runOnMainSync { handle.close() } }
        }
        fun source() = requireNotNull(LocalConnectedInbox.source(context))
        fun boundStatus(actor: RelayActor, peer: String, inbound: Boolean) = actor.endpoint.call("relayStatus",
            JSONObject().put("peer", peer).put("inbound", inbound))
        fun intent() = Intent(context, MainActivity::class.java).putExtra("connected_photo_inbox", true)
        fun readyRow(name: String, count: Int) = name + "\n" +
            context.resources.getQuantityString(R.plurals.inbox_ready_count, count, count)
        fun waitText(value: String) = assertTrue("UI expected: $value", device.wait(Until.hasObject(By.text(value)), 45_000))
        fun tap(id: Int) {
            val res = context.resources.getResourceEntryName(id)
            requireNotNull(device.wait(Until.findObject(By.res(context.packageName, res)), 12_000)) { "Missing $res" }.click()
        }
        fun signInActor(user: String) = ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, user) }
        fun checkpoint(label: String) { android.util.Log.i("PMConnectedCheck", label) }
        try {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            run {
                val a = register(signInActor("alpha"))
                val c = register(signInActor("charlie"))
                val b = register(signInActor("bravo"))
                val aUid = a.access.userId; val bUid = b.access.userId; val cUid = c.access.userId
                users += listOf(aUid, bUid, cUid)
                enrollment(aUid, leftFace); enrollment(bUid, rightFace); enrollment(cUid, rightFace)
                LocalConnectedInbox.installFixtures(FictionalCatalog(users.toSet(), { uid, version -> known[uid to version] },
                    photos::contains, own::get, scan = { bitmap ->
                        calls.incrementAndGet()
                        if (blockScan.compareAndSet(true, false)) {
                            blocked.countDown()
                            check(continueScan.await(20, TimeUnit.SECONDS))
                        }
                        analyzer.analyze(bitmap)
                    }, scanSettled = { completedScans.incrementAndGet() }, beforePreflightProof = { preflightAction.getAndSet(null)?.invoke() }))
                val bSetup = source()
                monitor(bSetup).use {
                    await("Shows pending friendship") { R.string.connected_reference_wait_friend in bSetup.snapshot().statuses.values }
                    for (peer in listOf(aUid, cUid)) b.endpoint.call("change", JSONObject().put("peer", peer)
                        .put("action", "accept").put("revision", 1).put("requestId", UUID.randomUUID().toString()))
                    bSetup.refresh()
                    await("Waits for trusted device verification") { R.string.connected_reference_wait_keys in bSetup.snapshot().statuses.values }
                    approve(b, aUid, trust(b, aUid)); approve(b, cUid, trust(b, cUid))
                }
                fun sendAs(user: String) {
                    val sender = signInActor(user)
                    val senderSource = source()
                    approve(sender, bUid, trust(sender, bUid))
                    senderSource.setConsent(sender.endpoint, bUid, true)
                    ActivityScenario.launch(ConnectedFriendActivity::class.java).use {
                        await("Sender asynchronously queues one approved ciphertext") {
                            runCatching { boundStatus(sender, bUid, false).getString("stage") == "queued" }.getOrDefault(false)
                        }
                    }
                }
                sendAs("alpha")
                sendAs("charlie")
                val bActive = signInActor("bravo")
                val receiver = source()
                addPhoto(artwork)
                val leftUri = addPhoto(left)
                addPhoto(right)
                ActivityScenario.launch<MainActivity>(intent()).use {
                    waitText(readyRow("Fixture alpha", 2))
                    waitText(readyRow("Fixture charlie", 2))
                    assertEquals(setOf(aUid, cUid), receiver.revisions().keys)
                    checkpoint("Asynchronous sync and independent group queues")
                    for (peer in listOf(aUid, cUid)) {
                        assertEquals("acknowledged", boundStatus(bActive, peer, true).getString("stage"))
                        assertNotNull(ReferenceKeyVault(context, bUid, 1).relayRecord(peer, false))
                    }
                    visibleText(readyRow("Fixture alpha", 2)).click()
                    waitText("Send 2 photos")
                    await("Initial gallery scan completes") { completedScans.get() > 0 }
                    val initialCalls = calls.get()
                    val initialScans = completedScans.get()
                    context.contentResolver.notifyChange(leftUri, null)
                    await("Unchanged gallery scan completes") { completedScans.get() > initialScans }
                    assertEquals("Unchanged gallery reuses decisions", initialCalls, calls.get())
                    addPhoto(left)
                    waitText("3 pending photos")
                    assertEquals("Only the new photo needs inference", initialCalls + 1, calls.get())
                    requireNotNull(context.contentResolver.openOutputStream(leftUri, "wt")).use {
                        check(right.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    context.contentResolver.notifyChange(leftUri, null)
                    waitText("2 pending photos")
                    assertEquals("Only the edited photo needs inference", initialCalls + 2, calls.get())
                    checkpoint("Cache reuse, new and edited photos")
                    tap(R.id.friend_photo_preview)
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 10_000))
                    device.pressBack()
                    waitText("2 pending photos")
                    tap(R.id.friend_photo_check)
                    tap(R.id.friend_photo_send)
                    assertTrue("Android chooser opened", device.wait(Until.gone(By.pkg(context.packageName).depth(0)), 10_000))
                    device.pressBack()
                    waitText("1 pending photo")
                    tap(R.id.friend_photo_undo)
                    waitText("2 pending photos")
                    assertTrue(EncryptedLedgerStore(context).load(receiver.ownerId).entries.isEmpty())

                    blockScan.set(true)
                    addPhoto(right)
                    assertTrue("New scan reached inference", blocked.await(20, TimeUnit.SECONDS))
                    try {
                        signed(c, bound("revoke", bUid, trust(c, bUid)))
                        receiver.refresh()
                        await("Revocation removes the reference during inference") { cUid !in receiver.revisions() }
                    } finally { continueScan.countDown() }
                    waitText("2 pending photos")
                    assertFalse(receiver.revisions().containsKey(cUid))

                    preflightAction.set {
                        signed(a, bound("revoke", bUid, trust(a, bUid)))
                        preflightRevoked.countDown()
                    }
                    tap(R.id.friend_photo_send)
                    assertTrue("Consent revoked between status and the signed preflight", preflightRevoked.await(20, TimeUnit.SECONDS))
                    await("Signed preflight denied; reference and pending selection disappear") { aUid !in receiver.revisions() }
                    waitText(context.getString(R.string.connected_photo_inbox))
                    assertTrue(EncryptedLedgerStore(context).load(receiver.ownerId).entries.isEmpty())
                }
                checkpoint("Chooser, Undo, revocation during inference and preflight")
                val replaced = own.getValue(aUid)
                enrollment(aUid, rightFace)
                assertNotEquals(replaced, own[aUid])
                sendAs("alpha")
                val bAgain = signInActor("bravo")
                val current = source()
                ActivityScenario.launch<MainActivity>(intent()).use {
                    waitText(readyRow("Fixture alpha", 4))
                    assertEquals(setOf(aUid), current.revisions().keys)
                    assertEquals("acknowledged", boundStatus(bAgain, aUid, true).getString("stage"))
                }
                checkpoint("Replaced reference")
                // Two equal fictional references should only produce unchecked review candidates.
                sendAs("charlie")
                val bReview = signInActor("bravo")
                fun uncertainRow(name: String, count: Int) = name + "\n" +
                    context.resources.getQuantityString(R.plurals.people_uncertain_count, count, count)
                val reviewSource = source()
                ActivityScenario.launch<MainActivity>(intent()).use {
                    waitText(uncertainRow("Fixture alpha", 4))
                    waitText(uncertainRow("Fixture charlie", 4))
                    visibleText(uncertainRow("Fixture alpha", 4)).click()
                    assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "friend_photo_send").enabled(false)), 10_000))
                    tap(R.id.friend_photo_review)
                    assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "friend_photo_check").checked(false)), 10_000))
                    tap(R.id.friend_photo_preview)
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 10_000))
                    signed(a, bound("revoke", bUid, trust(a, bUid)))
                    reviewSource.refresh()
                    waitText(context.getString(R.string.friend_preview_unavailable))
                    device.pressBack()
                }

                checkpoint("Uncertain review stays unchecked; revoked preview closes access")
                // Exercise a real queued ciphertext in a fetch/revoke race.
                sendAs("alpha")
                val reader = signInActor("bravo")
                val scope = boundStatus(reader, aUid, true).getString("scope")
                val fetch = JSONObject().put("operation", "relayFetch").put("peer", aUid).put("scope", scope)
                val revoke = bound("revoke", bUid, trust(a, bUid))
                val start = CountDownLatch(1)
                val racers = Executors.newFixedThreadPool(2)
                try {
                    val got = racers.submit(Callable { start.await(); runCatching { signed(reader, fetch) } })
                    val withdrew = racers.submit(Callable { start.await(); signed(a, revoke) })
                    start.countDown()
                    withdrew.get(15, TimeUnit.SECONDS)
                    val result = got.get(15, TimeUnit.SECONDS)
                    result.onSuccess { assertTrue(it.has("packet")) }.onFailure {
                        assertEquals("PERMISSION_DENIED", (it as? FriendRequestFailure)?.status)
                    }
                    val late = runCatching { signed(reader, fetch) }.exceptionOrNull() as? FriendRequestFailure
                    assertEquals("PERMISSION_DENIED", late?.status)
                } finally { racers.shutdownNow() }
                assertEquals(bUid, bReview.access.userId)
                checkpoint("Concurrent fetch/revocation")
                val stranger = signInActor("delta")
                assertNull(LocalConnectedInbox.source(context))
                assertTrue(current.revisions().isEmpty())
                val error = runCatching { boundStatus(stranger, aUid, true) }.exceptionOrNull() as? FriendRequestFailure
                assertEquals("PERMISSION_DENIED", error?.status)
            }
        } finally {
            continueScan.countDown()
            LocalConnectedInbox.installFixtures(null)
            photos.forEach { context.contentResolver.delete(it, null, null) }
            users.forEach { uid -> enrollments.delete(LocalFaceReferenceActivity.accountOwner(uid)) }
            left.recycle(); right.recycle(); artwork.recycle()
        }
    }

    private fun installContactFixtures(reads: AtomicInteger) {
        fun account(name: String, optIn: Boolean = true, verified: Boolean = true) =
            FixtureContactAccount("${name}_$fixture", optIn, verified)
        LocalContactDiscovery.installFixtures("US", mapOf(
            "+12025550101" to account("charlie"),
            "+12025550102" to account("delta", optIn = false),
            "+12025550103" to account("echo"),
            "+12025550104" to account("foxtrot"),
            "+12025550105" to account("golf", verified = false),
            "+442079460123" to account("hotel"),
        ), fixturePhones = {
            reads.incrementAndGet()
            listOf("(202) 555-0101", "+1 202 555 0101", "202-555-0102", "202-555-0103",
                "202-555-0104", "202-555-0105", "011 44 20 7946 0123", "+44 20 7946 0123")
        })
    }

    @Test fun contactDiscoveryKeepsPermissionSuggestionsAndFriendshipSeparate() {
        val reads = AtomicInteger()
        installContactFixtures(reads)
        fun signedIn(user: String) = ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, user) }
        fun permissionAction(action: String) {
            visibleText(context.getString(R.string.contacts_discovery_start)).click()
            visibleText(context.getString(R.string.contacts_discovery_explanation))
            requireNotNull(device.wait(Until.findObject(By.res("android", "button1")), 8_000)).click()
            val button = requireNotNull(device.wait(
                Until.findObject(By.res(java.util.regex.Pattern.compile(".*:id/$action"))), 12_000))
            button.click()
        }
        fun search(name: String) {
            val field = requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "network_username")), 8_000))
            field.setText("${name}_$fixture")
            label(R.string.network_search).click()
            visibleText("Contact fixture $name")
        }
        fun ActivityScenario<ConnectedFriendActivity>.visibleLabels(): List<String> {
            val output = mutableListOf<String>()
            fun collect(view: View) {
                if (view is TextView && view.isShown) output += view.text.toString()
                if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
            }
            onActivity { collect(it.window.decorView) }
            return output
        }
        try {
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.READ_CONTACTS))
            signedIn("alpha")
            ActivityScenario.launch(ConnectedFriendActivity::class.java).use { activity ->
                permissionAction("permission_deny_button")
                label(R.string.contacts_discovery_denied)
                assertEquals(0, reads.get())
                search("delta")
                permissionAction("permission_allow_button")
                visibleText("Contact fixture charlie")
                visibleText("Contact fixture hotel")
                val displayed = activity.visibleLabels()
                assertEquals(1, displayed.count { it == "Contact fixture charlie" })
                assertEquals(1, displayed.count { it == "Contact fixture hotel" })
                // Delta is visible solely as the exact username-search result.
                assertEquals(1, displayed.count { it == "Contact fixture delta" })
                for (name in listOf("echo", "foxtrot", "golf")) assertFalse("Hidden fixture: $name", "Contact fixture $name" in displayed)
                assertEquals(2, displayed.count { it == context.getString(R.string.contacts_hide_suggestion) })
                label(R.string.contacts_hide_suggestion).click()
                assertTrue(device.wait(Until.gone(By.text("Contact fixture charlie")), 8_000))
            }
            val afterAlpha = reads.get()
            signedIn("bravo")
            ActivityScenario.launch(ConnectedFriendActivity::class.java).use {
                label(R.string.contacts_discovery_start)
                assertEquals(afterAlpha, reads.get())
                assertFalse(device.hasObject(By.text("Contact fixture hotel")))
                search("charlie")
            }
            signedIn("alpha")
            ActivityScenario.launch(ConnectedFriendActivity::class.java).use { activity ->
                visibleText("Contact fixture hotel")
                assertFalse("Hidden suggestion survives returning to the account", "Contact fixture charlie" in activity.visibleLabels())
                label(R.string.network_request).click()
                label(R.string.network_outgoing)
                assertFalse(R.string.connected_reference_permission.let(context::getString) in activity.visibleLabels())
            }
            val hotel = signedIn("hotel")
            val pending = hotel.endpoint.call("list").getJSONArray("people").getJSONObject(0)
            assertEquals("INCOMING", pending.getString("state"))
            hotel.endpoint.call("change", JSONObject().put("peer", pending.getString("uid")).put("action", "accept")
                .put("revision", pending.getLong("revision")).put("requestId", UUID.randomUUID().toString()))
        } finally {
            LocalContactDiscovery.clearFixtures()
        }
    }

    @Test fun withdrawnContactPermissionKeepsUsernameSearchAvailable() {
        val reads = AtomicInteger()
        installContactFixtures(reads)
        try {
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.READ_CONTACTS))
            ActivityScenario.launch(SignupActivity::class.java).use { relayActor(it, "alpha") }
            ActivityScenario.launch(ConnectedFriendActivity::class.java).use {
                label(R.string.contacts_discovery_denied)
                assertEquals(0, reads.get())
                val field = requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "network_username")), 8_000))
                field.setText("delta_$fixture")
                label(R.string.network_search).click()
                visibleText("Contact fixture delta")
            }
        } finally { LocalContactDiscovery.clearFixtures() }
    }

    @Test fun contactNormalizationUsesInternationalAndLocalNumberingPlans() {
        assertEquals("+12025550101", normalizeContactPhone("(202) 555-0101", "US"))
        assertEquals("+12025550101", normalizeContactPhone("२०२ ५५५ ०१०१", "US"))
        assertEquals("+442079460123", normalizeContactPhone("020 7946 0123", "GB"))
        assertEquals("+442079460123", normalizeContactPhone("011 44 20 7946 0123", "US"))
        assertEquals("+442079460123", normalizeContactPhone("+44 20 7946 0123", ""))
        assertNull(normalizeContactPhone("020 7946 0123", ""))
        assertNull(normalizeContactPhone("+1 202 555 0101 ext 42", "US"))
        assertNull(normalizeContactPhone("999", "GB"))
    }

    private fun signIn(screen: ActivityScenario<SignupActivity>, user: String) {
        val signedOut = CountDownLatch(1)
        screen.onActivity { activity -> gateway.signOut(activity) { signedOut.countDown() } }
        assertTrue(signedOut.await(5, TimeUnit.SECONDS))
        val ready = CountDownLatch(1)
        var result: SignupKind? = null
        screen.onActivity { activity ->
            gateway.signInEmail(activity, "$user-$fixture@example.invalid", "synthetic-fixture-password") {
                result = it.kind
                ready.countDown()
            }
        }
        assertTrue(ready.await(15, TimeUnit.SECONDS))
        assertEquals(SignupKind.VERIFIED, result)
    }

    private fun label(id: Int) = visibleText(context.getString(id))

    private fun visibleText(value: String): UiObject2 {
        val selector = By.text(value)
        val found = device.wait(Until.findObject(selector), 5000)
        if (found != null && !found.visibleBounds.isEmpty) return found
        UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().text(value))
        return requireNotNull(device.wait(Until.findObject(selector), 8000)) { "Missing connected row or action" }
    }
}
