package org.jeelunbound.photofriends.auth

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.R
import org.jeelunbound.photofriends.core.EnrollmentConsent
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.finder.AccessLost
import org.jeelunbound.photofriends.finder.FinderScope
import org.jeelunbound.photofriends.SignupActivity
import org.jeelunbound.photofriends.storage.AccountAvatarStore
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Ordered host-driven phases. This test never contacts a provider outside the local demo project. */
@RunWith(AndroidJUnit4::class)
class LocalAuthJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val gateway = FirebaseSignupGateway.get(context)
    private val preferences = context.getSharedPreferences("local-auth-journey", 0)
    private val runId = InstrumentationRegistry.getArguments().getString("authRunId").orEmpty()
    private val firstEmail get() = "first-$runId@example.invalid"
    private val secondEmail get() = "second-$runId@example.invalid"
    private val store get() = EncryptedEnrollmentStore(context)
    private val avatars get() = AccountAvatarStore(context)

    @Before fun requireIsolatedBuild() {
        assumeTrue(gateway.emulated && context.packageName.endsWith(".authlocal"))
        check(runId.matches(Regex("[a-z0-9]{1,32}"))) { "Supply a synthetic authRunId" }
    }

    @Test fun accountNavigationProtectsInputsAndShowsOnlyTheActiveProfile() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("capturePhotoMitraDesign")=="true")
        fun capture(name:String) {
            device.waitForIdle()
            assertTrue(device.takeScreenshot(File(context.cacheDir,"ui-$name.png")))
        }
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            check(gateway.currentSession()==null)
            action("signup_email")
            capture("methods")
            for((entry,field) in listOf("signup_email" to "signup_email_input","signup_phone" to "signup_phone_input")) {
                action(entry).click()
                assertTrue(action(field).isEnabled)
                screen.onActivity {
                    assertTrue(it.window.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
                }
                device.pressBack()
                action("signup_email")
            }
            register(screen,firstEmail,"Aarya")
            try {
                screen.recreate()
                action("account_pick_avatar")
                assertTrue(device.hasObject(By.text("Aarya")))
                capture("profile")
                action("account_face").click()
                action("reference_choose")
                capture("reference")
                device.pressBack()
                action("account_pick_avatar")
            } finally {
                await(screen) { activity,done -> gateway.signOut(activity,done) }
            }
        }
    }

    @Test fun finderRejectsPriorAccountEvenWithTheSamePersonLabel() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            check(gateway.currentSession() == null)
            val first = register(screen,firstEmail,"Finder One")
            val owner = scoped(first)
            check(store.load(owner)==null)
            try {
                store.replace(owner, EnrollmentRecord(owner, FaceEmbedding(
                    org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer.MODEL_VERSION,FloatArray(128) { if (it==0) 1f else 0f }),
                    EnrollmentConsent(LocalFaceReferenceActivity.CONSENT_VERSION,Instant.now())))
                FinderScope(context).use { original ->
                    val selected=original.people()
                    assertEquals(first,original.uid)
                    assertEquals("Myself",selected.single().label)
                    original.validate(selected)
                    result(SignupKind.SIGNED_OUT,await(screen) { activity,done -> gateway.signOut(activity,done) })
                    assertFalse(original.active())
                    val next = register(screen,secondEmail,"Finder Two")
                    assertNotEquals(first,next)
                    FinderScope(context).use { other ->
                        assertEquals(next,other.uid)
                        assertTrue(other.people().isEmpty())
                        assertThrows(AccessLost::class.java) { original.validate(selected) }
                        assertThrows(AccessLost::class.java) { other.validate(selected) }
                    }
                }
            } finally {
                store.delete(owner)
                await(screen) { activity,done -> gateway.signOut(activity,done) }
            }
        }
    }

    @Test fun emailProfilesAndEnrollment() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            await(screen) { activity, done -> gateway.signOut(activity, done) }
            assertNull(gateway.currentSession())
            result(SignupKind.FAILED, await(screen) { activity, done -> gateway.signInEmail(activity, firstEmail, PASSWORD, done) })
            val first = register(screen, firstEmail, "First Fixture", resend = true)
            assertNull(store.load(scoped(first)))
            assertNull(gateway.verifiedAccess("other-fixture"))
            assertNull(avatars.load(first))
            pickAvatar(screen, first, "first-$runId")
            enroll(screen, first)
            val old = requireNotNull(store.load(scoped(first)))
            val firstKey = assertEncrypted(first)
            enroll(screen, first)
            assertTrue(old.consent.acceptedAt != requireNotNull(store.load(scoped(first))).consent.acceptedAt)
            assertTrue(firstKey != assertEncrypted(first))

            val stale = requireNotNull(gateway.verifiedAccess(first))
            result(SignupKind.SIGNED_OUT, await(screen) { activity, done -> gateway.signOut(activity, done) })
            assertFalse(gateway.isVerifiedAccount(stale))
            assertNull(gateway.withVerifiedAccount(stale) { fail("Signed-out operation executed") })
            result(SignupKind.FAILED, await(screen) { activity, done ->
                gateway.createEmail(activity, "Duplicate Fixture", firstEmail, PASSWORD, done)
            })
            assertNull(gateway.currentSession())

            val second = register(screen, secondEmail, "Second Fixture")
            assertTrue(first != second)
            assertTrue(gateway.currentSession()?.displayName == "Second Fixture")
            assertNull(avatars.load(second))
            assertNull(store.load(scoped(second)))
            assertNull(gateway.verifiedAccess(first))
            result(SignupKind.CANCELLED, await(screen) { _, done -> gateway.updateName(stale, "Wrong Account", done) })
            pickAvatar(screen, second, "second-$runId")
            assertTrue(avatars.load(first) != avatars.load(second))
            enroll(screen, second)
            assertTrue(assertEncrypted(second) != assertEncrypted(first))
            withdraw(screen, second)
            assertNull(store.load(scoped(second)))
            assertNotNull(store.load(scoped(first)))

            result(SignupKind.SIGNED_OUT, await(screen) { activity, done -> gateway.signOut(activity, done) })
            result(SignupKind.PASSWORD_RESET_REQUESTED, await(screen) { _, done -> gateway.resetEmailPassword(firstEmail, done) })
            actionLink(firstEmail, "PASSWORD_RESET", newPassword = NEW_PASSWORD)
            result(SignupKind.FAILED, await(screen) { activity, done -> gateway.signInEmail(activity, firstEmail, PASSWORD, done) })
            val restored = await(screen) { activity, done -> gateway.signInEmail(activity, firstEmail, NEW_PASSWORD, done) }
            result(SignupKind.VERIFIED, restored)
            assertTrue(restored.session?.userId == first)
            assertTrue(restored.session?.displayName == "First Fixture")
            assertNotNull(avatars.load(first))
            assertFalse(gateway.isVerifiedAccount(stale))
            val current = requireNotNull(gateway.verifiedAccess(first))
            result(SignupKind.CANCELLED, await(screen) { activity, done ->
                gateway.updateName(current, "First Fixture", done)
                gateway.signOut(activity) { }
            })
            assertNull(gateway.currentSession())
            result(SignupKind.VERIFIED, await(screen) { activity, done -> gateway.signInEmail(activity, firstEmail, NEW_PASSWORD, done) })
            assertTrue(preferences.edit().putString("first", first).putString("second", second).commit())
        }
    }

    @Test fun restartAndDelete() {
        val first = requireNotNull(preferences.getString("first", null))
        val second = requireNotNull(preferences.getString("second", null))
        assertTrue(gateway.currentSession()?.userId == first)
        assertTrue(gateway.currentSession()?.displayName == "First Fixture")
        assertNotNull(avatars.load(first))
        assertNotNull(store.load(scoped(first)))
        val offlineOwner = LocalFaceReferenceActivity.LOCAL_OWNER
        val seedOffline = store.load(offlineOwner) == null
        if (seedOffline) {
            val fixture = EnrollmentRecord(offlineOwner, FaceEmbedding("synthetic-offline-model", FloatArray(128) { if (it == 0) 1f else 0f }),
                EnrollmentConsent("synthetic-offline-consent", Instant.now()))
            store.replace(offlineOwner, fixture)
        }
        val offlineBefore = requireNotNull(store.load(offlineOwner)).consent.acceptedAt
        val aged = FirebaseSignupGateway.withEmulatorClocks(context, SystemClock::elapsedRealtime) { now() + 301 }
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val stale = requireNotNull(aged.verifiedAccess(first))
            result(SignupKind.DELETION_REAUTH, await(screen) { _, done -> aged.deleteLocalAccount(stale, done) })
            assertNotNull(store.load(scoped(first)))
            val current = requireNotNull(gateway.verifiedAccess(first))
            result(SignupKind.DELETED, await(screen) { _, done -> gateway.deleteLocalAccount(current, done) })
            assertNull(gateway.currentSession())
            assertFalse(gateway.isVerifiedAccount(current))
            assertNull(store.load(scoped(first)))
            assertNull(avatars.load(first))
            assertNotNull(avatars.load(second))
            assertEquals(offlineBefore, store.load(offlineOwner)?.consent?.acceptedAt)
            if (seedOffline) store.delete(offlineOwner)
            result(SignupKind.FAILED, await(screen) { activity, done -> gateway.signInEmail(activity, firstEmail, NEW_PASSWORD, done) })
            val retained = await(screen) { activity, done -> gateway.signInEmail(activity, secondEmail, PASSWORD, done) }
            result(SignupKind.VERIFIED, retained)
            assertTrue(retained.session?.userId == second)
            result(SignupKind.SIGNED_OUT, await(screen) { activity, done -> gateway.signOut(activity, done) })
        }
    }

    @Test fun phoneOtp() {
        assertNull(gateway.currentSession())
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            var elapsedOffset = 0L
            val phone = FirebaseSignupGateway.withEmulatorClocks(context, { SystemClock.elapsedRealtime() + elapsedOffset }, ::now)
            result(SignupKind.CODE_SENT, await(screen) { activity, done -> phone.requestPhoneCode(activity, PHONE, done) })
            val firstCode = phoneCode()
            val incorrect = if (firstCode == "000000") "000001" else "000000"
            result(SignupKind.CODE_INVALID, await(screen) { activity, done -> phone.confirmPhoneCode(activity, incorrect, done) })
            assertNull(phone.currentSession())
            elapsedOffset += 301_000L
            result(SignupKind.CODE_EXPIRED, await(screen) { activity, done -> phone.confirmPhoneCode(activity, firstCode, done) })
            assertNull(phone.currentSession())
            // Confirm a freshly generated provider code through a fresh app challenge.
            result(SignupKind.CODE_SENT, await(screen) { activity, done -> phone.requestPhoneCode(activity, NEXT_PHONE, done) })
            val nextCode = phoneCode(NEXT_PHONE)
            result(SignupKind.VERIFIED, await(screen) { activity, done -> phone.confirmPhoneCode(activity, nextCode, done) })
            assertTrue(phone.currentSession()?.verified == true)
            result(SignupKind.SIGNED_OUT, await(screen) { activity, done -> phone.signOut(activity, done) })
            assertFalse(phone.phoneCodeAvailable)
        }
    }

    @Test fun disconnectedAuthenticationFailsClosed() {
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            assertNull(gateway.currentSession())
            val failed = await(screen) { activity, done -> gateway.signInEmail(activity, secondEmail, PASSWORD, done) }
            // The SDK can surface a refused emulator connection as a generic internal error.
            assertTrue(failed.kind in setOf(SignupKind.NETWORK_UNAVAILABLE, SignupKind.FAILED))
            assertNull(failed.session)
            assertNull(gateway.currentSession())
        }
    }

    @Test fun reconnectedAuthenticationWorks() {
        val second = requireNotNull(preferences.getString("second", null))
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            val recovered = await(screen) { activity, done -> gateway.signInEmail(activity, secondEmail, PASSWORD, done) }
            result(SignupKind.VERIFIED, recovered)
            assertTrue(recovered.session?.userId == second)
            result(SignupKind.SIGNED_OUT, await(screen) { activity, done -> gateway.signOut(activity, done) })
        }
    }

    private fun register(screen: ActivityScenario<SignupActivity>, email: String, name: String, resend: Boolean = false): String {
        val registration = await(screen) { activity, done -> gateway.createEmail(activity, name, email, PASSWORD, done) }
        result(SignupKind.EMAIL_VERIFICATION_SENT, registration)
        val id = requireNotNull(registration.session?.userId)
        assertNull(gateway.verifiedAccess(id))
        result(SignupKind.EMAIL_UNVERIFIED, await(screen) { activity, done -> gateway.refreshSession(activity, done) })
        if (resend) {
            val count = codes("oobCodes").filter { it.optString("email") == email }.size
            result(SignupKind.EMAIL_VERIFICATION_SENT, await(screen) { activity, done -> gateway.resendEmailVerification(activity, done) })
            assertTrue(codes("oobCodes").filter { it.optString("email") == email }.size > count)
        }
        actionLink(email, "VERIFY_EMAIL")
        val verified = await(screen) { activity, done -> gateway.refreshSession(activity, done) }
        result(SignupKind.VERIFIED, verified)
        assertTrue(verified.session?.userId == id)
        assertTrue(verified.session?.displayName == name)
        return id
    }

    private fun pickAvatar(screen: ActivityScenario<SignupActivity>, owner: String, filename: String) {
        photoFixture(filename, face = null)
        screen.recreate()
        action("account_pick_avatar").click()
        val fixture = By.descStartsWith("$filename.png,")
        if (!device.wait(Until.hasObject(fixture), 3500)) {
            requireNotNull(device.wait(Until.findObject(By.desc("Show roots")), 5000)).click()
            device.waitForIdle()
            requireNotNull(device.wait(Until.findObject(By.res("android", "title").text("Downloads")), 5000)).click()
        }
        requireNotNull(device.wait(Until.findObject(fixture), 10000)) { "Synthetic avatar missing in system picker" }.click()
        assertTrue(device.wait(Until.hasObject(By.desc(context.getString(R.string.account_avatar))), 10000))
        val selected = requireNotNull(avatars.load(owner))
        requireNotNull(avatars.thumbnail(selected)).recycle()
    }

    private fun enroll(screen: ActivityScenario<SignupActivity>, owner: String) {
        val uri = photoFixture("reference-$runId", 0)
        val filter = IntentFilter(MediaStore.ACTION_PICK_IMAGES).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            addDataType("image/*")
        }
        val monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK,
            Intent().setDataAndType(uri, "image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)), true)
        try {
            screen.onActivity { it.startActivity(enrollmentIntent(owner)) }
            action("reference_choose").click()
            confirm()
            action("reference_save", 30000).click()
            assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.reference_saved))), 10000))
            assertTrue(monitor.hits > 0)
            device.pressBack()
            action("account_pick_avatar")
        } finally {
            instrumentation.removeMonitor(monitor)
            context.contentResolver.delete(uri, null, null)
        }
        assertNotNull(store.load(scoped(owner)))
    }

    private fun withdraw(screen: ActivityScenario<SignupActivity>, owner: String) {
        screen.onActivity { it.startActivity(enrollmentIntent(owner)) }
        action("reference_delete").click()
        confirm()
        assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.reference_intro))), 10000))
        device.pressBack()
        action("account_pick_avatar")
    }

    private fun confirm() {
        requireNotNull(device.wait(Until.findObject(By.res("android", "button1")), 5000)).click()
    }

    private fun action(id: String, timeout: Long = 8000): UiObject2 {
        val selector = By.res(context.packageName, id)
        device.wait(Until.findObject(selector), timeout)?.takeUnless { it.visibleBounds.isEmpty }?.let { return it }
        UiScrollable(UiSelector().scrollable(true)).scrollIntoView(UiSelector().resourceId("${context.packageName}:id/$id"))
        return requireNotNull(device.wait(Until.findObject(selector), timeout)) { "Missing action: $id" }
    }

    private fun photoFixture(filename: String, face: Int?): Uri {
        val collection = if (face == null) MediaStore.Downloads.EXTERNAL_CONTENT_URI
            else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "$filename.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        val bitmap = if (face == null) Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(filename.hashCode() or 0xff000000.toInt()) }
            else instrumentation.context.assets.open("fictional_faces.png").use {
                val faces = requireNotNull(BitmapFactory.decodeStream(it))
                try { Bitmap.createBitmap(faces, face * (faces.width / 2), 0, faces.width / 2, faces.height) }
                finally { faces.recycle() }
            }
        try {
            resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } finally { bitmap.recycle() }
        return uri
    }

    private fun actionLink(email: String, request: String, newPassword: String? = null) {
        val row = codes("oobCodes").last { it.optString("email") == email && it.optString("requestType") == request }
        val link = Uri.parse(row.getString("oobLink"))
        check(link.scheme == "http" && link.host in setOf("127.0.0.1", "localhost") &&
            link.port == 9099 && link.path == "/emulator/action")
        val local = link.buildUpon().encodedAuthority("127.0.0.1:9099")
        if (newPassword != null) {
            // The emulator supplies a placeholder newPassword. Replace it without changing the action code.
            local.clearQuery()
            link.queryParameterNames.filter { it != "newPassword" }.forEach { local.appendQueryParameter(it, link.getQueryParameter(it)) }
            local.appendQueryParameter("newPassword", newPassword)
        }
        assertTrue(get(local.build().toString()).getJSONObject("authEmulator").has("success"))
    }

    private fun phoneCode(number: String = PHONE) =
        codes("verificationCodes").last { it.optString("phoneNumber") == number }.getString("code")

    private fun assertEncrypted(owner: String): String {
        val scope = scoped(owner)
        val hash = MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString("") { "%02x".format(it) }
        assertTrue(store.load(scope)?.ownerId == scope)
        val file = File(context.noBackupFilesDir, "self-enrollment/$hash.bin")
        assertTrue(file.isFile)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(scope))
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.aliases().asSequence().single { it.startsWith("photo-mitra.enrollment.$hash.") }
    }

    private fun codes(which: String): List<JSONObject> {
        val items = get("http://127.0.0.1:9099/emulator/v1/projects/demo-photo-mitra-auth/$which")
            .optJSONArray(which) ?: JSONArray()
        return (0 until items.length()).map(items::getJSONObject)
    }

    private fun get(url: String): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        return try {
            check(connection.responseCode == 200) { "Local Auth Emulator request failed" }
            JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }

    private fun await(screen: ActivityScenario<SignupActivity>, call: (SignupActivity, (SignupOutcome) -> Unit) -> Unit): SignupOutcome {
        val latch = CountDownLatch(1)
        var answer: SignupOutcome? = null
        screen.onActivity { activity -> call(activity) { answer = it; latch.countDown() } }
        assertTrue("Firebase SDK callback did not complete", latch.await(40, TimeUnit.SECONDS))
        return requireNotNull(answer)
    }

    private fun result(kind: SignupKind, outcome: SignupOutcome) = assertEquals(kind, outcome.kind)
    private fun enrollmentIntent(owner: String) = Intent(context, LocalFaceReferenceActivity::class.java)
        .putExtra(LocalFaceReferenceActivity.EXTRA_ACCOUNT, owner)
    private fun scoped(owner: String) = LocalFaceReferenceActivity.accountOwner(owner)
    private fun now() = System.currentTimeMillis() / 1000

    private companion object {
        const val PASSWORD = "synthetic-fixture-password"
        const val NEW_PASSWORD = "synthetic-fixture-password-new"
        const val PHONE = "+12025550123"
        const val NEXT_PHONE = "+12025550124"
    }
}
