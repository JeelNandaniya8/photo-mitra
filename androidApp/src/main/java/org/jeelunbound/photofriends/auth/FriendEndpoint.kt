package org.jeelunbound.photofriends.auth

import org.json.JSONObject

/** Authenticated, bounded friend and relay operations. Configuration is provided by the build. */
internal interface FriendEndpoint {
    val audience: String
    fun call(operation: String, body: JSONObject = JSONObject()): JSONObject
}

internal class FriendRequestFailure(val status: String) : Exception("Friend request failed") {
    val denied get() = status in setOf("PERMISSION_DENIED", "FAILED_PRECONDITION", "UNAUTHENTICATED", "NOT_FOUND")
}

/** An identity binding survives across calls, but becomes invalid when its sign-in session ends. */
internal interface ConnectedSession {
    val uid: String
    fun active(): Boolean
    fun <T : Any> withCurrent(action: () -> T): T?
    fun watch(onChange: () -> Unit): AutoCloseable
    fun endpoint(callback: (FriendEndpoint?) -> Unit)
}
