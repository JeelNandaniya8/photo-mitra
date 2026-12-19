package org.jeelunbound.photofriends

import android.content.Intent
import android.content.pm.ActivityInfo
import android.widget.ScrollView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.io.File
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Internal unconfigured screen tests; no credentials, real accounts or SMS. */
@RunWith(AndroidJUnit4::class)
class SignupUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun onlyEmailAndPhoneAreShownAndUnconfiguredInputsStayDisabled() {
        assumeFalse(FirebaseSignupGateway.get(context).configured)
        ActivityScenario.launch(SignupActivity::class.java).use { scenario ->
            if (InstrumentationRegistry.getArguments().getString("signupCaptureRotation") == "landscape") {
                scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
                assertTrue(device.wait(Condition<UiDevice, Boolean> { it.displayWidth > it.displayHeight }, 5000))
            }
            action("signup_email")
            assertEquals("Continue with phone", action("signup_phone").text)
            assertFalse(device.hasObject(By.textContains("Continue with Google")))
            assertFalse(device.hasObject(By.textContains("Continue with Apple")))
            capture(scenario, "methods")
            action("signup_email").click()
            assertFalse(action("signup_email_input").isEnabled)
            assertFalse(action("signup_password").isEnabled)
            assertFalse(action("signup_submit").isEnabled)
            assertNull(FirebaseSignupGateway.get(context).currentSession())
            capture(scenario, "email")
            device.pressBack()
            action("signup_phone").click()
            assertFalse(action("signup_phone_input").isEnabled)
            assertFalse(action("signup_submit").isEnabled)
            capture(scenario, "phone")
        }
    }

    private fun capture(scenario: ActivityScenario<SignupActivity>, name: String) {
        scenario.onActivity { activity ->
            val scroll = activity.findViewById<ScrollView>(R.id.signup_scroll)
            scroll.scrollTo(0, 0)
        }
        device.waitForIdle()
        assertTrue(device.takeScreenshot(File(context.cacheDir, "signup-$name.png")))
    }

    @Test fun recreationRetainsTheMethodWithoutInventingAnAccount() {
        assumeFalse(FirebaseSignupGateway.get(context).configured)
        ActivityScenario.launch(SignupActivity::class.java).use { scenario ->
            action("signup_phone").click()
            scenario.recreate()
            assertTrue(device.wait(Until.hasObject(By.res(context.packageName, "signup_phone_input").enabled(false)), 5000))
            assertFalse(device.hasObject(By.text("You’re signed in.")))
            assertNull(FirebaseSignupGateway.get(context).currentSession())
        }
    }

    @Test fun accountReferenceEntryRequiresARealVerifiedSession() {
        assumeFalse(FirebaseSignupGateway.get(context).configured)
        val intent = Intent(context, LocalFaceReferenceActivity::class.java)
            .putExtra(LocalFaceReferenceActivity.EXTRA_ACCOUNT, "synthetic-other-account")
        ActivityScenario.launch<LocalFaceReferenceActivity>(intent).use {
            assertEquals(Lifecycle.State.DESTROYED, it.state)
        }
        assertNull(FirebaseSignupGateway.get(context).currentSession())
    }

    @Test fun syntheticContactDenialLeavesManualDiscoveryAvailable() {
        assumeFalse(FirebaseSignupGateway.get(context).configured)
        ActivityScenario.launch(FriendNetworkPreviewActivity::class.java).use {
            named("Asha Patel").click()
            named("Try sample contacts").click()
            requireNotNull(device.wait(Until.findObject(By.res("android", "button2")), 5000)).click()
            val match = By.res(context.packageName, "network_username")
            requireNotNull(device.wait(Until.findObject(match), 5000)).text = "dev"
            named("Find friend").click()
            named("Dev Shah")
            named("Send request").click()
            named("Friend request pending")
            assertNull(FirebaseSignupGateway.get(context).currentSession())
        }
    }

    private fun named(label: String): UiObject2 {
        device.findObject(By.text(label))?.let { if (!it.visibleBounds.isEmpty) return it }
        UiScrollable(UiSelector().className(ScrollView::class.java.name)).scrollIntoView(UiSelector().text(label))
        return requireNotNull(device.wait(Until.findObject(By.text(label)), 5000)) { "Missing: $label" }
    }

    private fun action(id: String): UiObject2 {
        val existing = device.wait(Until.findObject(By.res(context.packageName, id)), 2000)
        if (existing != null && !existing.visibleBounds.isEmpty) return existing
        UiScrollable(UiSelector().className(ScrollView::class.java.name)).scrollIntoView(UiSelector().resourceId(context.packageName + ":id/" + id))
        return requireNotNull(device.wait(Until.findObject(By.res(context.packageName, id)), 5000))
    }
}
