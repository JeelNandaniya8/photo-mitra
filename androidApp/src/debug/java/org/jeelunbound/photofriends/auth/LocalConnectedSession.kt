package org.jeelunbound.photofriends.auth

internal class LocalConnectedSession(
    private val gateway: FirebaseSignupGateway,
    private val access: VerifiedAccountAccess,
    private val adapt: (FriendEndpoint) -> FriendEndpoint = { it },
) : ConnectedSession {
    override val uid get() = access.userId
    override fun active() = gateway.isVerifiedAccount(access)
    override fun <T : Any> withCurrent(action: () -> T): T? = gateway.withVerifiedAccount(access, action)
    override fun watch(onChange: () -> Unit) = gateway.watchSession(onChange)
    override fun endpoint(callback: (FriendEndpoint?) -> Unit) =
        gateway.getFriendToken(access) { token -> callback(token?.let { adapt(LocalFriendEndpoint(it)) }) }
}
