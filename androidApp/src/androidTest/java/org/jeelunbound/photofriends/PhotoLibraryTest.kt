package org.jeelunbound.photofriends

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class PhotoLibraryTest {
    @Test fun actualAccessibleImagesRenderAndOpenInPreview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val created = mutableListOf<Uri>()
        try {
            repeat(2) { index ->
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "synthetic-grid-test-${UUID.randomUUID()}.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                created.add(uri)
                resolver.openOutputStream(uri)!!.use { stream ->
                    val image = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    image.eraseColor(if (index == 0) Color.BLUE else Color.GREEN)
                    try { check(image.compress(Bitmap.CompressFormat.JPEG, 90, stream)) } finally { image.recycle() }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            ActivityScenario.launch(PhotoLibraryActivity::class.java).use { scenario ->
                assertTrue(device.wait(Until.hasObject(By.desc("Photo 1. Open full preview.")), 5000))
                assertTrue(device.hasObject(By.desc("Photo 2. Open full preview.")))
                assertTrue("The grid must render image pixels, not only placeholders", device.wait(Condition<UiDevice, Boolean> {
                    var loaded = false
                    scenario.onActivity { activity -> loaded = loadedImages(activity.window.decorView) >= 2 }
                    loaded
                }, 5000))
                device.findObject(By.desc("Photo 1. Open full preview.")).click()
                assertTrue(device.wait(Until.hasObject(By.text("Photo preview")), 5000))
                device.pressBack()
                assertTrue(device.wait(Until.hasObject(By.text("Your library")), 5000))
            }
        } finally {
            created.forEach { resolver.delete(it, null, null) }
        }
    }

    private fun loadedImages(view: View): Int {
        if (view is ImageView && view.drawable != null) return 1
        if (view !is ViewGroup) return 0
        return (0 until view.childCount).sumOf { loadedImages(view.getChildAt(it)) }
    }
}
