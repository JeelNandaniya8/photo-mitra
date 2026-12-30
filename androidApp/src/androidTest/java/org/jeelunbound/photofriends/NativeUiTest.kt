package org.jeelunbound.photofriends

import android.content.Intent
import android.content.pm.ActivityInfo
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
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

@RunWith(AndroidJUnit4::class)
class NativeUiTest {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    @Test fun finderPresentsNamedAlbumActionsWithoutOpeningAPicker() {
        ActivityScenario.launch(PhotoFinderActivity::class.java).use { scenario ->
            val labels = listOf("Choose a folder", "Select photos", "Open ZIP archive", "Google Drive")
            assertTrue(device.wait(Until.hasObject(By.descStartsWith(labels.first())), 5000))
            scenario.onActivity { activity ->
                val found = mutableListOf<String>()
                fun inspect(view: View) {
                    val label = view.contentDescription?.toString()?.substringBefore(",")
                    if (label != null && label in labels) {
                        assertTrue(label, view.isClickable && view.isFocusable && view.isEnabled)
                        assertTrue(label, view.height >= activity.px(48))
                        found.add(label)
                    }
                    if (view is ViewGroup) for (i in 0 until view.childCount) inspect(view.getChildAt(i))
                }
                inspect(activity.window.decorView)
                assertEquals(labels, found)
            }
        }
    }

    @Test fun finderReturnsToPeopleAndPhotoPagesDismissToTheirGrid() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val intent=Intent(context,MainActivity::class.java).putExtra("show_sample",true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun target(label:String) = requireNotNull(device.wait(Until.findObject(By.desc(label).enabled(true)),8000))
        fun tab(id:Int) = target(context.getString(id))
        ActivityScenario.launch<MainActivity>(intent).use {
            tab(R.string.finder_title).click()
            assertTrue(device.wait(Until.hasObject(By.descStartsWith("Google Drive")),5000))
            tab(R.string.people_tab).click()
            assertTrue(device.wait(Until.hasObject(By.desc(context.getString(R.string.people_tab)).selected(true)),8000))
            tab(R.string.photos_tab).click()
            val first=context.getString(R.string.photo_description,1)
            target(first).click()
            assertTrue(device.wait(Until.hasObject(By.text("1/5")),5000))
            target("Next photo").click()
            assertTrue(device.wait(Until.hasObject(By.text("2/5")),5000))
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.find_faces)).enabled(true)),8000))
            val x=device.displayWidth/2
            val y=device.displayHeight/2
            device.swipe(x,y,x,y+y*3/4,18)
            target(first)
        }
    }

    @Test fun sampleNavigationExposesNamedTargetsAndSelectedTab() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val minimum = (48 * context.resources.displayMetrics.density).toInt()
        fun action(label: Int) = requireNotNull(device.wait(
            Until.findObject(By.desc(context.getString(label)).clickable(true)), 5000
        )).also {
            val bounds = it.visibleBounds
            assertTrue("${context.getString(label)} $bounds", it.isEnabled && it.isFocusable &&
                bounds.width() >= minimum && bounds.height() >= minimum)
        }
        ActivityScenario.launch<MainActivity>(intent).use {
            assertTrue(action(R.string.photos_tab).isSelected)
            assertFalse(action(R.string.people_tab).isSelected)
            action(R.string.account_settings)
            action(R.string.privacy).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.privacy_title))), 5000))
            device.pressBack()
            action(R.string.people_tab).click()
            assertTrue(device.wait(Until.hasObject(By.desc(context.getString(R.string.people_tab)).selected(true)), 5000))
            action(R.string.photos_tab).click()
            assertTrue(device.wait(Until.hasObject(By.desc(context.getString(R.string.photos_tab)).selected(true)), 5000))
        }
    }

    @Test fun photosAndPeopleOpenWithoutInventingFriends() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.text("Photo Mitra")), 5000))
            tap(scenario, R.id.privacy_action)
            assertTrue(device.wait(Until.hasObject(By.text("Your photos stay yours.")), 5000))
            assertTrue(device.hasObject(By.textContains("Photo Mitra matches faces on your phone.")))
            assertTrue(device.hasObject(By.textContains("Production reference sync is currently off.")))
            device.pressBack()
            assertTrue(device.wait(Until.gone(By.text("Your photos stay yours.")), 5000))
            tap(scenario, R.id.welcome_people_action)
            assertTrue(device.wait(Until.hasObject(By.text("Connect a friend")), 5000))
            assertTrue(device.hasObject(By.textContains("Connect with a friend")))
            tap(scenario, R.id.photos_tab)
            assertTrue(device.wait(Until.gone(By.text("Connect a friend")), 5000))
        }
    }
    @Test fun photoPermissionExplanationCanBeDeclinedWithoutOpeningSystemPrompt() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            tap(scenario, R.id.photo_access)
            assertTrue(device.wait(Until.hasObject(By.text("Let this phone find photos")), 5000))
            device.wait(Until.findObject(By.res("android", "button2")), 5000).click()
            assertTrue(device.wait(Until.gone(By.text("Let this phone find photos")), 5000))
            assertEquals(InstrumentationRegistry.getInstrumentation().targetContext.packageName, device.currentPackageName)
        }
    }
    @Test fun samplePreviewIsExplicitAndRendersBundledPhotos() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sampleLabels = (1..5).map { context.getString(R.string.photo_description, it) }.toSet()
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            assertTrue(device.wait(Until.hasObject(By.textContains("Sample preview")), 5000))
            assertTrue(device.wait(Condition<UiDevice, Boolean> {
                var loaded = false
                scenario.onActivity { loaded = loadedPhotoTiles(it.window.decorView, sampleLabels) == 5 }
                loaded
            }, 10000))
            tap(scenario, R.id.sample_exit)
            assertTrue(device.wait(Until.gone(By.textContains("Sample preview")), 5000))
        }
    }

    @Test fun wideLandscapeSampleMakesTheLastPhotoReachableInTheFirstRow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val firstPhoto = By.desc(context.getString(R.string.photo_description, 1))
        val lastPhoto = By.desc(context.getString(R.string.photo_description, 5))
        val closePreview = By.desc(context.getString(R.string.close_preview))
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            assertTrue(device.wait(Condition<UiDevice, Boolean> { it.displayWidth > it.displayHeight }, 10000))
            val first = requireNotNull(device.wait(Until.findObject(firstPhoto), 10000)).visibleBounds
            val last = requireNotNull(device.wait(Until.findObject(lastPhoto), 10000))
            val lastBounds = last.visibleBounds
            assertEquals(first.top, lastBounds.top)
            val minTouch = (48 * context.resources.displayMetrics.density).toInt()
            assertTrue(lastBounds.width() >= minTouch && lastBounds.height() >= minTouch)
            assertTrue("Most of the thumbnail should be visible", lastBounds.height() * 3 >= lastBounds.width() * 2)
            last.click()
            requireNotNull(device.wait(Until.findObject(closePreview), 10000)).click()
            assertTrue(device.wait(Until.hasObject(lastPhoto), 10000))
        }
    }

    @Test fun accessibilityFocusReturnsToThePhotoThatOpenedTheViewer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val automation = instrumentation.uiAutomation
        val originalFlags = automation.serviceInfo.flags
        val photo = context.getString(R.string.photo_description, 3)
        val close = context.getString(R.string.close_preview)
        val faces = context.getString(R.string.find_faces)
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        fun node(label: String) = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(label)
            ?.firstOrNull { it.contentDescription?.toString() == label || it.text?.toString() == label }
        fun await(label: String) = requireNotNull(device.wait(Condition<UiDevice, AccessibilityNodeInfo?> {
            node(label)?.takeIf { it.isEnabled && it.isClickable }
        }, 10000)) { "Missing accessible action: $label" }
        try {
            automation.serviceInfo = automation.serviceInfo.apply {
                flags = flags or AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
            }
            ActivityScenario.launch<MainActivity>(intent).use {
                val tile = await(photo)
                assertTrue("Instrumentation can move accessibility focus", tile.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
                assertTrue(device.wait(Condition<UiDevice, Boolean> { node(photo)?.isAccessibilityFocused == true }, 5000))
                assertTrue(tile.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                assertTrue(await(faces).performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
                val preview = context.getString(R.string.photo_preview)
                fun zoom(label: Int) {
                    val image = await(preview)
                    assertTrue(image.actionList.any { it.id == R.id.preview_zoom && it.label == context.getString(label) })
                    assertTrue(image.performAction(R.id.preview_zoom))
                    device.waitForIdle()
                }
                zoom(R.string.preview_magnify)
                zoom(R.string.preview_reset)
                val closeAction = await(close)
                assertTrue(closeAction.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
                assertTrue(closeAction.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                await(photo)
                assertTrue("Returning must restore accessibility focus to the third photo",
                    device.wait(Condition<UiDevice, Boolean> { node(photo)?.isAccessibilityFocused == true }, 5000))
            }
        } finally {
            automation.serviceInfo = automation.serviceInfo.apply { flags = originalFlags }
        }
    }

    @Test fun keyboardFocusReturnsToThePhotoThatOpenedTheViewer() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val photo = context.getString(R.string.photo_description, 3)
        val close = context.getString(R.string.close_preview)
        val intent = Intent(context, MainActivity::class.java).putExtra("show_sample", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use {
            val tile = requireNotNull(device.wait(Until.findObject(By.desc(photo)), 10000))
            assertTrue(device.pressKeyCode(android.view.KeyEvent.KEYCODE_TAB))
            assertTrue(tile.isFocusable)
            // Establish a deterministic starting tile, then activate it using a keyboard key.
            it.onActivity { activity ->
                fun find(view: View): View? {
                    if (view.contentDescription?.toString() == photo) return view
                    return (view as? ViewGroup)?.let { group ->
                        (0 until group.childCount).firstNotNullOfOrNull { index -> find(group.getChildAt(index)) }
                    }
                }
                assertTrue(requireNotNull(find(activity.window.decorView)).requestFocus())
            }
            assertTrue(device.wait(Until.hasObject(By.desc(photo).focused(true)), 5000))
            assertTrue(device.pressDPadCenter())
            assertTrue(device.wait(Until.hasObject(By.desc(close)), 10000))
            assertTrue(device.pressBack())
            assertTrue("Returning must restore keyboard focus to the third photo",
                device.wait(Until.hasObject(By.desc(photo).focused(true)), 10000))
        }
    }

    private fun tap(scenario: ActivityScenario<MainActivity>, id: Int) {
        device.waitForIdle()
        val bounds = Rect()
        scenario.onActivity { it.findViewById<View>(id)?.getGlobalVisibleRect(bounds) }
        assertFalse("Action must be visible", bounds.isEmpty)
        assertTrue(device.click(bounds.centerX(), bounds.centerY()))
    }
    private fun loadedPhotoTiles(view: View, labels: Set<String>): Int = when (view) {
        is ImageView -> if (view.drawable != null && view.contentDescription?.toString() in labels) 1 else 0
        is ViewGroup -> (0 until view.childCount).sumOf { loadedPhotoTiles(view.getChildAt(it), labels) }
        else -> 0
    }
}
