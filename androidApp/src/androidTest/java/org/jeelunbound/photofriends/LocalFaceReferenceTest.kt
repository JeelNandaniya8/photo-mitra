package org.jeelunbound.photofriends

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import java.io.File
import java.util.UUID
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalFaceReferenceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val owner = LocalFaceReferenceActivity.LOCAL_OWNER
    private fun store() = EncryptedEnrollmentStore(context)

    @Before fun clearSyntheticReference() { store().delete(owner) }
    @After fun removeSyntheticReference() { store().delete(owner) }

    @Test fun decliningConsentCreatesNoReference() {
        ActivityScenario.launch(LocalFaceReferenceActivity::class.java).use {
            chooseAction().click()
            assertTrue(device.wait(Until.hasObject(By.text("Create a local face reference?")), 5000))
            device.findObject(By.res("android", "button2")).click()
            assertNotNull(chooseAction())
            assertNull(store().load(owner))
        }
    }

    @Test fun groupPortraitCannotBeSavedAsOnePerson() = withPortrait(false) { monitor ->
        ActivityScenario.launch(LocalFaceReferenceActivity::class.java).use {
            chooseAction().click()
            device.wait(Until.findObject(By.res("android", "button1")), 5000).click()
            assertTrue(device.wait(Until.hasObject(By.text("Choose a photo of yourself with exactly one clear face. Nothing new has been saved.")), 20000))
            assertTrue(monitor.hits > 0)
            assertFalse(device.hasObject(By.res(context.packageName, "reference_save")))
            assertNull(store().load(owner))
        }
    }

    @Test fun oneFaceRequiresSeparateSaveAndCanBeDeleted() = withPortrait(true) { monitor ->
        ActivityScenario.launch(LocalFaceReferenceActivity::class.java).use { scenario ->
            if (InstrumentationRegistry.getArguments().getString("referenceCaptureRotation") == "landscape") {
                scenario.onActivity { it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                assertTrue(device.wait(androidx.test.uiautomator.Condition<UiDevice, Boolean> { it.displayWidth > it.displayHeight }, 5000))
            }
            chooseAction().click()
            device.wait(Until.findObject(By.res("android", "button1")), 5000).click()
            val save = device.wait(Until.findObject(By.res(context.packageName, "reference_save")), 20000)
            assertNotNull(save)
            assertTrue(monitor.hits > 0)
            assertNull(store().load(owner))
            action("reference_save").click()
            scenario.recreate()
            assertTrue(device.wait(Until.hasObject(By.text("Face reference saved.")), 10000))
            val restored = store().load(owner)
            assertNotNull(restored)
            assertEquals(LocalFaceReferenceActivity.CONSENT_VERSION, restored!!.consent.version)
            assertTrue(device.takeScreenshot(File(context.cacheDir, "local-face-reference-saved.png")))
            action("reference_delete").click()
            device.wait(Until.findObject(By.res("android", "button1")), 5000).click()
            scenario.recreate()
            chooseAction()
            assertNull(store().load(owner))
        }
    }

    private fun chooseAction() = action("reference_choose")
    private fun action(id: String): androidx.test.uiautomator.UiObject2 {
        val visible = device.wait(Until.findObject(By.res(context.packageName, id)), 10000)
        if (visible != null && !visible.visibleBounds.isEmpty) return visible
        UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().resourceId(context.packageName + ":id/" + id))
        return requireNotNull(device.findObject(By.res(context.packageName, id)))
    }

    private fun withPortrait(single: Boolean, block: (Instrumentation.ActivityMonitor) -> Unit) {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "synthetic-reference-${UUID.randomUUID()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        var monitor: Instrumentation.ActivityMonitor? = null
        try {
            val original = instrumentation.context.assets.open("fictional_faces.png").use(BitmapFactory::decodeStream)
            val selected = if (single) Bitmap.createBitmap(original, 0, 0, original.width / 2, original.height) else original
            try { resolver.openOutputStream(uri)!!.use { assertTrue(selected.compress(Bitmap.CompressFormat.JPEG, 95, it)) } }
            finally { if (selected !== original) selected.recycle(); original.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val filter = IntentFilter(if (Build.VERSION.SDK_INT >= 33) MediaStore.ACTION_PICK_IMAGES else Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                addDataType("image/*")
            }
            monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK,
                Intent().setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)), true)
            block(monitor)
        } finally {
            monitor?.let(instrumentation::removeMonitor)
            resolver.delete(uri, null, null)
        }
    }
}
