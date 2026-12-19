package org.jeelunbound.photofriends

import android.content.Context
import android.content.SharedPreferences
import org.jeelunbound.photofriends.auth.LocalFriendEndpoint
import org.json.JSONObject

internal fun interface ContactDiscovery {
    fun suggestions(endpoint: LocalFriendEndpoint, stillAllowed: () -> Boolean): List<JSONObject>
}

internal fun contactDemoPreferences(context: Context): SharedPreferences =
    context.getSharedPreferences("contact-demo-choices", Context.MODE_PRIVATE)

internal fun clearContactDemoChoices(context: Context, uid: String): Boolean =
    contactDemoPreferences(context).edit().remove("enabled/$uid").remove("hidden/$uid").commit()
