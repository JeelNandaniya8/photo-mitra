package org.jeelunbound.photofriends

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FaceViewerTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun explicitFaceCheckDetectsSyntheticFacesInTheActualViewer() = withPhoto { uri, _ ->
        viewer(uri).use { scenario ->
            if (InstrumentationRegistry.getArguments().getString("faceCaptureRotation") == "landscape") {
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                assertTrue(device.wait(Condition<UiDevice, Boolean> { it.displayWidth > it.displayHeight }, 5000))
            }
            findAction().click()
            assertTrue(device.wait(Until.hasObject(By.text("2 faces detected · on this phone")), 20000))
            assertTrue(device.hasObject(By.desc("Close preview")))
            // Fictional test portraits only; retained privately for visual review.
            assertTrue(device.takeScreenshot(File(context.cacheDir, "face-viewer.png")))
        }
    }

    @Test fun removedPhotoCannotBeAnalyzedFromTheRetainedBitmap() = withPhoto { uri, remove ->
        viewer(uri).use {
            val action = findAction()
            remove()
            action.click()
            assertTrue(device.wait(Until.hasObject(By.text("This photo is no longer accessible.")), 10000))
            assertTrue(device.hasObject(By.text("Find faces").enabled(false)))
        }
    }

    @Test fun removedPhotoClearsTheOpenPreviewWithoutAnotherTap() = withPhoto { uri, remove ->
        viewer(uri).use {
            findAction()
            remove()
            assertTrue(device.wait(Until.hasObject(By.text("This photo is no longer accessible.")), 10000))
            assertTrue(device.hasObject(By.text("Find faces").enabled(false)))
        }
    }

    @Test fun recreationDuringInferenceDiscardsTheOldResult() = withPhoto { uri, _ ->
        viewer(uri).use { scenario ->
            findAction().click()
            scenario.recreate()
            findAction()
            assertTrue(device.hasObject(By.text("On this phone · no identity recognition")))
        }
    }

    private fun findAction() = requireNotNull(device.wait(Until.findObject(By.text("Find faces").enabled(true)), 10000))

    private fun viewer(uri: Uri): ActivityScenario<PhotoViewerActivity> = ActivityScenario.launch(
        Intent(context, PhotoViewerActivity::class.java).setData(uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )

    private fun withPhoto(block: (Uri, () -> Unit) -> Unit) {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "synthetic-face-viewer-${UUID.randomUUID()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        var removed = false
        try {
            instrumentation.context.assets.open("fictional_faces.png").use { source -> resolver.openOutputStream(uri)!!.use { source.copyTo(it) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            block(uri) {
                assertEquals(1, resolver.delete(uri, null, null))
                removed = true
            }
        } finally { if (!removed) resolver.delete(uri, null, null) }
    }
}
