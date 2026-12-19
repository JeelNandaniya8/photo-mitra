package org.jeelunbound.photofriends

import android.app.Activity
import android.app.Instrumentation
import android.Manifest
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.gallery.GalleryMatchJob
import org.jeelunbound.photofriends.gallery.MatchedGalleryPhoto
import org.jeelunbound.photofriends.gallery.MediaImageMetadata
import org.jeelunbound.photofriends.gallery.MediaStorePhotoGuard
import org.jeelunbound.photofriends.sharing.AndroidShareHandoff
import org.jeelunbound.photofriends.sharing.NativeShareSnapshots
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidShareHandoffTest {
    @Test fun singleImageUsesNativeChooserWithTemporaryReadGrant() = verifyShare(1, Intent.ACTION_SEND)

    @Test fun multipleImagesUseNativeChooserWithTemporaryReadGrants() = verifyShare(2, Intent.ACTION_SEND_MULTIPLE)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver

    private fun verifyShare(photoCount: Int, action: String) = withPhotos(photoCount) { photos ->
        var captured: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                captured = intent
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        val batch = NativeShareSnapshots.stage(context, photos, null) {}
        instrumentation.addMonitor(monitor)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val uris = photos.map { batch.uri(it.photo) }
                scenario.onActivity { activity ->
                    AndroidShareHandoff(activity, batch::uri).launch(photos.map { it.photo })
                }
                val chooser = requireNotNull(captured)
                val send = if (Build.VERSION.SDK_INT >= 33) chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else {
                    @Suppress("DEPRECATION")
                    chooser.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                requireNotNull(send)
                assertEquals(action, send.action)
                assertEquals("image/*", send.type)
                val clip = requireNotNull(send.clipData)
                assertEquals(uris, (0 until clip.itemCount).map { clip.getItemAt(it).uri })
                @Suppress("DEPRECATION")
                val streams = if (photoCount == 1) listOf(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
                    else send.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                assertEquals(uris, streams)
                val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and grantFlags)

                // Delay the receiver until after the chooser intent was built and the original changed.
                photos.forEach { requireNotNull(resolver.openOutputStream(it.uri, "wt")).use { out -> out.write(0) } }
                val finished = CountDownLatch(1)
                var hashes: List<String>? = null
                var receiverFailure: String? = null
                val callback = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                    override fun onReceiveResult(resultCode: Int, resultData: Bundle) {
                        if (resultCode == Activity.RESULT_OK && resultData.getInt("uid") != Process.myUid()) {
                            hashes = resultData.getStringArrayList("hashes")
                        }
                        receiverFailure = resultData.getString("failure")
                        finished.countDown()
                    }
                }
                scenario.onActivity { activity ->
                    activity.startActivity(Intent(send)
                        .setComponent(ComponentName(instrumentation.context.packageName, FictionalShareReceiver::class.java.name))
                        .putExtra("fictional-result", callback))
                }
                assertTrue(finished.await(15, TimeUnit.SECONDS))
                assertEquals("Separate receiver read failed: $receiverFailure", photos.map { it.sha256 }, hashes)
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            batch.discard()
        }
    }

    @Test fun invalidBatchIsDiscardedAndExpiredSnapshotCannotBeReopened() = withPhotos(2) { photos ->
        val root = File(context.cacheDir, "native-share")
        requireNotNull(resolver.openOutputStream(photos.last().uri, "wt")).use { it.write(0) }
        val before = root.list()?.toSet().orEmpty()
        assertThrows(IllegalStateException::class.java) { NativeShareSnapshots.stage(context, photos, null) {} }
        assertEquals(before, root.list()?.toSet().orEmpty())
        val batch = NativeShareSnapshots.stage(context, listOf(photos.first()), null) {}
        try {
            val uri = batch.uri(photos.first().photo)
            val folder = File(root, uri.pathSegments[1])
            assertTrue(File(folder, "ready").setLastModified(System.currentTimeMillis() - 11 * 60_000))
            assertThrows(java.io.FileNotFoundException::class.java) { resolver.openInputStream(uri)?.close() }
            NativeShareSnapshots.stage(context, listOf(photos.first()), null) {}.discard()
            assertFalse(folder.exists())
        } finally { batch.discard() }
    }

    @Test fun declaredBatchOverBudgetFailsBeforeOpeningAnySource() = withPhotos(1) { photos ->
        val original = photos.single()
        val metadata = original.metadata
        val max = MediaStorePhotoGuard.MAX_ENCODED_BYTES.toLong()
        val oversized = (0..4).map { index ->
            val estimate = MediaImageMetadata(metadata.uri, max, metadata.modified, metadata.generation,
                metadata.dateMillis, metadata.storeVersion)
            MatchedGalleryPhoto(original.uri, PhotoRevision("estimate-$index", "test"), original.dateMillis,
                estimate, original.sha256, original.accessScope)
        }
        assertThrows(IllegalArgumentException::class.java) { NativeShareSnapshots.stage(context, oversized, null) {} }
    }

    private fun withPhotos(count: Int, block: (List<MatchedGalleryPhoto>) -> Unit) {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val uris = mutableListOf<Uri>()
        try {
            repeat(count) { index ->
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "synthetic-ui-test-${UUID.randomUUID()}.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
                uris.add(uri)
                requireNotNull(resolver.openOutputStream(uri)).use { output ->
                    val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(if (index == 0) android.graphics.Color.RED else android.graphics.Color.BLUE)
                    try { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) } finally { bitmap.recycle() }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            val guard = MediaStorePhotoGuard(context)
            val scope = requireNotNull(guard.accessScope())
            val job = GalleryMatchJob()
            val listing = guard.list(200, null, job, true, emptyList()).photos
            val buffer = ByteArray(MediaStorePhotoGuard.MAX_ENCODED_BYTES + 1)
            val photos = try { uris.map { uri ->
                val meta = listing.single { ContentUris.parseId(it.uri) == ContentUris.parseId(uri) }
                val encoded = guard.readEncoded(meta, job, buffer)
                MatchedGalleryPhoto(meta.uri, meta.revision(encoded.sha256), meta.dateMillis, meta, encoded.sha256, scope)
            } } finally { buffer.fill(0) }
            block(photos)
        } finally { uris.forEach { resolver.delete(it, null, null) } }
    }

    @Test fun unrelatedContentProvidersCannotBeForwarded() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertThrows(IllegalArgumentException::class.java) {
                    AndroidShareHandoff(activity) { Uri.parse("content://unrelated-provider/private") }
                        .launch(listOf(PhotoRevision("test", "v1")))
                }
            }
        }
    }
}
