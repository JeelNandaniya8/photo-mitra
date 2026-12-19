package org.jeelunbound.photofriends.auth

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.MainActivity
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Default internal build only. Never exercise real credentials or SMS in this suite. */
@RunWith(AndroidJUnit4::class)
class FirebaseSignupGatewayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val gateway = FirebaseSignupGateway.get(context)

    @Test fun missingConfigurationCannotCreateAccountsOrSendVerification() {
        assumeFalse("This suite intentionally tests the unconfigured build", gateway.configured)
        val before = FirebaseApp.getApps(context).map { it.name }.toSet()
        assertFalse(gateway.phoneConfigured)
        assertFalse(gateway.phoneCodeAvailable)
        assertNull(gateway.currentSession())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            for (operation in 0..6) {
                val completed = CountDownLatch(1)
                var result: SignupOutcome? = null
                scenario.onActivity { activity ->
                    val callback: (SignupOutcome) -> Unit = { result = it; completed.countDown() }
                    when (operation) {
                        0 -> gateway.createEmail(activity, "Synthetic fixture", "fixture@example.invalid", "synthetic-fixture-password", callback)
                        1 -> gateway.signInEmail(activity, "fixture@example.invalid", "synthetic-fixture-password", callback)
                        2 -> gateway.requestPhoneCode(activity, "+15555550123", callback)
                        3 -> gateway.confirmPhoneCode(activity, "000000", callback)
                        4 -> gateway.resendEmailVerification(activity, callback)
                        5 -> gateway.refreshSession(activity, callback)
                        else -> gateway.resetEmailPassword("fixture@example.invalid", callback)
                    }
                }
                assertTrue("Disabled operation returns a bounded local result", completed.await(3, TimeUnit.SECONDS))
                assertEquals(SignupKind.NOT_CONFIGURED, result!!.kind)
                assertNull(result!!.session)
            }
        }
        assertNull(gateway.currentSession())
        assertEquals("No SDK app initialized by disabled flows", before, FirebaseApp.getApps(context).map { it.name }.toSet())
    }

    @Test fun diagnosticStringsCannotExposeAnAccountIdentifier() {
        val session = SignupSession("synthetic-private-owner", true)
        assertEquals("SignupSession(redacted)", session.toString())
        assertFalse(SignupOutcome(SignupKind.VERIFIED, session).toString().contains("synthetic-private-owner"))
    }
}
