package org.jeelunbound.photofriends.auth

import android.content.Context

@Suppress("FunctionName")
internal fun SyntheticReferenceRelay(
    context: Context,
    gateway: FirebaseSignupGateway,
    access: VerifiedAccountAccess,
    endpoint: FriendEndpoint,
    epoch: Long,
    clock: () -> RelayClock = { RelayClock.read(context) },
): ReferenceRelay {
    val fixture = object : ReferencePayloadProfile {
        override val wireModel = "synthetic-relay-v1"
        override fun localVersion(): String? = null
        override fun outbound(revision: String) = "Photo Mitra synthetic relay fixture v1".toByteArray()
        override fun validate(sender: String, revision: String, payload: ByteArray) {
            require(outbound(revision).contentEquals(payload))
        }
    }
    return ReferenceRelay(context, LocalConnectedSession(gateway, access), endpoint, epoch, fixture, clock)
}
