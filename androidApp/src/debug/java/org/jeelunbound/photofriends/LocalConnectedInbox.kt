package org.jeelunbound.photofriends

import android.content.Context
import android.net.Uri
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.FriendEndpoint
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import org.jeelunbound.photofriends.core.EnrollmentCodec
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.gallery.AndroidGalleryMatcher
import android.graphics.Bitmap
import org.jeelunbound.photofriends.vision.FaceObservation
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.json.JSONObject
import org.jeelunbound.photofriends.auth.ConnectedTransferGate
import org.jeelunbound.photofriends.auth.LocalConnectedSession
import org.jeelunbound.photofriends.auth.MatchableReferencePayloadProfile

/** Installed only by instrumentation with its fictional account, reference and gallery allowlists. */
internal class FictionalCatalog(
    val accounts: Set<String>,
    val reference: (String, String) -> EnrollmentRecord?,
    val photo: (Uri) -> Boolean,
    val ownRevision: (String) -> String?,
    val scan: ((Bitmap) -> List<FaceObservation>)? = null,
    val scanSettled: () -> Unit = {},
    val beforePreflightProof: (String) -> Unit = {},
    val wrapEndpoint: (FriendEndpoint) -> FriendEndpoint = { it },
)

internal object LocalConnectedInbox {
    @Volatile private var catalog: FictionalCatalog? = null
    private var current: FictionalFriendSync? = null

    @Synchronized fun installFixtures(fixtures: FictionalCatalog?): Unit {
        current?.close()
        current = null
        catalog = fixtures
    }

    fun refresh(context: Context) { source(context)?.refresh() }

    fun setConsent(context: Context, endpoint: FriendEndpoint, peer: String, enabled: Boolean) =
        requireNotNull(source(context)).setConsent(endpoint, peer, enabled)

    @Synchronized fun source(context: Context): FictionalFriendSync? {
        val fixtures = catalog ?: return null
        if (!ConnectedTransferGate.allows(context)) return null
        val app = context.applicationContext as? android.app.Application ?: return null
        val gateway = FirebaseSignupGateway.get(app)
        val access = gateway.verifiedAccess() ?: return null
        if (access.userId !in fixtures.accounts) return null
        current?.takeIf { it.access.generation == access.generation && it.access.userId == access.userId }?.let { return it }
        current?.close()
        val profile = FictionalPayloadProfile(access.userId, fixtures)
        val session = LocalConnectedSession(gateway, access) { endpoint ->
            fixtures.wrapEndpoint(object : FriendEndpoint by endpoint {
                override fun call(operation: String, body: JSONObject): JSONObject {
                    if (operation == "challenge" && body.optString("operation") == "relayPreflight") {
                        fixtures.beforePreflightProof(body.getString("peer"))
                    }
                    return endpoint.call(operation, body)
                }
            })
        }
        val shared = ConnectedFriendSync(app, session, profile, fixtures.accounts::contains, fixtures.photo)
        return FictionalFriendSync(app, access, fixtures, shared).also { current = it }
    }
}

internal class FictionalFriendSync(
    private val context: android.app.Application,
    val access: VerifiedAccountAccess,
    private val fixtures: FictionalCatalog,
    private val shared: ConnectedFriendSync,
) : ConnectedInboxSource by shared, AutoCloseable by shared {
    fun refresh() = shared.refresh()
    fun setConsent(api: FriendEndpoint, peer: String, enabled: Boolean) = shared.setConsent(api, peer, enabled)
    override fun scanSettled() = fixtures.scanSettled()
    override fun matcher() = fixtures.scan?.let { AndroidGalleryMatcher(context, analyzePhoto = it) } ?: shared.matcher()
}

private class FictionalPayloadProfile(private val owner: String, private val fixtures: FictionalCatalog) : MatchableReferencePayloadProfile {
    override val wireModel = "synthetic-relay-v1"

    override fun localVersion() = fixtures.ownRevision(owner)
    override fun outbound(revision: String): ByteArray? = bytes(owner, revision)

    override fun validate(sender: String, revision: String, payload: ByteArray) {
        val expected = requireNotNull(bytes(sender, revision))
        try { require(payload.contentEquals(expected)) } finally { expected.fill(0) }
    }

    override fun decode(sender: String, revision: String, payload: ByteArray) =
        EnrollmentCodec.decode(LocalFaceReferenceActivity.accountOwner(sender), payload).embedding

    private fun bytes(uid: String, revision: String): ByteArray? =
        fixtures.reference(uid, revision)?.let {
            require(it.ownerId == LocalFaceReferenceActivity.accountOwner(uid) &&
                it.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION)
            EnrollmentCodec.encode(it)
        }
}
