package org.jeelunbound.photofriends.auth

import com.google.firebase.FirebaseApp
import java.util.concurrent.Executor

/** Debug and emulator builds never install a production App Check provider. */
internal object ApprovedFriendAccess {
    fun install(app: FirebaseApp): Unit = error("Approved App Check is release-only")
    fun token(app: FirebaseApp, executor: Executor, callback: (String?) -> Unit) = callback(null)
    fun session(gateway: FirebaseSignupGateway, access: VerifiedAccountAccess, token: ((String?) -> Unit) -> Unit): ConnectedSession? = null
    fun deletionEndpoint(idToken: String, check: String, active: () -> Boolean): FriendEndpoint? = null
}
