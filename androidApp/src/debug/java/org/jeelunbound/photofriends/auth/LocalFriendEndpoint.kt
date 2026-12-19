package org.jeelunbound.photofriends.auth

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/** The release build has no endpoint. ID tokens are used in memory and never logged or cached here. */
internal class LocalFriendEndpoint(private val token: String) : FriendEndpoint {
    override val audience = "demo-photo-mitra-auth"

    override fun call(operation: String, body: JSONObject): JSONObject {
        val url = requireNotNull(LocalAuth.friendEndpoint)
        val request = JSONObject().put("data", JSONObject().put("op", operation).put("body", body))
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6000
        connection.readTimeout = 18000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "application/json")
        connection.setRequestProperty("Authorization", "Bearer $token")
        try {
            connection.outputStream.use { it.write(request.toString().toByteArray(Charsets.UTF_8)) }
            val success = connection.responseCode in 200..299
            val input = if (success) connection.inputStream else connection.errorStream
            val bytes = ByteArrayOutputStream()
            input?.use { stream ->
                val chunk = ByteArray(2048)
                while (true) {
                    val count = stream.read(chunk)
                    if (count < 0) break
                    check(bytes.size() + count <= 48 * 1024)
                    bytes.write(chunk, 0, count)
                }
            }
            val response = JSONObject(bytes.toString(Charsets.UTF_8.name()))
            if (!success) throw FriendRequestFailure(response.optJSONObject("error")?.optString("status").orEmpty())
            return response.getJSONObject("result")
        } catch (_: java.io.IOException) {
            throw FriendRequestFailure("UNAVAILABLE")
        } finally { connection.disconnect() }
    }
}
