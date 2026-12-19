package org.jeelunbound.photofriends.finder

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.PowerManager
import android.os.StatFs
import android.provider.MediaStore
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.sharing.NativeShareSnapshots
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import java.util.UUID
import java.util.concurrent.CancellationException

internal class Person(val label: String, val face: FriendReference, val version: String)

/** Offline pairs are device-local. A signed-in account can only use its own enrollment.
 * Connected grants are limited to their original inbox and never extended to arbitrary albums. */
internal class FinderScope(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val gateway = FirebaseSignupGateway.get(app)
    private val access = gateway.verifiedAccess()
    private val offline = gateway.offlineGeneration()
    val uid = access?.userId
    private val owner = uid?.let(LocalFaceReferenceActivity::accountOwner) ?: LocalFaceReferenceActivity.LOCAL_OWNER
    private val store = PairedFriendStore(app)
    private val epoch = EncryptedEnrollmentStore.changeEpoch
    @Volatile private var changed = false
    private val pairing = PairedFriendStore.generation
    fun active(): Boolean = !changed && (uid != null || pairing == PairedFriendStore.generation) && epoch == EncryptedEnrollmentStore.changeEpoch &&
        (access?.let { gateway.isVerifiedAccount(it) } ?: (offline != null && offline == gateway.offlineGeneration()))
    fun people(): List<Person> = buildList {
        if (!active()) throw AccessLost()
        EncryptedEnrollmentStore(app).loadVersioned(owner)?.let {
            require(it.enrollment.ownerId == owner && it.enrollment.consent.version == LocalFaceReferenceActivity.CONSENT_VERSION)
            add(Person("Myself",FriendReference("self",it.enrollment.embedding),it.revision.toString()))
        }
        if (uid == null) store.friends().forEach { add(Person(it.name,it.reference,it.revision)) }
        if (!active()) throw AccessLost()
    }
    fun validate(selected: List<Person>) {
        if (!active()) throw AccessLost()
        val pairs = if (uid == null && selected.any { it.face.friendId !in setOf("self","guest") })
            store.revisions() else emptyMap()
        for (p in selected) {
            val valid = when (val id = p.face.friendId) {
                "guest" -> true
                "self" -> EncryptedEnrollmentStore(app).loadVersioned(owner)?.revision?.toString() == p.version
                else -> pairs[id] == p.version
            }
            if (!valid) throw AccessLost()
        }
    }
    override fun close() { changed = true }
}

internal class FinderHit(val file: FinderFile, val revision: PhotoRevision, val bytes: Int, val mime: String,
                         val people: Set<String>, val uncertain: Boolean) {
    fun <T> reviewed(guard: () -> Unit, use: (ByteArray) -> T): T {
        guard()
        if (!file.checksOnRead) file.validate()
        val data = file.read()
        try {
            guard()
            if (data.size != bytes || digest(data) != revision.revision) throw AccessLost()
            return use(data)
        } finally { data.fill(0) }
    }
}

internal enum class SearchState { RUNNING, PAUSED, CONTINUE, COOL, NETWORK, COMPLETE, PARTIAL }
internal class SearchUpdate(val state: SearchState, val scanned: Int, val skipped: Int, val duplicates: Int,
                            val hits: List<FinderHit>, val bytes: Long)

/** Called serially on the album worker. Each turn yields to previews and cancellation. */
internal class FinderSearch(
    private val source: FinderSource, private val control: SearchControl,
    private val refs: List<FriendReference>, private val authorized: () -> Boolean,
    private val pressure: () -> Boolean, private val analyze: (Bitmap) -> List<FaceEmbedding>,
    private val thumbnail: (String,Bitmap) -> Unit = { _,_ -> },
) : AutoCloseable {
    private val planner = PhotoMatchPlanner(FaceMatchingPolicy(.70,.08))
    private val ledger = ShareLedger("finder")
    private val seen = HashSet<String>()
    private val stream = source.entries()
    private var retry: FinderFile? = null
    @Volatile var paused = false
    private var count = 0
    private var window = 0
    private var missed = 0
    private var duplicates = 0
    private var bytesRead = 0L
    private var associations = 0
    init { require(refs.isNotEmpty() && refs.size <= 128) }
    private fun guard() {
        control.check()
        if (!authorized()) throw AccessLost()
    }
    fun step(): SearchUpdate {
        val added = mutableListOf<FinderHit>()
        fun update(state: SearchState) = SearchUpdate(state,count,missed,duplicates,added,bytesRead)
        val start = android.os.SystemClock.elapsedRealtime()
        try {
            guard()
            if (pressure()) return update(SearchState.COOL)
            repeat(24) {
                guard()
                if (paused) return update(SearchState.PAUSED)
                if (retry == null && !stream.hasNext()) {
                    source.endListing()
                    return update(if (missed == 0) SearchState.COMPLETE else SearchState.PARTIAL)
                }
                if (count >= MAX_ITEMS) throw Incomplete()
                val file = retry ?: stream.next()
                if (file === NETWORK_PAGE) return update(SearchState.NETWORK)
                try {
                    if (file == null || (file.sizeHint ?: 0L) > MAX_FILE) missed++
                    else {
                        guard()
                        val bytes = file.read()
                        try {
                            guard()
                            bytesRead += bytes.size
                            val hash = digest(bytes)
                            if (hash in seen) duplicates++ else {
                                val photo = decodePhoto(bytes)
                                try {
                                    require(minOf(photo.bitmap.width,photo.bitmap.height) >= 64)
                                    val revision = PhotoRevision("item-$count",hash)
                                    guard()
                                    val faces = analyze(photo.bitmap)
                                    val result = try {
                                        planner.plan("finder", listOf(DetectedPhoto(revision,faces)),refs,ledger)
                                    } finally { faces.forEach { it.clearTransient() } }
                                    guard()
                                    val ids = result.pendingByFriend.keys + result.reviewByFriend.keys
                                    if (ids.isNotEmpty()) {
                                        associations += ids.size
                                        if (associations > 250_000) throw Incomplete()
                                        thumbnail(hash,photo.bitmap)
                                        added.add(FinderHit(file,revision,bytes.size,photo.type,ids,result.reviewRequired.isNotEmpty()))
                                    }
                                    seen.add(hash)
                                } finally { photo.bitmap.recycle() }
                            }
                        } finally { bytes.fill(0) }
                    }
                } catch (e: Incomplete) { throw e }
                  catch (_: WaitForNetwork) { retry = file; return update(SearchState.NETWORK) }
                  catch (e: CancellationException) { throw e }
                  catch (_: SecurityException) { throw AccessLost() }
                  catch (e: AccessLost) { throw e }
                  catch (_: Exception) { missed++ }
                retry = null
                count++
                if (++window == 5000) { window = 0; return update(SearchState.CONTINUE) }
                if (added.isNotEmpty() || android.os.SystemClock.elapsedRealtime()-start > 180) return update(SearchState.RUNNING)
            }
            return update(SearchState.RUNNING)
        } catch (e: AccessLost) { throw e }
          catch (e: CancellationException) { throw e }
          catch (_: SecurityException) { throw AccessLost() }
          catch (_: Exception) { close(); missed++; return update(SearchState.PARTIAL) }
    }
    override fun close() { runCatching { source.close() }; retry = null; seen.clear() }
}

internal fun underPressure(context: Context): Boolean {
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
    return memory.lowMemory || context.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE
}

internal object FinderExport {
    fun stage(context: Context, hits: List<FinderHit>, uid: String?, portrait: android.net.Uri? = null, guard: () -> Unit): NativeShareSnapshots.Batch {
        val app = context.applicationContext
        val gateway = FirebaseSignupGateway.get(app)
        val account = uid?.let { gateway.verifiedAccess(it) }
        val offline = gateway.offlineGeneration()
        val references = EncryptedEnrollmentStore.changeEpoch
        val friends = PairedFriendStore.generation
        val grants = (hits.mapNotNull { it.file.permission as? android.net.Uri } + listOfNotNull(portrait)).distinct()
        val remote = hits.mapNotNull { it.file.drivePermit }.distinct()
        val grantCheck = Documents(app,SearchControl())
        val readable = {
            val valid = if (uid == null) offline!=null && gateway.offlineGeneration()==offline &&
                friends==PairedFriendStore.generation else account!=null && gateway.isVerifiedAccount(account)
            valid && references==EncryptedEnrollmentStore.changeEpoch && remote.all { it.valid() } &&
                grants.all { runCatching { grantCheck.requireGrant(it) }.isSuccess }
        }
        return NativeShareSnapshots.stageReviewed(context,hits.map { it.revision },hits.sumOf { it.bytes.toLong() },uid,{
            hits.forEach { it.file.validate() }
            guard()
        },readable) { index, output ->
            val hit = hits[index]
            hit.reviewed(guard) { output.write(it) }
            hit.mime
        }
    }
    fun hasRoom(available: Long, bytes: Long) = bytes > 0 && available - 32L*1024*1024 > bytes
    fun canSave(bytes: Long) = runCatching {
        hasRoom(StatFs(android.os.Environment.getExternalStorageDirectory().path).availableBytes,bytes)
    }.getOrDefault(false)
    fun save(context: Context, hit: FinderHit, guard: () -> Unit): android.net.Uri = hit.reviewed(guard) { data ->
        check(canSave(data.size.toLong()))
        val resolver = context.contentResolver
        val ext = requireNotNull(android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(hit.mime))
        val row = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME,"PhotoMitra-${UUID.randomUUID()}.$ext")
            put(MediaStore.Images.Media.MIME_TYPE,hit.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH,"Pictures/Photo Mitra")
            put(MediaStore.Images.Media.IS_PENDING,1)
        }
        guard()
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),row))
        var published = false
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(data) }
            hit.file.validate()
            guard()
            row.clear()
            row.put(MediaStore.Images.Media.IS_PENDING,0)
            check(resolver.update(uri,row,null,null)==1)
            published = true
            uri
        } finally { if (!published) runCatching { resolver.delete(uri,null,null) } }
    }
}
