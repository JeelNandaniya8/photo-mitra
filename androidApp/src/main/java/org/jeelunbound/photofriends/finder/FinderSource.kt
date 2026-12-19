package org.jeelunbound.photofriends.finder

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract as Docs
import java.io.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.ZipInputStream

internal const val MAX_FILE = 24 * 1024 * 1024
internal const val MAX_ITEMS = 100_000
internal class AccessLost : Exception()
internal class Incomplete : Exception()
internal class WaitForNetwork : Exception()

/** One owner and one sequential reader. No persisted document grants, paths or image copies. */
internal class SearchControl {
    val signal = CancellationSignal()
    @Volatile var cancelled = false
    @Volatile var interrupt: (() -> Unit)? = null
    fun check() { if (cancelled || Thread.currentThread().isInterrupted) throw CancellationException() }
    fun cancel() {
        if (cancelled) return
        cancelled = true
        val pending = interrupt
        Thread { signal.cancel(); runCatching { pending?.invoke() } }.start()
    }
}

internal class FinderFile(
    val sizeHint: Long?,
    val validate: () -> Unit,
    val permission: Any = Any(),
    val checksOnRead: Boolean = false,
    val drivePermit: DriveReadPermit? = null,
    val read: () -> ByteArray,
)
internal interface FinderSource : AutoCloseable {
    val total: Int? get() = null
    val remote: Boolean get() = false
    val knownBytes: Long? get() = null
    fun entries(): Iterator<FinderFile?>
    fun endListing() = close()
    override fun close() {}
}

internal fun digest(bytes: ByteArray): String = android.util.Base64.encodeToString(
    MessageDigest.getInstance("SHA-256").digest(bytes), android.util.Base64.NO_WRAP)

internal fun bounded(input: InputStream, control: SearchControl, max: Int = MAX_FILE, consume: () -> Unit = {}): ByteArray {
    val out = object : ByteArrayOutputStream() { fun clear() = buf.fill(0) }
    val buffer = ByteArray(32768)
    try {
        while (true) {
            control.check()
            consume()
            val count = input.read(buffer)
            if (count == -1) return out.toByteArray()
            require(count > 0 && count <= max - out.size())
            out.write(buffer, 0, count)
        }
    } finally { buffer.fill(0); out.clear() }
}

internal class Decoded(val bitmap: Bitmap, val type: String)
internal fun decodePhoto(bytes: ByteArray, edge: Int = 1280): Decoded {
    var type = ""
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val (w,h) = info.size.width to info.size.height
        type = info.mimeType
        require(type in setOf("image/jpeg","image/png","image/webp","image/heif","image/heic","image/avif") && !info.isAnimated)
        require(w in 1..32768 && h in 1..32768 && w.toLong()*h <= 100_000_000)
        val scale = minOf(1.0, edge.toDouble()/maxOf(w,h))
        decoder.setTargetSize(maxOf(1,(w*scale).toInt()), maxOf(1,(h*scale).toInt()))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setOnPartialImageListener { false }
    }
    return Decoded(bitmap,type)
}

internal class Documents(private val context: Context, val control: SearchControl) {
    private val resolver = context.contentResolver
    fun requireGrant(uri: Uri) {
        require(uri.scheme == "content" && !uri.authority.isNullOrEmpty() &&
            uri.authority != context.packageName + ".share-snapshots")
        if (context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            throw AccessLost()
    }
    fun open(uri: Uri, grant: Uri = uri): InputStream {
        control.check()
        requireGrant(grant)
        val fd = resolver.openAssetFileDescriptor(uri,"r",control.signal) ?: throw IOException()
        return try { fd.createInputStream() } catch (e: Exception) { fd.close(); throw e }
    }
    fun file(uri: Uri, grant: Uri = uri, size: Long? = null) =
        FinderFile(size, { requireGrant(grant) }, grant) {
            open(uri,grant).use { stream ->
                control.interrupt = { stream.close() }
                try {
                    val data = bounded(stream,control)
                    try { requireGrant(grant); data }
                    catch (e: Exception) { data.fill(0); throw e }
                } finally { control.interrupt = null }
            }
        }
    fun photos(uris: List<Uri>): FinderSource = object : FinderSource {
        private val list = uris.distinct().also { require(it.size in 1..MAX_ITEMS) }
        override val total = list.size
        override fun entries() = list.asSequence().map { file(it) }.iterator()
    }

    fun folder(tree: Uri): FinderSource = object : FinderSource {
        private var cursor: android.database.Cursor? = null
        override fun close() { cursor?.close(); cursor = null }
        override fun entries() = sequence<FinderFile?> {
            val waiting = ArrayDeque<String>()
            val visited = HashSet<String>()
            waiting.add(Docs.getTreeDocumentId(tree))
            val columns = arrayOf(Docs.Document.COLUMN_DOCUMENT_ID,Docs.Document.COLUMN_MIME_TYPE,Docs.Document.COLUMN_SIZE)
            var rows = 0
            while (waiting.isNotEmpty()) {
                control.check()
                requireGrant(tree)
                val parent = waiting.removeFirst()
                if (!visited.add(parent)) continue
                val children = Docs.buildChildDocumentsUriUsingTree(tree,parent)
                val c = try { resolver.query(children,columns,null,null,null,control.signal) }
                    catch (e: SecurityException) { throw AccessLost() }
                    catch (_: Exception) { null }
                if (c == null) { yield(null); continue }
                cursor = c
                try {
                    while (c.moveToNext()) {
                        control.check()
                        requireGrant(tree)
                        if (++rows > MAX_ITEMS || c.getString(0).length > 1024) throw Incomplete()
                        val id = c.getString(0)
                        if (c.getString(1) == Docs.Document.MIME_TYPE_DIR) {
                            if (waiting.size >= 4096) throw Incomplete()
                            waiting.add(id)
                        } else {
                            yield(file(Docs.buildDocumentUriUsingTree(tree,id),tree,if (c.isNull(2)) null else c.getLong(2)))
                        }
                    }
                    if (c.extras.getBoolean(Docs.EXTRA_LOADING) || c.extras.containsKey(Docs.EXTRA_ERROR)) throw Incomplete()
                } finally { close() }
            }
        }.iterator()
    }
}

/** Sequential ZIP reader. Names are never paths. No extraction, link resolution or nested archive expansion. */
internal class ZipPhotos(private val open: () -> InputStream, private val control: SearchControl,
                         private val grant: Uri? = null, private val validateGrant: (() -> Unit)? = null) : FinderSource {
    private var reader: Reader? = null
    // ZipInputStream alone can treat a truncated last record as a successful end.
    // Keep just the maximum ZIP end record and comment, including any decoder read-ahead.
    private inner class Tail(input: InputStream) : FilterInputStream(input) {
        private val ring = ByteArray(65557)
        private var pos = 0
        private var size = 0L
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one,0,1)<0) -1 else one[0].toInt() and 255
        }
        override fun read(b: ByteArray, offset: Int, length: Int): Int {
            control.check()
            val n = super.read(b,offset,length)
            if (n<=0) return n
            var i = 0
            while (i<n) {
                val part = minOf(n-i,ring.size-pos)
                b.copyInto(ring,pos,offset+i,offset+i+part)
                pos = (pos+part)%ring.size
                i += part
            }
            size += n
            return n
        }
        fun finish(count: Int) {
            val scratch = ByteArray(8192)
            val start = size
            while (read(scratch,0,scratch.size)>0) if (size-start>32L*1024*1024) throw Incomplete()
            fun byte(back: Int) = ring[(pos+ring.size-back)%ring.size].toInt() and 255
            fun short(back: Int) = byte(back) + 256*byte(back-1)
            for (i in 22..minOf(size,ring.size.toLong()).toInt()) {
                if (short(i)==0x4b50 && short(i-2)==0x0605 && short(i-20)==i-22 &&
                    short(i-4)==0 && short(i-6)==0 && short(i-8)==count && short(i-10)==count) return
            }
            throw Incomplete()
        }
        override fun close() { ring.fill(0); super.close() }
    }
    private inner class Reader : Closeable {
        val tail = Tail(BufferedInputStream(open()))
        val zip = ZipInputStream(tail)
        var number = 0
        var expanded = 0L
        fun next(): Pair<String,ByteArray>? {
            control.interrupt = { tail.close() }
            try { return readEntry() } finally { control.interrupt = null }
        }
        private fun readEntry(): Pair<String,ByteArray>? {
            control.check()
            validateGrant?.invoke()
            val entry = zip.nextEntry ?: run { tail.finish(number); return null }
            if (++number > MAX_ITEMS || entry.size > MAX_FILE || entry.name.length > 1024) throw Incomplete()
            val bytes = bounded(zip,control)
            try { validateGrant?.invoke() }
            catch (e: Exception) { bytes.fill(0); throw e }
            expanded += bytes.size
            if (expanded > 8L*1024*1024*1024 || (entry.compressedSize > 0 &&
                    bytes.size > 512L*entry.compressedSize + 1024*1024)) {
                bytes.fill(0)
                throw Incomplete()
            }
            return entry.name to bytes
        }
        override fun close() = zip.close()
    }
    private fun again(index: Int, name: String): ByteArray = Reader().use { r ->
        repeat(index-1) { requireNotNull(r.next()).second.fill(0) }
        val (path,bytes) = requireNotNull(r.next())
        if (path != name) { bytes.fill(0); throw AccessLost() }
        bytes
    }
    override fun entries() = sequence<FinderFile?> {
        val r = Reader()
        reader = r
        try {
            while (true) {
                val (path,bytes) = r.next() ?: break
                val index = r.number
                if (path.startsWith('/') || '\\' in path || ".." in path.split('/') ||
                    ':' in path || '\u0000' in path || path.endsWith(".zip",true)) {
                    bytes.fill(0); yield(null)
                } else if (path.endsWith('/')) bytes.fill(0)
                else {
                    var initial: ByteArray? = bytes
                    yield(FinderFile(bytes.size.toLong(), validateGrant ?: { open().close() },grant ?: this@ZipPhotos) {
                        initial?.also { initial = null } ?: again(index,path)
                    })
                    initial?.fill(0)
                    initial = null
                }
            }
            if (r.number == 0) throw Incomplete()
        } finally { close() }
    }.iterator()
    override fun close() { reader?.close(); reader = null }
}
