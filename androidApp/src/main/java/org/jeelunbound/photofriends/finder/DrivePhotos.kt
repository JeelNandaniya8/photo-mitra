package org.jeelunbound.photofriends.finder

import android.net.Uri
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.random.Random

private val opaqueId = Regex("[a-zA-Z0-9_-]{1,200}")
internal fun validId(value: String) = value.also { require(opaqueId.matches(it)) }
private const val DIRECTORY = "application/vnd.google-apps.folder"

internal class DriveFolder(val id: String, val key: String?) {
    // Rebuild the destination from allowlisted parts. Never forward account hints or tracking data.
    fun externalUri(): Uri = Uri.Builder().scheme("https").authority("drive.google.com")
        .appendPath("drive").appendPath("folders").appendPath(validId(id))
        .apply { key?.let { appendQueryParameter("resourcekey",validId(it)) } }
        .build()

    companion object {
        fun parse(value: String): DriveFolder {
            require(value.length <= 1024 && value.all { it.code in 33..126 })
            val url = java.net.URI(value)
            require(url.scheme == "https" && url.rawAuthority == "drive.google.com" && url.fragment == null)
            val match = requireNotNull(Regex("/drive/(?:u/[0-9]+/)?folders/([a-zA-Z0-9_-]+)/?").matchEntire(url.rawPath))
            var key: String? = null
            url.rawQuery?.split('&')?.forEach {
                when (it.substringBefore('=')) {
                    "resourcekey" -> { require(key == null); key = validId(it.substringAfter('=',"")) }
                    "usp" -> validId(it.substringAfter('=',""))
                    else -> error("Not a folder link")
                }
            }
            return DriveFolder(validId(match.groupValues[1]), key)
        }
    }
}

internal class DriveReply(val code: Int, val body: ByteArray, val reuseUntil: Long = 0L)

// No implicit freshness, shared cache or storage. Only an explicit private lifetime
// permits brief RAM reuse. A fresh metadata check is still mandatory on every hit.
internal fun reuseDeadline(cacheControl: String?, age: String?, start: Long): Long {
    val directives = cacheControl?.lowercase()?.split(',')?.map { it.trim() } ?: return 0
    if ("private" !in directives || directives.any { it != "private" && !it.startsWith("max-age=") }) return 0
    val seconds = directives.singleOrNull { it.startsWith("max-age=") }
        ?.substringAfter('=')?.toIntOrNull() ?: return 0
    val elapsed = if (age == null) 0 else age.toIntOrNull() ?: return 0
    if (elapsed < 0 || seconds <= elapsed) return 0
    return start + minOf(30,seconds-elapsed)*1000L
}
internal fun interface DriveTransport {
    fun get(path: String, query: Map<String,String>, keyHeader: String?): DriveReply
}

/** Inject only a Drive-specific, user-approved grant. No Firebase account/token fallback. */
internal class GoogleDriveHttp(
    private val publicApiKey: String?,
    private val accessToken: (() -> String?)?,
    private val control: SearchControl,
    private val networkAllowed: () -> Boolean,
) : DriveTransport {
    init { require((publicApiKey == null) != (accessToken == null)) }
    override fun get(path: String, query: Map<String,String>, keyHeader: String?): DriveReply {
        require(path.isEmpty() || opaqueId.matches(path))
        val url = Uri.parse("https://www.googleapis.com/drive/v3/files").buildUpon()
        if (path.isNotEmpty()) url.appendPath(path)
        query.forEach { (name,value) -> url.appendQueryParameter(name,value) }
        val http = URL(url.build().toString()).openConnection() as HttpsURLConnection
        fun guard() {
            control.check()
            if (!networkAllowed()) throw WaitForNetwork()
        }
        guard()
        control.interrupt = { http.disconnect() }
        try {
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.connectTimeout = 10000
            http.readTimeout = 15000
            http.setRequestProperty("Cache-Control","no-cache")
            if (publicApiKey != null) http.setRequestProperty("X-Goog-Api-Key",publicApiKey)
            else {
                val token = accessToken?.invoke()?.takeIf { it.isNotBlank() } ?: throw AccessLost()
                http.setRequestProperty("Authorization","Bearer $token")
            }
            if (keyHeader != null) http.setRequestProperty("X-Goog-Drive-Resource-Keys",keyHeader)
            val started = android.os.SystemClock.elapsedRealtime()
            val status = http.responseCode
            val stream = if (status == 200) http.inputStream else http.errorStream
            val limit = if (status != 200) 65536 else if (query["alt"] == "media") MAX_FILE else 512*1024
            val policy = http.headerFields.filterKeys { it.equals("Cache-Control",true) }.values.flatten().joinToString(",")
            val deadline = reuseDeadline(policy,http.getHeaderField("Age"),started)
            return DriveReply(status, stream?.use { bounded(it,control,limit,::guard) } ?: byteArrayOf(),deadline)
        } finally {
            http.disconnect()
            control.interrupt = null
        }
    }
}

/** Only expiry and a local revocation bit can be captured by the temporary share provider. */
internal class DriveReadPermit(private val until: Long) {
    @Volatile private var revoked = false
    fun valid() = !revoked && android.os.SystemClock.elapsedRealtime() < until
    fun revoke() { revoked = true }
}

// A transient page failure must suspend the same iterator, preserving its parent and page token.
internal val NETWORK_PAGE = FinderFile(null,{ throw WaitForNetwork() }) { throw WaitForNetwork() }

internal class DrivePhotos private constructor(
    private val root: DriveFolder?,
    private val picks: List<String>?,
    val permit: DriveReadPermit,
    private val end: () -> Unit,
    private val api: DriveTransport,
    private val control: SearchControl,
    private val delay: (Long) -> Unit,
) : FinderSource {
    constructor(root: DriveFolder, api: DriveTransport, control: SearchControl,
                delay: (Long) -> Unit = backoff(control)) : this(root,null,DriveReadPermit(Long.MAX_VALUE),{},api,control,delay)

    companion object {
        fun picked(ids: List<String>, api: DriveTransport, control: SearchControl, ttl: Long, end: () -> Unit): DrivePhotos {
            require(ids.size in 1..1000)
            val permit = DriveReadPermit(android.os.SystemClock.elapsedRealtime()+ttl)
            return DrivePhotos(null,ids.map(::validId).distinct(),permit,end,api,control,backoff(control))
        }
        private fun backoff(control: SearchControl): (Long) -> Unit = { ms ->
            var remaining = ms
            while (remaining > 0) {
                control.check()
                Thread.sleep(minOf(remaining,100L))
                remaining -= 100
            }
        }
    }
    override val total get() = picks?.size
    private class Cached(val id: String, val version: String, val bytes: ByteArray, val until: Long)
    private var recent: Cached? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val expire = Runnable { clearBytes() }
    @Synchronized fun clearBytes() {
        main.removeCallbacks(expire)
        recent?.bytes?.fill(0)
        recent = null
    }
    @Synchronized private fun cached(node: Node): ByteArray? {
        val entry = recent ?: return null
        if (entry.until <= android.os.SystemClock.elapsedRealtime()) { clearBytes(); return null }
        return if (entry.id == node.id && entry.version == node.version) entry.bytes.clone() else null
    }
    @Synchronized private fun remember(node: Node, bytes: ByteArray, until: Long) {
        clearBytes()
        val remaining = until - android.os.SystemClock.elapsedRealtime()
        if (!control.cancelled && remaining in 1..30000 && bytes.size <= 8*1024*1024) {
            recent = Cached(node.id,node.version,bytes.clone(),until)
            main.postDelayed(expire,remaining)
        }
    }
    override fun endListing() {}
    fun invalidate() {
        permit.revoke()
        clearBytes()
    }
    override fun close() { invalidate(); end() }
    private var deadline = 0L
    override val remote = true
    @Volatile private var listed = 0L
    override val knownBytes get() = listed
    private class Node(val id: String, val key: String?, val parent: Node?, val version: String) {
        fun header() = key?.let { "$id/$it" }
    }
    private fun request(node: Node, list: Boolean = false, params: Map<String,String>): ByteArray {
        repeat(4) { attempt ->
            control.check()
            if (!permit.valid()) { close(); throw AccessLost() }
            val response = try {
                api.get(if (list) "" else node.id,params + ("supportsAllDrives" to "true"),node.header())
            } catch (_: IOException) { DriveReply(503,byteArrayOf()) }
            if (response.code == 200) {
                if (params["alt"] == "media") deadline = response.reuseUntil
                return response.body
            }
            val limited = response.code == 403 && response.body.decodeToString().contains("rateLimitExceeded",true)
            response.body.fill(0)
            if (!limited && response.code != 429 && response.code !in 500..599) { close(); throw AccessLost() }
            if (attempt == 3) throw WaitForNetwork()
            delay((1000L shl attempt) + Random.nextLong(1000))
        }
        throw WaitForNetwork()
    }
    private val fields = "id,parents,trashed,mimeType,version,size,resourceKey,driveId,capabilities(canDownload)"
    private fun metadata(node: Node): JSONObject {
        val row = JSONObject(request(node,params=mapOf("fields" to fields)).decodeToString())
        if (row.getString("id") != node.id || row.getBoolean("trashed") ||
            (node.parent != null && row.optJSONArray("parents")?.optString(0) != node.parent.id)) throw AccessLost()
        return row
    }
    private fun checkFile(node: Node, size: Long) {
        try { validateFile(node,size) }
        catch (e: AccessLost) { invalidate(); throw e }
        catch (e: Exception) { clearBytes(); throw e }
    }
    private fun validateFile(node: Node, size: Long) {
        var parent = node.parent
        while (parent != null) {
            if (metadata(parent).getString("mimeType") != DIRECTORY) throw AccessLost()
            parent = parent.parent
        }
        val row = metadata(node)
        if (row.getString("version") != node.version || !row.getString("mimeType").startsWith("image/") ||
            row.optJSONObject("capabilities")?.optBoolean("canDownload") != true ||
            row.optLong("size",-1) != size) throw AccessLost()
    }
    private suspend fun SequenceScope<FinderFile?>.page(block: () -> JSONObject): JSONObject {
        while (true) {
            try { return block() } catch (_: WaitForNetwork) { yield(NETWORK_PAGE) }
        }
    }
    private fun photo(node: Node, size: Long) = FinderFile(size,{ checkFile(node,size) }, checksOnRead = true, drivePermit = permit) {
        checkFile(node,size)
        cached(node) ?: run {
            val bytes = request(node,params=mapOf("alt" to "media"))
            try {
                if (bytes.size.toLong() != size) throw AccessLost()
                checkFile(node,size)
                remember(node,bytes,deadline)
                bytes
            } catch (e: Exception) { bytes.fill(0); throw e }
        }
    }
    override fun entries() = sequence<FinderFile?> {
        if (picks != null) {
            for (id in picks) {
                val row = page { metadata(Node(id,null,null,"")) }
                val size = row.optLong("size",-1)
                val version = row.optString("version")
                if (size !in 1L..MAX_FILE.toLong() || version.isBlank() ||
                    !row.getString("mimeType").startsWith("image/") ||
                    row.optJSONObject("capabilities")?.optBoolean("canDownload") != true) {
                    yield(null)
                    continue
                }
                listed += size
                yield(photo(Node(id,row.optString("resourceKey").takeIf(String::isNotEmpty)?.let(::validId),
                    null,version),size))
            }
            return@sequence
        }
        val root = requireNotNull(root)
        val queue = ArrayDeque<Pair<Node,Int>>()
        val seen = HashSet<String>()
        queue.add(Node(validId(root.id),root.key?.let(::validId),null,"") to 0)
        seen.add(root.id)
        var pages = 0
        while (queue.isNotEmpty()) {
            val (parent,depth) = queue.removeFirst()
            val folder = page { metadata(parent) }
            if (folder.getString("mimeType") != DIRECTORY) throw AccessLost()
            val query = mutableMapOf("q" to "'${parent.id}' in parents and trashed = false",
                "pageSize" to "100", "includeItemsFromAllDrives" to "true",
                "fields" to "nextPageToken,incompleteSearch,files($fields)")
            if (folder.has("driveId")) {
                query["corpora"] = "drive"
                query["driveId"] = validId(folder.getString("driveId"))
            }
            val tokens = mutableSetOf<String>()
            do {
                if (++pages > MAX_ITEMS || tokens.size > 4096) throw Incomplete()
                val page = page { JSONObject(request(parent,true,query).decodeToString()) }
                if (page.optBoolean("incompleteSearch")) throw Incomplete()
                val files = page.getJSONArray("files")
                if (files.length()>100) throw Incomplete()
                for (i in 0 until files.length()) {
                    control.check()
                    val row = files.getJSONObject(i)
                    val id = validId(row.getString("id"))
                    if (!seen.add(id)) continue
                    if (seen.size > MAX_ITEMS || queue.size >= 4096 || depth > 32) throw Incomplete()
                    if (row.optJSONArray("parents")?.optString(0) != parent.id || row.optBoolean("trashed",true)) {
                        yield(null); continue
                    }
                    val node = Node(id,row.optString("resourceKey").takeIf { it.isNotEmpty() }?.let(::validId),
                        parent,row.optString("version"))
                    val mime = row.getString("mimeType")
                    val size = row.optLong("size",-1)
                    when {
                        mime == DIRECTORY -> queue.add(node to depth+1)
                        !mime.startsWith("image/") || node.version.isEmpty() || size !in 1L..MAX_FILE.toLong() ||
                            row.optJSONObject("capabilities")?.optBoolean("canDownload") != true -> yield(null)
                        else -> {
                            listed += size
                            yield(photo(node,size))
                        }
                    }
                }
                val next = page.optString("nextPageToken")
                if (next.isEmpty()) break
                if (next.length > 2048 || !tokens.add(next)) throw Incomplete()
                query["pageToken"] = next
            } while (true)
        }
    }.iterator()
}

/** No live key, Google account access or token broker in any variant. */
internal object DriveAccess {
    class Grant(val apiKey: String?, val token: (() -> String?)?)
    private val approvedGrant: ((DriveFolder) -> Grant?)? = null
    val folderEnabled get() = approvedGrant != null
    fun transport(context: android.content.Context, folder: DriveFolder, wifiOnly: Boolean,
                  control: SearchControl): DriveTransport? {
        val grant = approvedGrant?.invoke(folder) ?: return null
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
        return GoogleDriveHttp(grant.apiKey,grant.token,control) {
            val caps = manager.getNetworkCapabilities(manager.activeNetwork)
            caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (!wifiOnly || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
        }
    }
}
