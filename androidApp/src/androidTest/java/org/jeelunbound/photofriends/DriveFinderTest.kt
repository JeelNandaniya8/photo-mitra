package org.jeelunbound.photofriends

import android.content.Intent
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.finder.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DriveFinderTest {
    private val root = DriveFolder.parse("https://drive.google.com/drive/u/0/folders/event?usp=sharing&resourcekey=key_3")
    private val folder = "application/vnd.google-apps.folder"
    private fun row(id:String, parent:String, type:String, size:Int=1, enabled:Boolean=true) =
        """{"id":"$id","parents":["$parent"],"trashed":false,"driveId":"shared","mimeType":"$type","resourceKey":"rk","size":"$size","version":"7","capabilities":{"canDownload":$enabled}}"""
    @Test fun scopedLinksAndTransport() {
        assertEquals("https://drive.google.com/drive/folders/event?resourcekey=key_3",root.externalUri().toString())
        assertEquals("https://drive.google.com/drive/folders/album",DriveFolder.parse(
            "https://drive.google.com/drive/folders/album/?usp=sharing").externalUri().toString())
        listOf("http://drive.google.com/drive/folders/a","https://drive.google.com@invalid.example/drive/folders/a",
            "https://drive.google.com/drive/folders/a%2Fb","https://drive.google.com/drive/folders/a?resourcekey=t%0A",
            "https://drive.google.com/drive/folders/a?resourcekey=x&resourcekey=b").forEach {
            assertThrows(IllegalArgumentException::class.java) { DriveFolder.parse(it) }
        }
        val control=SearchControl()
        assertNull(DriveAccess.transport(InstrumentationRegistry.getInstrumentation().targetContext,root,true,control))
        assertThrows(WaitForNetwork::class.java) { GoogleDriveHttp("fixture",null,control) { false }.get("",emptyMap(),null) }
        assertThrows(AccessLost::class.java) { GoogleDriveHttp(null,{null},control) { true }.get("",emptyMap(),null) }
        for (status in listOf(302,401,403,404)) {
            val files=DrivePhotos(root,DriveTransport { _,_,_ -> DriveReply(status,byteArrayOf()) },control)
            assertThrows(AccessLost::class.java) { files.entries().hasNext() }
        }
    }
    @Test fun pageAndDownloadResumeHierarchyRestrictionAndWithdrawal() {
        val art = InstrumentationRegistry.getInstrumentation().context.assets.open("fictional_faces.png").use { it.readBytes() }
        val file = row("photo","nested","image/png",art.size)
        val nested = row("nested","event",folder)
        val shortcut = row("link","event","application/vnd.google-apps.shortcut")
        val restricted = row("restricted","event","image/png",enabled=false)
        var outage=true
        var revoke=false
        var media=0
        var pauses=0
        var page=0
        var delays=0
        val api=DriveTransport { id,q,header ->
            assertEquals("true",q["supportsAllDrives"])
            if (revoke) return@DriveTransport DriveReply(403,byteArrayOf())
            val body=when(id) {
                "event" -> { assertEquals("event/key_3",header); row("event","other",folder) }
                "nested" -> nested
                "photo" -> {
                    assertEquals("photo/rk",header)
                    if (q["alt"]=="media") {
                        media++
                        if (media==1) throw WaitForNetwork()
                        return@DriveTransport DriveReply(200,art.clone())
                    }
                    file
                }
                "" -> {
                    assertEquals("shared",q["driveId"])
                    assertEquals("drive",q["corpora"])
                    if (outage) return@DriveTransport DriveReply(429,byteArrayOf())
                    when (page++) {
                        0 -> """{"files":[$nested,$shortcut],"nextPageToken":"p2"}"""
                        1 -> { assertEquals("p2",q["pageToken"]); """{"files":[$nested,$restricted]}""" }
                        else -> { assertEquals("'nested' in parents and trashed = false",q["q"]); """{"files":[$file,$file]}""" }
                    }
                }
                else -> error("Unrequested path")
            }
            DriveReply(200,body.toByteArray())
        }
        val c=SearchControl()
        fun face()=FaceEmbedding("test",floatArrayOf(1f))
        val hits=mutableListOf<FinderHit>()
        FinderSearch(DrivePhotos(root,api,c) { delays++ },c,listOf(FriendReference("x",face())),{true},{false},{listOf(face())}).use {
            var result: SearchUpdate
            do {
                result=it.step()
                hits.addAll(result.hits)
                if (result.state==SearchState.NETWORK) { pauses++; outage=false }
                check(pauses<=2)
            } while (result.state in setOf(SearchState.NETWORK,SearchState.RUNNING))
            assertEquals(3,delays)
            assertEquals(2,pauses)
            assertEquals(2,result.skipped)
            assertEquals(3,page)
            assertEquals(2,media)
            assertEquals(1,hits.size)
            revoke=true
            assertThrows(AccessLost::class.java) { hits.single().reviewed({}) { fail() } }
            assertEquals(2,media)
        }
    }

    private class FictionalProvider : DrivePickerSession.Provider {
        var clears = 0
        var revoked = false
        override fun clearToken(token: String) { clears++ }
        override fun revokeAccess() = revoked
    }

    @Test fun pickerApprovalIsSingleUseNarrowAndRevocable() {
        var active = true
        var now = 10L
        val provider = FictionalProvider()
        fun session() = DrivePickerSession(SearchControl(),{ active },provider) { now }
        val approved = setOf(DrivePickerSession.DRIVE_FILE)
        val reply = DrivePickerSession.Response("synthetic",approved,"photo,photo",60000)
        val cancelled = session()
        assertNull(cancelled.finish(cancelled.begin(),null) { error("No transport") })
        for (invalid in listOf(
            DrivePickerSession.Response("synthetic",approved+"unrequested","photo",20),
            DrivePickerSession.Response("synthetic",approved,"",20),
            DrivePickerSession.Response("synthetic",approved,"bad/id",20),
            DrivePickerSession.Response("synthetic",approved,"photo",10)
        )) {
            val s=session()
            assertThrows(AccessLost::class.java) { s.finish(s.begin(),invalid) { error("No transport") } }
        }
        for (mode in listOf("expiry","account","unauthorized","disconnect")) {
            active=true
            now=10L
            val s=session()
            val request=s.begin()
            assertTrue(request.consent && request.selectAccount && request.allowMultiple)
            assertFalse(request.includePriorScopes || request.allowFolders)
            val before=provider.clears
            var calls=0
            val photos=requireNotNull(s.finish(request,reply) { get ->
                DriveTransport { path,_,_ ->
                    calls++
                    assertEquals("synthetic",get())
                    assertEquals("photo",path)
                    DriveReply(401,byteArrayOf())
                }
            })
            assertEquals(1,photos.total)
            assertThrows(AccessLost::class.java) { s.finish(request,reply) { error("Repeated") } }
            when (mode) {
                "expiry" -> now=60000
                "account" -> active=false
                "disconnect" -> {
                    assertFalse(s.disconnect())
                    provider.revoked=true
                    assertTrue(s.disconnect())
                }
            }
            if (mode=="disconnect") assertThrows(java.util.concurrent.CancellationException::class.java) { photos.entries().hasNext() }
            else assertThrows(AccessLost::class.java) { photos.entries().hasNext() }
            assertEquals(if (mode=="unauthorized") 1 else 0,calls)
            assertEquals(before+1,provider.clears)
        }
    }

    @Test fun authorizedOriginalReuseStillChecksVersionPermissionAndBytes() {
        val art = InstrumentationRegistry.getInstrumentation().context.assets.open("fictional_faces.png").use { it.readBytes() }
        for (cache in listOf("private, max-age=30","private, no-store, max-age=30",null)) {
            var allowed=true
            var version="7"
            var downloads=0
            var changed=false
            val api=DriveTransport { path,q,_ ->
                assertEquals("photo",path)
                if (q["alt"]=="media") {
                    downloads++
                    val bytes=art.clone()
                    if (changed) bytes[0]=0
                    DriveReply(200,bytes,reuseDeadline(cache,null,android.os.SystemClock.elapsedRealtime()))
                } else DriveReply(200,row(path,"hidden","image/png",art.size,allowed)
                    .replace("\"7\"","\"$version\"").toByteArray())
            }
            val c=SearchControl()
            val account=DrivePickerSession(c,{true},FictionalProvider())
            val pick=DrivePickerSession.Response("synthetic",setOf(DrivePickerSession.DRIVE_FILE),"photo",Long.MAX_VALUE)
            val src=requireNotNull(account.finish(account.begin(),pick){api})
            fun face()=FaceEmbedding("test",floatArrayOf(1f))
            FinderSearch(src,c,listOf(FriendReference("one",face())),{true},{false},{listOf(face())}).use { search ->
                val hit=search.step().hits.single()
                assertEquals(SearchState.COMPLETE,search.step().state)
                hit.reviewed({}) { assertArrayEquals(art,it) }
                val app=InstrumentationRegistry.getInstrumentation().targetContext
                val staged=FinderExport.stage(app,listOf(hit),null) {}
                try {
                    val uri = staged.uri(hit.revision)
                    assertArrayEquals(art,app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
                    assertEquals(if (cache=="private, max-age=30") 1 else 3,downloads)
                    val before=downloads
                    when (cache) {
                        null -> {
                            changed=true
                            assertThrows(AccessLost::class.java) { hit.reviewed({}) { fail() } }
                            assertEquals(before+1,downloads)
                            account.close()
                        }
                        "private, max-age=30" -> {
                            allowed=false
                            assertThrows(AccessLost::class.java) { hit.reviewed({}) { fail() } }
                            assertEquals(before,downloads)
                        }
                        else -> {
                            version="8"
                            assertThrows(AccessLost::class.java) { hit.reviewed({}) { fail() } }
                            assertEquals(before,downloads)
                        }
                    }
                    assertNull(org.jeelunbound.photofriends.sharing.NativeShareSnapshots.item(app,uri))
                } finally { staged.discard() }
            }
        }
    }

    @Test fun largePagedListingAndIncompleteResponse() {
        var pages=0
        val count=21017
        val api=DriveTransport { id,q,_ ->
            if (id=="event") DriveReply(200,row(id,"parent",folder).toByteArray())
            else {
                assertEquals("",id)
                val start=q["pageToken"]?.toInt() ?: 0
                val end=minOf(count,start+100)
                pages++
                val rows=(start until end).joinToString(",") { row("p$it","event","image/jpeg",2048) }
                val next=if (end==count) "" else ",\"nextPageToken\":\"$end\""
                DriveReply(200,"""{"files":[$rows]$next}""".toByteArray())
            }
        }
        val start=android.os.SystemClock.elapsedRealtime()
        val src=DrivePhotos(root,api,SearchControl())
        var seen=0
        src.entries().forEach { if (it!=null) seen++ }
        assertEquals(count,seen)
        assertEquals(211,pages)
        android.util.Log.i("PMFinderCheck","driveRows=$seen pages=$pages mockMs=${android.os.SystemClock.elapsedRealtime()-start}")
        val c=SearchControl()
        val partial=DrivePhotos(root,DriveTransport { id,_,_ ->
            val body=if (id.isEmpty()) """{"incompleteSearch":true,"files":[]}""" else row(id,"parent",folder)
            DriveReply(200,body.toByteArray())
        },c)
        val ref=FriendReference("fixture",FaceEmbedding("fixture",floatArrayOf(1f)))
        FinderSearch(partial,c,listOf(ref),{true},{false},{error("metadata only")}).use {
            assertEquals(SearchState.PARTIAL,it.step().state)
        }
    }

    @Test fun androidFallbackOffersReadOnlyPhotoAndZipPickers() {
        val inst=InstrumentationRegistry.getInstrumentation()
        val device=androidx.test.uiautomator.UiDevice.getInstance(inst)
        val captured=java.util.concurrent.LinkedBlockingQueue<android.content.Intent>()
        val monitor=object: android.app.Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: android.content.Intent): android.app.Instrumentation.ActivityResult? {
                if (intent.action !in setOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CHOOSER, Intent.ACTION_VIEW)) return null
                captured.add(intent)
                return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED,null)
            }
        }
        fun tap(label:String) {
            val want=if(label=="Google Drive") By.descStartsWith(label) else By.text(java.util.regex.Pattern.compile(label,2))
            val view=device.wait(Until.findObject(want),5000)
            requireNotNull(view) { label }.click()
        }
        inst.addMonitor(monitor)
        try {
            androidx.test.core.app.ActivityScenario.launch(PhotoFinderActivity::class.java).use {
                tap("Google Drive")
                val field = By.clazz(android.widget.EditText::class.java)
                fun input() = requireNotNull(device.wait(Until.findObject(field),5000))
                val open = inst.targetContext.getString(R.string.finder_open_link)
                input().text = "https://example.org/drive/folders/event"
                tap(open)
                assertTrue("Show the folder format",device.wait(Until.hasObject(
                    By.text(inst.targetContext.getString(R.string.finder_bad_link))),3000))
                assertTrue(captured.isEmpty())
                val valid = "https://drive.google.com/drive/u/1/folders/event?usp=sharing&resourcekey=key_3"
                input().text = valid
                assertTrue("Replace the invalid URL",device.wait(Until.hasObject(By.text(valid)),3000))
                tap(open)
                val chooser = requireNotNull(captured.poll(4,java.util.concurrent.TimeUnit.SECONDS))
                assertEquals(Intent.ACTION_CHOOSER,chooser.action)
                @Suppress("DEPRECATION")
                val view = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
                assertEquals(Intent.ACTION_VIEW,view.action)
                assertEquals(root.externalUri(),view.data)
                assertTrue(view.hasCategory(Intent.CATEGORY_BROWSABLE))
                assertNull(view.clipData)
                assertNull(view.extras)
                assertEquals(0,view.flags)
                assertFalse(input().text.orEmpty().contains("key_3"))
                tap("Cancel")
                for ((button,mime) in listOf("Choose photos" to "image/*","Open ZIP" to "application/zip")) {
                    tap("Google Drive")
                    tap(button)
                    val intent=requireNotNull(captured.poll(3,java.util.concurrent.TimeUnit.SECONDS))
                    assertEquals(Intent.ACTION_OPEN_DOCUMENT,intent.action)
                    assertEquals(mime,intent.type)
                    assertEquals(mime=="image/*",intent.getBooleanExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE,false))
                    assertEquals(0,intent.flags and android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                }
            }
        } finally { inst.removeMonitor(monitor) }
    }
}
