package org.jeelunbound.photofriends

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Debug
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.finder.*
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.sharing.NativeShareSnapshots
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.*
import java.time.Instant
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class PhotoFinderTest {
    private val instrument = InstrumentationRegistry.getInstrumentation()
    private val app = instrument.targetContext
    private val art by lazy { instrument.context.assets.open("fictional_faces.png").use { it.readBytes() } }
    private val model by lazy { OpenCvFaceAnalyzer.get(app) }
    private val ref = FriendReference("one",FaceEmbedding("test",floatArrayOf(1f,0f)))
    private fun face() = FaceEmbedding("test",floatArrayOf(1f,0f))
    private fun source(vararg files: FinderFile?) = object : FinderSource {
        override fun entries() = files.iterator()
    }
    private fun image() = FinderFile(null,{}) { art.clone() }
    private fun zip(vararg items: Pair<String,ByteArray>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            items.forEach { (path,data) ->
                zip.putNextEntry(ZipEntry(path))
                zip.write(data)
                zip.closeEntry()
            }
        }
    }.toByteArray()
    private fun search(input: FinderSource, token: SearchControl = SearchControl(), active: () -> Boolean = { true }) =
        FinderSearch(input,token,listOf(ref),active,{false},{listOf(face())})

    @Test fun archivesBoundExpansionRejectUnsafeNamesAndReportTruncation() {
        val safe = zip("event/group.png" to art,"other.png" to art)
        fun archive(bytes: ByteArray) = search(ZipPhotos({bytes.inputStream()},SearchControl()))
        archive(safe).use { run ->
            val hit = run.step().hits.single()
            hit.reviewed({}) { assertArrayEquals(art,it) }
            val result = run.step()
            assertEquals(SearchState.COMPLETE,result.state)
            assertEquals(1,result.duplicates)
        }
        archive(safe.copyOf(safe.size-15)).use { it.step(); assertEquals(SearchState.PARTIAL,it.step().state) }
        val unsafe = zip("../relative.png" to art,"nested.zip" to safe,"bad.png" to byteArrayOf(1,2))
        archive(unsafe).use {
            val result = it.step()
            assertTrue(result.hits.isEmpty())
            assertTrue(result.skipped>0)
        }
        archive(zip("large.png" to ByteArray(4*1024*1024))).use { assertEquals(SearchState.PARTIAL,it.step().state) }
        assertThrows(IllegalArgumentException::class.java) { bounded(ByteArray(5).inputStream(),SearchControl(),4) }
    }

    @Test fun withdrawnGrantStopsAnAlreadyOpenZip() {
        val data=zip("a.png" to art,"b.png" to art)
        val token=SearchControl()
        var allowed=true
        val input=ZipPhotos({data.inputStream()},token) { if (!allowed) throw AccessLost() }
        search(input,token).use {
            val first=it.step().hits.single()
            allowed=false
            assertThrows(AccessLost::class.java) { it.step() }
            assertThrows(AccessLost::class.java) { first.reviewed({}) { fail() } }
        }
    }

    @Test fun metadataContinuationPressurePauseCancelAndConsent() {
        var hot = true
        val token = SearchControl()
        val files = object : FinderSource {
            override fun entries() = (1..21_017).asSequence().map { FinderFile(MAX_FILE+1L,{}) { error("oversize") } }.iterator()
        }
        FinderSearch(files,token,listOf(ref),{true},{hot},{error("no inference")}).use {
            assertEquals(SearchState.COOL,it.step().state)
            hot=false
            it.paused=true
            assertEquals(SearchState.PAUSED,it.step().state)
            it.paused=false
            val start = SystemClock.elapsedRealtime()
            var pages=0
            var result: SearchUpdate
            do {
                result = it.step()
                if (result.state==SearchState.CONTINUE) pages++
            } while (result.state in setOf(SearchState.CONTINUE,SearchState.RUNNING))
            assertEquals(4,pages)
            assertEquals(21017,result.scanned)
            assertEquals(result.scanned,result.skipped)
            assertEquals(SearchState.PARTIAL,result.state)
            android.util.Log.i("PMFinderCheck","metadataMs=${SystemClock.elapsedRealtime()-start} count=${result.scanned}")
            token.cancel()
            assertThrows(CancellationException::class.java) { it.step() }
        }
        var authorized = true
        val file = FinderFile(null,{}) { authorized = false; art.clone() }
        search(source(file)) { authorized }.use { assertThrows(AccessLost::class.java) { it.step() } }
        assertFalse(FinderExport.hasRoom(32L*1024*1024,1))
        assertTrue(FinderExport.hasRoom(40L*1024*1024,1))
    }

    @Test fun uncertainAndOriginalExportsAreSeparateFromSource() {
        var allowed=true
        var current=art
        val file = FinderFile(null,{ if (!allowed) throw AccessLost() }) { current.clone() }
        val input = source(file)
        val hit = FinderSearch(input,SearchControl(), listOf(ref,FriendReference("two",face())),{true},{false},{listOf(face())})
            .use { it.step().hits.single() }
        assertTrue(hit.uncertain)
        assertEquals(setOf("one","two"),hit.people)
        val saved = FinderExport.save(app,hit) {}
        try { assertArrayEquals(art,app.contentResolver.openInputStream(saved)!!.use { it.readBytes() }) }
        finally { app.contentResolver.delete(saved,null,null) }
        val batch = FinderExport.stage(app,listOf(hit),null) {}
        val uri = batch.uri(hit.revision)
        try {
            current=byteArrayOf(1,2)
            assertArrayEquals(art,app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
            assertThrows(AccessLost::class.java) { FinderExport.stage(app,listOf(hit),null) {} }
            current=art
            allowed=false
            assertThrows(AccessLost::class.java) { FinderExport.save(app,hit) {} }
            assertThrows(AccessLost::class.java) { FinderExport.stage(app,listOf(hit),null) {} }
        } finally { batch.discard() }
        assertNull(NativeShareSnapshots.item(app,uri))
        assertFalse(File(app.cacheDir,"native-share").listFiles().orEmpty().any { it.name.startsWith("pending-") })
    }

    @Test fun realGroupInferenceOncePerUniquePhoto() {
        val larger = InstrumentationRegistry.getArguments().getString("finderBench") == "96"
        val unique = if (larger) 96 else 16
        val group = BitmapFactory.decodeByteArray(art,0,art.size)
        val refs = (0..1).map { i ->
            val portrait = Bitmap.createBitmap(group,i*group.width/2,0,group.width/2,group.height)
            FriendReference("guest$i",requireNotNull(model.analyzeSingleFace(portrait)).embedding).also { portrait.recycle() }
        }
        val files = (0..unique).map { index ->
            val i = index % unique
            val variant = group.copy(Bitmap.Config.ARGB_8888,true)
            // Only the top corner changes. Keep subject and pose fixed.
            if (larger) android.graphics.Canvas(variant).drawRect(0f,0f,64f,64f,android.graphics.Paint().apply {
                color = android.graphics.Color.rgb(i/16*45,110,90)
            })
            val original = ByteArrayOutputStream().also { variant.compress(Bitmap.CompressFormat.JPEG,74+(i%16),it) }.toByteArray()
            variant.recycle()
            FinderFile(original.size.toLong(),{}) { original.clone() }
        }
        group.recycle()
        var calls=0
        var first=0L
        val initial=Debug.getPss()
        var high=initial
        val start=SystemClock.elapsedRealtime()
        FinderSearch(source(*files.toTypedArray()),SearchControl(),refs,{true},{false},{ image ->
            calls++
            model.analyze(image).map { it.embedding }
        }).use { run ->
            var groups=0
            var result: SearchUpdate
            do {
                result=run.step()
                if (result.hits.isNotEmpty() && first==0L) first=SystemClock.elapsedRealtime()-start
                groups+=result.hits.count { it.people==setOf("guest0","guest1") && !it.uncertain }
                high=maxOf(high,Debug.getPss())
            } while (result.state==SearchState.RUNNING)
            android.util.Log.i("PMFinderCheck","warmMs=${SystemClock.elapsedRealtime()-start} firstMs=$first calls=$calls groups=$groups initialPssKB=$initial maxSamplePssKB=$high")
            assertEquals(SearchState.COMPLETE,result.state)
            assertEquals(unique,calls)
            assertEquals(unique,groups)
            assertEquals(1,result.duplicates)
        }
    }

    @Test fun isolatedEnrollmentPairAndSessionInvalidation() {
        // Never write to an existing offline user's pairing or enrollment store.
        org.junit.Assume.assumeTrue(app.packageName.endsWith(".findercheck"))
        val vault=EncryptedEnrollmentStore(app)
        val owner=LocalFaceReferenceActivity.LOCAL_OWNER
        val pairs=PairedFriendStore(app)
        check(vault.load(owner)==null && pairs.friends().isEmpty())
        fun record(i: Int) = EnrollmentRecord(owner,FaceEmbedding(OpenCvFaceAnalyzer.MODEL_VERSION,
            FloatArray(128) { if (it==i) 1f else 0f }),EnrollmentConsent(LocalFaceReferenceActivity.CONSENT_VERSION,Instant.now()))
        try {
            vault.replace(owner,record(0))
            FinderScope(app).use {
                val self=it.people()
                it.validate(self)
                vault.replace(owner,record(1))
                assertThrows(AccessLost::class.java) { it.validate(self) }
            }
            FinderScope(app).use { vault.delete(owner); assertFalse(it.active()) }
            val packet=PairedFriendStore(app,"finderGuest").makeReply(pairs.createInvitation(),"Fixture",record(2).embedding)
            val paired=pairs.accept(packet,FriendExchange.compareCode(packet))
            try {
                FinderScope(app).use { access ->
                    val friends = access.people()
                    assertEquals(paired.id,friends.single().face.friendId)
                    access.validate(friends)
                    val hit = search(source(image())).use { it.step().hits.single() }
                    val batch = FinderExport.stage(app,listOf(hit),null) { access.validate(friends) }
                    val uri = batch.uri(hit.revision)
                    try {
                        assertNotNull(NativeShareSnapshots.item(app,uri))
                        pairs.remove(paired.id)
                        assertNull(NativeShareSnapshots.item(app,uri))
                    } finally { batch.discard() }
                    assertThrows(AccessLost::class.java) { access.validate(friends) }
                }
            } finally { pairs.remove(paired.id) }
            FinderScope(app).use { old ->
                ActivityScenario.launch(PhotoFinderActivity::class.java).use { activity ->
                    activity.onActivity { FirebaseSignupGateway.get(app).signOut(it) {} }
                }
                assertFalse(old.active())
            }
        } finally { vault.delete(owner) }
    }
}
