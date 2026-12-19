package org.jeelunbound.photofriends.auth

import org.json.JSONObject

internal class LocalFriendEndpoint(token: String) : FriendEndpoint {
    override val audience: String get() = error("Connected provider unavailable")

    override fun call(operation: String, body: JSONObject): JSONObject =
        throw FriendRequestFailure("UNAVAILABLE")
}
