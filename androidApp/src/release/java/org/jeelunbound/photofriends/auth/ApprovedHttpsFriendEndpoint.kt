package org.jeelunbound.photofriends.auth

import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import java.util.concurrent.Executor
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.jeelunbound.photofriends.BuildConfig
import org.json.JSONObject

internal object ApprovedFriendAccess {
    fun install(app: FirebaseApp) {
        FirebaseAppCheck.getInstance(app).installAppCheckProviderFactory(PlayIntegrityAppCheckProviderFactory.getInstance())
    }

    fun token(app: FirebaseApp, executor: Executor, callback: (String?) -> Unit) {
        FirebaseAppCheck.getInstance(app).getAppCheckToken(false).addOnCompleteListener(executor) { result ->
            callback(if (result.isSuccessful) result.result.token else null)
        }
    }

    fun session(gateway: FirebaseSignupGateway, access: VerifiedAccountAccess, token: ((String?) -> Unit) -> Unit): ConnectedSession =
        ApprovedHttpsFriendSession(gateway, access, token)

    fun deletionEndpoint(idToken: String, check: String, active: () -> Boolean): FriendEndpoint? {
        val project = BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID
        val url = ApprovedFriendTarget.url(project, BuildConfig.PHOTO_MITRA_ENVIRONMENT) ?: return null
        if (!ApprovedFriendTarget.token(idToken) || !ApprovedFriendTarget.token(check)) return null
        return ApprovedHttpsFriendEndpoint(project, url, idToken, check, active)
    }
}

/** Release metadata only. App Check must be supplied by the approved Android composition. */
internal class ApprovedHttpsFriendSession(
    private val gateway: FirebaseSignupGateway,
    private val access: VerifiedAccountAccess,
    private val appCheckToken: ((String?) -> Unit) -> Unit,
) : ConnectedSession {
    override val uid: String = access.userId
    override fun active() = gateway.isVerifiedAccount(access)
    override fun <T : Any> withCurrent(action: () -> T): T? = gateway.withVerifiedAccount(access, action)
    override fun watch(onChange: () -> Unit): AutoCloseable = gateway.watchSession(onChange)

    override fun endpoint(callback: (FriendEndpoint?) -> Unit) {
        if (!active() || !BuildConfig.PHOTO_MITRA_LIVE_AUTH_ENABLED) { callback(null); return }
        val project = BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID
        val url = ApprovedFriendTarget.url(project, BuildConfig.PHOTO_MITRA_ENVIRONMENT)
        if (url == null) { callback(null); return }
        appCheckToken { check ->
            if (check == null || !ApprovedFriendTarget.token(check) || !active()) {
                callback(null)
            } else gateway.getApprovedFriendToken(access) { token ->
                callback(token?.takeIf { active() && ApprovedFriendTarget.token(it) }
                    ?.let { ApprovedHttpsFriendEndpoint(project, url, it, check, ::active) })
            }
        }
    }
}

private class ApprovedHttpsFriendEndpoint(
    override val audience: String,
    private val url: URL,
    private val idToken: String,
    private val appCheckToken: String,
    private val active: () -> Boolean,
) : FriendEndpoint {
    override fun call(operation: String, body: JSONObject): JSONObject {
        if (!active()) throw FriendRequestFailure("UNAUTHENTICATED")
        if (!ApprovedFriendTarget.allows(operation)) throw FriendRequestFailure("PERMISSION_DENIED")
        val call = JSONObject().put("op", operation).put("body", body)
        require(call.toString().toByteArray(Charsets.UTF_8).size <= 4096)
        val bytes = JSONObject().put("data", call).toString().toByteArray(Charsets.UTF_8)
        val connection = url.openConnection() as HttpsURLConnection
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6_000
        connection.readTimeout = 18_000
        connection.doOutput = true
        connection.setFixedLengthStreamingMode(bytes.size)
        connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        connection.setRequestProperty("Authorization", "Bearer $idToken")
        connection.setRequestProperty("X-Firebase-AppCheck", appCheckToken)
        try {
            connection.outputStream.use { it.write(bytes) }
            val success = connection.responseCode in 200..299
            val input = if (success) connection.inputStream else connection.errorStream
            val responseBytes = ByteArrayOutputStream()
            input?.use { stream ->
                val chunk = ByteArray(2048)
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    if (responseBytes.size() + count > 48 * 1024) throw FriendRequestFailure("UNAVAILABLE")
                    responseBytes.write(chunk, 0, count)
                }
            }
            if (!active()) throw FriendRequestFailure("UNAUTHENTICATED")
            val response = JSONObject(responseBytes.toString(Charsets.UTF_8.name()))
            if (!success) {
                val status = response.optJSONObject("error")?.optString("status").orEmpty()
                throw FriendRequestFailure(status.takeIf { it in knownErrors } ?: "UNAVAILABLE")
            }
            return response.getJSONObject("result")
        } catch (_: IOException) {
            throw FriendRequestFailure("UNAVAILABLE")
        } catch (_: org.json.JSONException) {
            throw FriendRequestFailure("UNAVAILABLE")
        } finally { connection.disconnect() }
    }

    private companion object {
        val knownErrors = setOf("PERMISSION_DENIED", "FAILED_PRECONDITION", "UNAUTHENTICATED", "NOT_FOUND",
            "ALREADY_EXISTS", "RESOURCE_EXHAUSTED", "INVALID_ARGUMENT", "UNAVAILABLE")
    }
}
