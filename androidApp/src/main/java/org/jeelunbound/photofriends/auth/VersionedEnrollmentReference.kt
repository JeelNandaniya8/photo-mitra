package org.jeelunbound.photofriends.auth

import android.content.Context
import java.util.UUID
import java.util.Optional
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.core.ConnectedReferenceV1
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.storage.VersionedEnrollment

/** Provider-independent profile. The release build does not construct it. */
internal class VersionedEnrollmentReference(
    private val session: ConnectedSession,
    private val readApproved: () -> VersionedEnrollment?,
) : MatchableReferencePayloadProfile {
    constructor(context: Context, session: ConnectedSession) : this(session, {
        EncryptedEnrollmentStore(context).loadVersioned(LocalFaceReferenceActivity.accountOwner(session.uid))
    })

    override val wireModel = ConnectedReferenceV1.WIRE_MODEL

    private fun current() = readApproved()?.takeIf {
        it.enrollment.ownerId == LocalFaceReferenceActivity.accountOwner(session.uid) &&
            it.enrollment.modelVersion == ConnectedReferenceV1.EMBEDDING_MODEL
    }

    override fun localVersion(): String? =
        session.withCurrent { Optional.ofNullable(current()?.revision?.toString()) }?.orElse(null)

    override fun outbound(revision: String): ByteArray? = session.withCurrent {
        val payload = current()?.takeIf { it.revision.toString() == revision }
            ?.let { ConnectedReferenceV1.encode(it.enrollment.embedding) }
        Optional.ofNullable(payload)
    }?.orElse(null)

    override fun validate(sender: String, revision: String, payload: ByteArray) {
        decode(sender, revision, payload)
    }

    override fun decode(sender: String, revision: String, payload: ByteArray): FaceEmbedding {
        require(sender.matches(Regex("[A-Za-z0-9_-]{1,128}")) && UUID.fromString(revision).toString() == revision)
        return ConnectedReferenceV1.decode(payload)
    }
}
