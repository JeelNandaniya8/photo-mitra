package org.jeelunbound.photofriends

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Condition
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GalleryRestorationTest {
    @Test fun sampleScrollIsRestoredAfterActivityRecreation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val device = UiDevice.getInstance(instrumentation)
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertTrue(device.wait(Condition<UiDevice, Boolean> {
                var ready = false
                scenario.onActivity { ready = loadedImages(it.window.decorView) == 5 }
                ready
            }, 10000))
            device.waitForIdle()
            var expected = 0
            scenario.onActivity {
                val grid = requireNotNull(findScroll(it.window.decorView))
                grid.scrollTo(0, grid.getChildAt(0).height)
                expected = grid.scrollY
            }
            assertTrue("Use the guarded small-phone test viewport so the gallery scrolls", expected > 0)
            scenario.recreate()
            assertTrue("Saved gallery position must survive recreation", device.wait(Condition<UiDevice, Boolean> {
                var restored = false
                scenario.onActivity { restored = findScroll(it.window.decorView)?.scrollY == expected }
                restored
            }, 10000))
        }
    }
    private fun findScroll(view: View): ScrollView? {
        if (view is ScrollView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findScroll(view.getChildAt(i))?.let { return it }
        return null
    }
    private fun loadedImages(view: View): Int = when (view) {
        is ImageView -> if (view.drawable != null) 1 else 0
        is ViewGroup -> (0 until view.childCount).sumOf { loadedImages(view.getChildAt(it)) }
        else -> 0
    }
}
