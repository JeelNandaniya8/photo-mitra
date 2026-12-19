package org.jeelunbound.photofriends

import android.Manifest
import android.content.ContentValues
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.widget.ImageView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.jeelunbound.photofriends.core.FriendExchange
import org.jeelunbound.photofriends.core.FaceMatchingPolicy
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.core.PhotoRevision
import org.jeelunbound.photofriends.core.ShareFlow
import org.jeelunbound.photofriends.core.ShareResult
import org.jeelunbound.photofriends.core.ShareLedger
import org.jeelunbound.photofriends.gallery.AndroidGalleryMatcher
import org.jeelunbound.photofriends.gallery.GalleryMatchFailure
import org.jeelunbound.photofriends.gallery.GalleryMatchOutcome
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.pairing.PairedFriendTestDevices
import org.jeelunbound.photofriends.storage.EncryptedLedgerStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Full internal flow with two separate Keystore identities and fictional test portraits only. */
@RunWith(AndroidJUnit4::class)
class FriendSharingJourneyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val packageName = context.packageName

    @Test fun captureCoreDesignWithFictionalFriends() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("capturePhotoMitraDesign") == "true")
        val reviewOnly = InstrumentationRegistry.getArguments().getString("captureReviewOnly") == "true"
        val receiver = PairedFriendStore(context)
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val left = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val right = Bitmap.createBitmap(group, group.width / 2, 0, group.width / 2, group.height)
        val namespaces = listOf("testDesignMira", "testDesignDev", "testDesignAnaya")
        val ids = mutableListOf<String>()
        val uris = mutableListOf<Uri>()
        try {
            val engine = OpenCvFaceAnalyzer.get(context)
            val mira = requireNotNull(engine.analyzeSingleFace(left)).embedding
            val similar = requireNotNull(engine.analyzeSingleFace(right)).embedding
            listOf("Mira" to mira, "Dev" to similar, "Anaya" to similar).forEachIndexed { index, (name, embedding) ->
                val reply = PairedFriendStore(context, namespaces[index]).makeReply(receiver.createInvitation(), name, embedding)
                ids.add(receiver.accept(reply, FriendExchange.compareCode(reply)).id)
            }
            listOf(group, left, right).forEach { uris.add(insertPhoto(it)) }
            instrumentation.uiAutomation.grantRuntimePermission(packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            val sample = Intent(context, MainActivity::class.java).putExtra("show_sample", true)
            ActivityScenario.launch<MainActivity>(sample).use { activity ->
                fun awaitThumbnails(ready: (MainActivity) -> Boolean) {
                    assertTrue(device.wait(androidx.test.uiautomator.Condition<UiDevice, Boolean> {
                        var loaded = false
                        activity.onActivity { loaded = ready(it) }
                        loaded
                    }, 20000))
                }
                if (!reviewOnly) {
                    awaitThumbnails { main ->
                        (1..5).all { index ->
                            val found = arrayListOf<View>()
                            main.window.decorView.findViewsWithText(found, context.getString(R.string.photo_description, index),
                                View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                            found.filterIsInstance<ImageView>().any { it.drawable != null }
                        }
                    }
                    screenshot("design-photos")
                    activity.onActivity { main ->
                        val found = arrayListOf<View>()
                        main.window.decorView.findViewsWithText(found, context.getString(R.string.photo_description, 5),
                            View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        val last = found.filterIsInstance<ImageView>().first()
                        last.requestRectangleOnScreen(android.graphics.Rect(0, 0, last.width, last.height), true)
                    }
                    activity.onActivity { main ->
                        val found = arrayListOf<View>()
                        main.window.decorView.findViewsWithText(found, context.getString(R.string.photo_description, 5),
                            View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
                        val last = found.filterIsInstance<ImageView>().first()
                        val visible = android.graphics.Rect()
                        assertTrue(last.getGlobalVisibleRect(visible))
                        assertEquals(last.height, visible.height())
                    }
                }
                click("people_tab")
                val readyRow = By.text("Mira\n" + context.getString(R.string.people_suggested_pending, 1, 1))
                assertTrue(device.wait(Until.hasObject(readyRow), 60000))
                assertTrue(device.wait(Until.hasObject(By.text("Photos to review")), 10000))
                if (!reviewOnly) {
                    screenshot("design-people")
                    requireNotNull(device.findObject(By.text("Options").enabled(true))).click()
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.reference_screen))), 8000))
                    device.pressBack()
                    click("inbox_connect")
                    if (org.jeelunbound.photofriends.auth.FirebaseSignupGateway.get(context).connectedFriends) {
                        requireNotNull(device.wait(Until.findObject(By.text(context.getString(R.string.people_offline_pairing))), 5000)).click()
                    }
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.pair_invite)).enabled(true)), 10000))
                    screenshot("design-connection")
                    device.pressBack()
                }

                requireNotNull(device.wait(Until.findObject(readyRow), 60000)).click()
                assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 10000))
                awaitThumbnails { it.findViewById<ImageView>(R.id.friend_photo_preview)?.drawable != null }
                val inspect = requireNotNull(device.findObject(By.res(packageName, "friend_inspect_selection")))
                assertEquals("Review 1 selected photo", inspect.text)
                assertTrue(inspect.visibleBounds.height() >= (48 * context.resources.displayMetrics.density).toInt() - 1)
                screenshot("design-friend")
                click("friend_photo_review")
                assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_check").checked(false)), 10000))
                assertTrue(device.hasObject(By.res(packageName, "friend_photo_review").selected(true)))
                awaitThumbnails { it.findViewById<ImageView>(R.id.friend_photo_preview)?.drawable != null }
                screenshot("design-review")
                click("friend_photo_check")
                assertTrue(device.wait(Until.hasObject(By.text("Send 2 photos").enabled(true)), 8000))
                click("friend_photo_check")
                assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 8000))
                click("friend_photo_check")
                click("friend_inspect_selection")
                requireNotNull(device.wait(Until.findObject(By.desc(context.getString(R.string.friend_choose_photo, 1)).checked(true)), 8000)).click()
                assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 8000))
                click("friend_inspect_selection")
                assertTrue(device.hasObject(By.res(packageName, "friend_photo_review").selected(true)))
                assertTrue(device.hasObject(By.res(packageName, "friend_photo_check").checked(true)))
                if (reviewOnly) return@use
                click("friend_photo_preview")
                assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
                screenshot("design-viewer")
                try {
                    device.setOrientationLeft()
                    assertTrue(device.wait(androidx.test.uiautomator.Condition<UiDevice, Boolean> {
                        it.displayWidth > it.displayHeight
                    }, 12000))
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
                    screenshot("design-viewer-landscape")
                } finally {
                    device.setOrientationNatural()
                    device.unfreezeRotation()
                }
                device.pressBack()
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            ids.forEach(receiver::remove)
            namespaces.forEach { PairedFriendTestDevices.clear(context, it) }
            context.getSharedPreferences("MainActivity", 0).edit()
                .putBoolean("has-local-friends", receiver.revisions().isNotEmpty()).commit()
            right.recycle()
            left.recycle()
            group.recycle()
        }
    }

    @Test fun uncertainPhotoRequiresManualReviewAndUndoDoesNotSelectIt() =
        withWithdrawalFriend { store, friendId, name, _ ->
            val namespace = "testUncertainReview"
            val sender = PairedFriendStore(context, namespace)
            val first = store.friends().single { it.id == friendId }
            val reply = sender.makeReply(store.createInvitation(), "Other fictional friend", first.reference.embedding)
            val other = store.accept(reply, FriendExchange.compareCode(reply))
            val ownerId = store.ownerId()
            val history = EncryptedLedgerStore(context)
            val startingHistory = history.load(ownerId)
            val disabledSend = By.res(packageName, "friend_photo_send").enabled(false)
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    if (!device.hasObject(By.textStartsWith(name))) click("people_tab")
                    val row = name + "\n" + context.resources.getQuantityString(R.plurals.people_uncertain_count, 1, 1)
                    requireNotNull(device.wait(Until.findObject(By.text(row)), 60000)).click()
                    assertTrue(device.wait(Until.hasObject(disabledSend), 10000))
                    assertFalse(device.hasObject(By.res(packageName, "friend_photo_preview")))
                    click("friend_open_uncertain")
                    assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_check").checked(false)), 10000))
                    assertFalse(device.hasObject(By.res(packageName, "friend_photo_select")))
                    screenshot("friend-uncertain-review")
                    click("friend_photo_check")
                    // Wait for the selected state before locating a tile in the resized grid.
                    assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 8000))
                    device.waitForIdle()
                    click("friend_photo_preview")
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 30000))
                    assertTrue(device.hasObject(By.res(packageName, "friend_photo_check").checked(true)))

                    device.waitForIdle()
                    click("friend_photo_select")
                    assertTrue(device.wait(Until.hasObject(disabledSend), 5000))
                    assertEquals(startingHistory, history.load(ownerId))
                    click("friend_photo_check")
                    click("friend_photo_send")
                    assertTrue("Android chooser opens", device.wait(Until.gone(By.pkg(packageName).depth(0)), 10000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.text("No pending photos")), 30000))
                    val afterHandoff = history.load(ownerId)
                    assertEquals(1, (afterHandoff.entries - startingHistory.entries).count { it.recipientId == friendId })
                    assertEquals(startingHistory.entries.filter { it.recipientId == other.id },
                        afterHandoff.entries.filter { it.recipientId == other.id })
                    screenshot("queue-after-handoff")
                    click("friend_photo_undo")
                    assertTrue(device.wait(Until.hasObject(By.text("1 pending photo")), 30000))
                    click("friend_photo_review")
                    assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_check").checked(false)), 10000))
                    assertTrue(device.hasObject(By.res(packageName, "friend_photo_send").enabled(false)))
                    assertEquals(startingHistory, history.load(ownerId))
                }
            } finally {
                val flow = ShareFlow(ownerId, history)
                (history.load(ownerId).operations - startingHistory.operations.toSet()).forEach { flow.undo(it.id) }
                store.remove(other.id)
                PairedFriendTestDevices.clear(context, namespace)
            }
        }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun progressivePagesPublishBeforeCompletionAndDiscardResultsAfterAccessChange() {
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val portrait = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val uris = mutableListOf<Uri>()
        val releaseSecondPage = CountDownLatch(1)
        val secondPage = CountDownLatch(1)
        val firstPage = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val cancelStarted = CountDownLatch(1)
        val releaseCancellation = CountDownLatch(1)
        val calls = AtomicInteger()
        var outcome: GalleryMatchOutcome? = null
        try {
            assertEquals(android.content.pm.PackageManager.PERMISSION_DENIED,
                context.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES))
            instrumentation.uiAutomation.grantRuntimePermission(packageName, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            repeat(9) { uris.add(insertPhoto(portrait)) }
            val engine = OpenCvFaceAnalyzer.get(context)
            val reference = FriendReference("friend", requireNotNull(engine.analyzeSingleFace(portrait)).embedding)
            val policy = FaceMatchingPolicy(.70, .08)
            val ledger = ShareLedger("owner")
            val scanStart = SystemClock.elapsedRealtime()
            var first: org.jeelunbound.photofriends.gallery.GalleryMatchResult? = null
            AndroidGalleryMatcher(context, pageSize = 4) { bitmap ->
                when (calls.incrementAndGet()) {
                    5 -> { secondPage.countDown(); check(releaseSecondPage.await(25, TimeUnit.SECONDS)) }
                    15 -> { cancelStarted.countDown(); check(releaseCancellation.await(25, TimeUnit.SECONDS)) }
                }
                engine.analyze(bitmap)
            }.use { matcher ->
                matcher.scan("owner", listOf(reference), policy, ledger, "friend-version", { "friend-version" },
                    onBatch = { first = it; firstPage.countDown() }) { outcome = it; finished.countDown() }
                assertTrue(firstPage.await(30, TimeUnit.SECONDS))
                val firstBatchMs = SystemClock.elapsedRealtime() - scanStart
                assertTrue(secondPage.await(15, TimeUnit.SECONDS))
                assertEquals(4, requireNotNull(first).pendingByFriend.getValue("friend").size)
                assertEquals(1L, finished.count)
                instrumentation.runOnMainSync { assertEquals(1L, finished.count) }
                instrumentation.uiAutomation.grantRuntimePermission(packageName, Manifest.permission.READ_MEDIA_IMAGES)
                releaseSecondPage.countDown()
                assertTrue(finished.await(20, TimeUnit.SECONDS))
                assertEquals(GalleryMatchFailure.ACCESS_CHANGED, (outcome as? GalleryMatchOutcome.Failure)?.reason)

                repeat(2) {
                    val completed = CountDownLatch(1)
                    matcher.scan("owner", listOf(reference), policy, ledger, "friend-version", { "friend-version" }) {
                        outcome = it; completed.countDown()
                    }
                    assertTrue(completed.await(40, TimeUnit.SECONDS))
                    val result = (outcome as GalleryMatchOutcome.Success).result
                    assertFalse(result.truncated)
                    assertEquals(9, result.scannedCount)
                    assertEquals(9, result.pendingByFriend.getValue("friend").map { it.photo.mediaId }.distinct().size)
                    assertEquals("The warm scan must not run OpenCV again", 14, calls.get())
                }
                val cancelled = CountDownLatch(1)
                val job = matcher.scan("owner", listOf(reference), policy, ledger, "new-version", { "new-version" }) {
                    outcome = it; cancelled.countDown()
                }
                assertTrue(cancelStarted.await(15, TimeUnit.SECONDS))
                val cancelStart = SystemClock.elapsedRealtime()
                job.cancel()
                releaseCancellation.countDown()
                assertTrue(cancelled.await(15, TimeUnit.SECONDS))
                val cancelMs = SystemClock.elapsedRealtime() - cancelStart
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("gallery_probe", "first4=${firstBatchMs}ms cancelCallback=${cancelMs}ms pssKiB=${android.os.Debug.getPss()}")
                })
                assertEquals(GalleryMatchFailure.CANCELLED, (outcome as? GalleryMatchOutcome.Failure)?.reason)
            }
        } finally {
            releaseCancellation.countDown()
            releaseSecondPage.countDown()
            uris.forEach { context.contentResolver.delete(it, null, null) }
            portrait.recycle()
            group.recycle()
        }
    }

    @Test fun replacementForSameFriendClearsPreviewAndUsesNewReferenceWithoutLosingHistory() =
        withWithdrawalFriend { store, friendId, name, _ ->
            val owner = store.ownerId()
            val history = EncryptedLedgerStore(context)
            val flow = ShareFlow(owner, history)
            val operation = UUID.randomUUID().toString()
            assertTrue(flow.send(friendId, listOf(PhotoRevision("synthetic-history", "prior")), operation, Instant.EPOCH) {} is ShareResult.Opened)
            val before = history.load(owner)
            val previous = store.revisions().getValue(friendId)
            val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
            val right = Bitmap.createBitmap(group, group.width / 2, 0, group.width / 2, group.height)
            var newPhoto: Uri? = null
            var otherFriend: String? = null
            val otherDeviceNamespace = "testReplacementDevice"
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    openWithdrawalSelection(name)
                    click("friend_photo_preview")
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
                    val replacement = requireNotNull(OpenCvFaceAnalyzer.get(context).analyzeSingleFace(right)).embedding
                    val sameSender = PairedFriendStore(context, "testWithdrawalFixture")
                    val reply = sameSender.makeReply(store.createInvitation(), name, replacement)
                    val approved = store.accept(reply, FriendExchange.compareCode(reply))
                    assertEquals(friendId, approved.id)
                    assertNotEquals(previous, approved.revision)
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.friend_preview_unavailable))), 15000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.text("No pending photos")), 30000))
                    assertFalse(device.hasObject(By.res(packageName, "friend_photo_send")))
                    newPhoto = insertPhoto(right)
                    assertTrue("Only the replacement face can now be suggested",
                        device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 30000))
                    assertEquals(before, history.load(owner))
                    val otherDevice = PairedFriendStore(context, otherDeviceNamespace)
                    val otherReply = otherDevice.makeReply(store.createInvitation(), name, replacement)
                    val other = store.accept(otherReply, FriendExchange.compareCode(otherReply))
                    otherFriend = other.id
                    assertNotEquals(friendId, other.id)
                    assertEquals(approved.revision, store.revisions().getValue(friendId))
                    assertEquals(before, history.load(owner))
                }
            } finally {
                flow.undo(operation)
                otherFriend?.let(store::remove)
                PairedFriendTestDevices.clear(context, otherDeviceNamespace)
                newPhoto?.let { context.contentResolver.delete(it, null, null) }
                right.recycle()
                group.recycle()
            }
        }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun systemSelectedMediaControlsWhichSyntheticPhotosCanBeMatched() {
        // Used after configuring real Android permission settings with shell-owned fictional images.
        val expectedIds = InstrumentationRegistry.getArguments().getString("withdrawalExpectedMediaIds")
        assumeTrue("Requires the isolated emulator's external permission fixtures", expectedIds != null)
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val portrait = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        try {
            val reference = requireNotNull(OpenCvFaceAnalyzer.get(context).analyzeSingleFace(portrait))
            AndroidGalleryMatcher(context).use { matcher ->
                val received = CountDownLatch(1)
                var outcome: GalleryMatchOutcome? = null
                matcher.scan("owner", listOf(FriendReference("friend", reference.embedding)), FaceMatchingPolicy(.70, .08),
                    ShareLedger("owner"), "approved", { "approved" }) { outcome = it; received.countDown() }
                assertTrue(received.await(45, TimeUnit.SECONDS))
                if (expectedIds == "denied") {
                    assertEquals(GalleryMatchFailure.NO_ACCESS, (outcome as? GalleryMatchOutcome.Failure)?.reason)
                } else {
                    val result = (outcome as GalleryMatchOutcome.Success).result
                    val matches = result.pendingByFriend["friend"].orEmpty().map { ContentUris.parseId(it.uri) }.toSet()
                    assertEquals(requireNotNull(expectedIds).split(',').map(String::toLong).toSet(), matches)
                }
            }
        } finally {
            portrait.recycle()
            group.recycle()
        }
    }

    @Test fun withdrawingAnApprovedFriendDuringInferenceDiscardsTheScan() = withWithdrawalFriend { store, friendId, _, _ ->
        val friend = store.friends().single { it.id == friendId }
        val owner = store.ownerId()
        val enteringInference = CountDownLatch(1)
        val continueInference = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var outcome: GalleryMatchOutcome? = null
        AndroidGalleryMatcher(context) { bitmap ->
            enteringInference.countDown()
            check(continueInference.await(15, TimeUnit.SECONDS))
            OpenCvFaceAnalyzer.get(context).analyze(bitmap)
        }.use { matcher ->
            matcher.scan(owner, listOf(friend.reference), FaceMatchingPolicy(.70, .08), ShareLedger(owner),
                friend.revision, { store.revisions()[friendId].orEmpty() }) {
                outcome = it
                finished.countDown()
            }
            try {
                assertTrue("Scan entered inference", enteringInference.await(15, TimeUnit.SECONDS))
                store.remove(friendId)
            } finally {
                continueInference.countDown()
            }
            assertTrue(finished.await(30, TimeUnit.SECONDS))
            assertEquals(GalleryMatchFailure.REFERENCES_CHANGED, (outcome as? GalleryMatchOutcome.Failure)?.reason)
        }
    }

    @Test fun withdrawnFriendCannotSendFromAnOpenSelectionOrChangeHistory() = withWithdrawalFriend { store, friendId, name, _ ->
        val owner = store.ownerId()
        val history = EncryptedLedgerStore(context)
        val operationId = UUID.randomUUID().toString()
        val flow = ShareFlow(owner, history)
        val priorPhoto = PhotoRevision("historical-synthetic-photo", "prior-revision")
        assertTrue(flow.send(friendId, listOf(priorPhoto), operationId, Instant.EPOCH) {} is ShareResult.Opened)
        try {
            val before = history.load(owner)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openWithdrawalSelection(name)
                scenario.onActivity { screen ->
                    store.remove(friendId)
                    // Click the already-rendered action before its observer refreshes the view.
                    assertTrue(screen.findViewById<View>(R.id.friend_photo_send).performClick())
                }
                assertTrue(device.wait(Until.hasObject(By.res(packageName, "inbox_connect")), 15000))
                assertFalse(device.hasObject(By.res(packageName, "friend_photo_send")))
                assertEquals(before, history.load(owner))
            }
        } finally {
            flow.undo(operationId)
        }
    }

    @Test fun unavailablePhotoCannotBeSentFromAnOpenSelection() = withWithdrawalFriend { store, _, name, removePhoto ->
        val owner = store.ownerId()
        val history = EncryptedLedgerStore(context)
        val before = history.load(owner)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            openWithdrawalSelection(name)
            activity.onActivity { screen ->
                // The rendered selection still exists when Send is tapped.
                removePhoto()
                assertTrue(screen.findViewById<android.view.View>(R.id.friend_photo_send).performClick())
            }
            assertTrue(device.wait(Until.hasObject(By.text("No pending photos")), 15000))
            assertFalse(device.hasObject(By.res(packageName, "friend_photo_send")))
            assertEquals(before, history.load(owner))
        }
    }

    @Test fun editedPhotoRequiresReselectionBeforeNativeShare() = withWithdrawalFriendPhoto { store, friendId, name, uri, remove ->
        val owner = store.ownerId()
        val history = EncryptedLedgerStore(context)
        val before = history.load(owner)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            openWithdrawalSelection(name)
            activity.onActivity { screen ->
                editFictionalPhotoInPlace(uri)
                assertTrue(screen.findViewById<View>(R.id.friend_photo_send).performClick())
            }
            assertTrue("Edited photo does not launch the chooser", device.wait(Until.hasObject(
                By.textContains(context.getString(R.string.inbox_send_failed))), 15000))
            assertEquals(before, history.load(owner))
            val photo = requireNotNull(device.wait(Until.findObject(By.res(packageName, "friend_photo_check")), 15000))
            assertFalse("The replacement revision needs a new selection", photo.isChecked)
            click("friend_photo_preview")
            assertTrue(device.wait(Until.gone(By.res(packageName, "friend_photo_check")), 15000))
            device.pressBack()
            assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_check").checked(false)), 15000))
            click("friend_photo_check")
            click("friend_photo_send")
            assertTrue("Unchanged revision opens the system chooser", device.wait(Until.gone(By.pkg(packageName).depth(0)), 10000))
            device.pressBack()
            val entry = history.load(owner).entries.single { it.recipientId == friendId }
            assertEquals(ContentUris.parseId(uri), ContentUris.parseId(Uri.parse(entry.photo.mediaId)))
            click("friend_photo_undo")
            assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_check")), 15000))
            if (device.hasObject(By.res(packageName, "friend_photo_check").checked(false))) click("friend_photo_check")
            activity.onActivity { screen ->
                remove()
                assertTrue(screen.findViewById<View>(R.id.friend_photo_send).performClick())
            }
            assertTrue(device.wait(Until.hasObject(By.text("No pending photos")), 15000))
            assertFalse(device.hasObject(By.res(packageName, "friend_photo_send").enabled(true)))
            assertEquals(before, history.load(owner))
        }
    }

    @Test fun mixedSelectionRetriesOnlyTheUnchangedPhoto() {
        requirePreviewEmulator()
        withWithdrawalFriendPhotos(2) { store, friendId, name, photos, remove ->
            val (changed, unchanged) = photos
            val owner = store.ownerId()
            val history = EncryptedLedgerStore(context)
            val before = history.load(owner)
            val checks = By.res(packageName, "friend_photo_check")
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    openWithdrawalSelection(name, count = 2)
                    activity.onActivity { screen ->
                        editFictionalPhotoInPlace(changed)
                        assertTrue(screen.findViewById<View>(R.id.friend_photo_send).performClick())
                    }
                    assertTrue(device.wait(Until.hasObject(By.textContains(context.getString(R.string.inbox_send_failed))), 15000))
                    assertEquals("No partial handoff on the first Send", before, history.load(owner))
                    assertTrue(device.hasObject(By.text("Send 1 photo").enabled(true)))
                    assertEquals(listOf(false, true), device.findObjects(checks).map { it.isChecked }.sorted())

                    click("friend_inspect_selection")
                    assertTrue(device.wait(Until.hasObject(By.text(context.getString(R.string.friend_back_to_tab))), 5000))
                    assertTrue(device.findObjects(checks).single().isChecked)
                    click("friend_photo_preview")
                    assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 15000))
                    click("friend_photo_send")
                    assertTrue("System chooser opens for the valid selection", device.wait(Until.gone(By.pkg(packageName).depth(0)), 10000))
                    device.pressBack()
                    assertTrue(device.wait(Until.hasObject(By.res(packageName, "friend_photo_undo").enabled(true)), 15000))
                    val afterCancel = history.load(owner)
                    val entry = (afterCancel.entries - before.entries.toSet()).single()
                    val operation = (afterCancel.operations - before.operations.toSet()).single()
                    assertEquals(friendId, entry.recipientId)
                    assertEquals(setOf(entry.photo), operation.photos)
                    assertEquals(ContentUris.parseId(unchanged), ContentUris.parseId(Uri.parse(entry.photo.mediaId)))
                    click("friend_photo_undo")
                    assertTrue(device.wait(Until.hasObject(By.text("2 pending photos")), 15000))
                    assertEquals(before, history.load(owner))
                    assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo").enabled(true)), 15000))

                    requireNotNull(device.wait(Until.findObject(By.res(packageName, "friend_photo_check").checked(false)), 5000)).click()
                    assertTrue(device.wait(Until.hasObject(By.text("Send 2 photos").enabled(true)), 5000))
                    activity.onActivity { screen ->
                        remove(changed)
                        assertTrue(screen.findViewById<View>(R.id.friend_photo_send).performClick())
                    }
                    assertTrue(device.wait(Until.hasObject(By.text("1 pending photo")), 15000))
                    assertTrue(device.hasObject(By.text("Send 1 photo").enabled(true)))
                    assertTrue(device.findObjects(checks).single().isChecked)
                    assertEquals("No partial handoff after deletion", before, history.load(owner))
                }
            } finally {
                val flow = ShareFlow(owner, history)
                history.load(owner).operations.filter { it.recipientId == friendId && it !in before.operations }
                    .forEach { flow.undo(it.id) }
            }
        }
    }

    @Test fun withdrawnFriendClearsAnOpenPhotoSuggestion() = withWithdrawalFriend { store, friendId, name, _ ->
        ActivityScenario.launch(MainActivity::class.java).use {
            openWithdrawalSelection(name)
            click("friend_photo_preview")
            assertTrue(device.wait(Until.hasObject(By.text("Find faces").enabled(true)), 15000))
            store.remove(friendId)
            assertTrue("The open suggestion must clear after reference withdrawal",
                device.wait(Until.hasObject(By.text("This friend's photo suggestion is no longer available.")), 10000))
            assertTrue(device.hasObject(By.text("Find faces").enabled(false)))
        }
    }

    private fun openWithdrawalSelection(name: String, count: Int = 1) {
        if (!device.hasObject(By.textStartsWith(name))) click("people_tab")
        val row = name + "\n" + context.resources.getQuantityString(R.plurals.inbox_ready_count, count, count)
        requireNotNull(device.wait(Until.findObject(By.text(row)), 60000)).click()
        val send = context.resources.getQuantityString(R.plurals.friend_send_count, count, count)
        assertTrue(device.wait(Until.hasObject(By.text(send).enabled(true)), 15000))
    }

    private fun withWithdrawalFriend(block: (PairedFriendStore, String, String, () -> Unit) -> Unit) =
        withWithdrawalFriendPhoto { store, friendId, name, _, remove -> block(store, friendId, name, remove) }

    private fun withWithdrawalFriendPhoto(block: (PairedFriendStore, String, String, Uri, () -> Unit) -> Unit) =
        withWithdrawalFriendPhotos(1) { store, friendId, name, photos, remove ->
            val photo = photos.single()
            block(store, friendId, name, photo) { remove(photo) }
        }

    private fun withWithdrawalFriendPhotos(count: Int, block: (PairedFriendStore, String, String, List<Uri>, (Uri) -> Unit) -> Unit) {
        val store = PairedFriendStore(context)
        val namespace = "testWithdrawalFixture"
        val sender = PairedFriendStore(context, namespace)
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val portrait = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val name = "Withdrawal · test portrait"
        val uris = mutableListOf<Uri>()
        var friendId: String? = null
        try {
            val reference = requireNotNull(OpenCvFaceAnalyzer.get(context).analyzeSingleFace(portrait))
            val reply = sender.makeReply(store.createInvitation(), name, reference.embedding)
            val friend = store.accept(reply, FriendExchange.compareCode(reply))
            friendId = friend.id
            repeat(count) { uris.add(insertPhoto(portrait)) }
            instrumentation.uiAutomation.grantRuntimePermission(packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            block(store, friend.id, name, uris.toList()) { photo ->
                assertEquals(1, context.contentResolver.delete(photo, null, null))
                uris.remove(photo)
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            friendId?.let(store::remove)
            PairedFriendTestDevices.clear(context, namespace)
            context.getSharedPreferences("MainActivity", 0).edit()
                .putBoolean("has-local-friends", store.revisions().isNotEmpty()).commit()
            portrait.recycle()
            group.recycle()
        }
    }

    private fun editFictionalPhotoInPlace(uri: Uri) {
        val resolver = context.contentResolver
        val edited = requireNotNull(resolver.openInputStream(uri)).use {
            val original = requireNotNull(BitmapFactory.decodeStream(it))
            try { requireNotNull(original.copy(Bitmap.Config.ARGB_8888, true)) }
            finally { original.recycle() }
        }
        try {
            edited.setPixel(0, 0, edited.getPixel(0, 0) xor 0x00ffffff)
            requireNotNull(resolver.openOutputStream(uri, "wt")).use {
                check(edited.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { edited.recycle() }
    }

    @Test
    @SdkSuppress(minSdkVersion = 34)
    fun foregroundCacheRespectsPhotoBytesPermissionsReferencesAndHistory() {
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val left = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val right = Bitmap.createBitmap(group, group.width / 2, 0, group.width / 2, group.height)
        val uris = mutableListOf<Uri>()
        try {
            val engine = OpenCvFaceAnalyzer.get(context)
            val leftReference = FriendReference("left", requireNotNull(engine.analyzeSingleFace(left)).embedding)
            val rightReference = FriendReference("right", requireNotNull(engine.analyzeSingleFace(right)).embedding)
            val references = listOf(leftReference, rightReference)
            val policy = FaceMatchingPolicy(.70, .08)
            val ledger = ShareLedger("owner")
            val calls = AtomicInteger()
            AndroidGalleryMatcher(context) { bitmap -> calls.incrementAndGet(); engine.analyze(bitmap) }.use { matcher ->
                fun scan(approved: List<FriendReference> = references, version: String = "first"): GalleryMatchOutcome {
                    val received = CountDownLatch(1)
                    var outcome: GalleryMatchOutcome? = null
                    matcher.scan("owner", approved, policy, ledger, version, { version }) { outcome = it; received.countDown() }
                    assertTrue("Gallery scan completed", received.await(60, TimeUnit.SECONDS))
                    return requireNotNull(outcome)
                }
                assertEquals(GalleryMatchFailure.NO_ACCESS, (scan() as? GalleryMatchOutcome.Failure)?.reason)
                instrumentation.uiAutomation.grantRuntimePermission(packageName, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                val groupUri = insertPhoto(group).also(uris::add)
                val editableUri = insertPhoto(left).also(uris::add)
                val started = SystemClock.elapsedRealtime()
                val cold = (scan() as GalleryMatchOutcome.Success).result
                val coldMillis = SystemClock.elapsedRealtime() - started
                assertEquals(2, cold.scannedCount)
                assertEquals(2, calls.get())
                assertEquals(2, cold.pendingByFriend.getValue("left").size)
                val groupRevision = cold.pendingByFriend.getValue("right").single().photo
                assertTrue(cold.pendingByFriend.getValue("left").any { it.photo == groupRevision })
                ledger.markShared("owner", "left", listOf(groupRevision), "synthetic-share", Instant.EPOCH)
                val repeatedStarted = SystemClock.elapsedRealtime()
                val repeated = (scan() as GalleryMatchOutcome.Success).result
                val repeatedMillis = SystemClock.elapsedRealtime() - repeatedStarted
                assertEquals("Unchanged photos must skip inference", 2, calls.get())
                assertEquals(1, repeated.pendingByFriend.getValue("left").size)
                assertEquals(groupRevision, repeated.pendingByFriend.getValue("right").single().photo)
                instrumentation.sendStatus(2, Bundle().apply {
                    putString("photo_mitra_scan", "2 synthetic photos: cold ${coldMillis} ms / 2 inference calls, repeat ${repeatedMillis} ms / 0 inference calls")
                })

                val newUri = insertPhoto(right).also(uris::add)
                val added = (scan() as GalleryMatchOutcome.Success).result
                assertEquals(3, calls.get())
                assertTrue(added.pendingByFriend.getValue("right").any { ContentUris.parseId(it.uri) == ContentUris.parseId(newUri) })
                val resolver = context.contentResolver
                assertEquals(1, resolver.update(editableUri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }, null, null))
                requireNotNull(resolver.openOutputStream(editableUri, "wt")).use {
                    check(right.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                assertEquals(1, resolver.update(editableUri, ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
                val edited = (scan() as GalleryMatchOutcome.Success).result
                assertEquals("The published edit should be readable", 0, edited.unavailableCount)
                assertEquals(4, calls.get())
                assertTrue(edited.pendingByFriend["left"].isNullOrEmpty())
                assertTrue(edited.pendingByFriend.getValue("right").any { ContentUris.parseId(it.uri) == ContentUris.parseId(editableUri) })
                assertEquals(1, context.contentResolver.delete(groupUri, null, null))
                uris.remove(groupUri)
                val deleted = (scan() as GalleryMatchOutcome.Success).result
                assertEquals(4, calls.get())
                assertEquals(2, deleted.scannedCount)
                assertFalse(deleted.pendingByFriend.values.flatten().any { it.photo == groupRevision })

                instrumentation.uiAutomation.grantRuntimePermission(packageName, Manifest.permission.READ_MEDIA_IMAGES)
                assertEquals(2, (scan() as GalleryMatchOutcome.Success).result.scannedCount)
                assertEquals("Access scope changed", 6, calls.get())
                val changed = (scan(listOf(rightReference), "right-only") as GalleryMatchOutcome.Success).result
                assertEquals("Approved references changed", 8, calls.get())
                assertEquals(setOf("right"), changed.pendingByFriend.keys)
                val ambiguous = (scan(listOf(rightReference, FriendReference("alias", rightReference.embedding)), "tie")
                    as GalleryMatchOutcome.Success).result
                assertEquals(2, ambiguous.reviewRequired.size)
                assertTrue("Tied references must stay out of automatic selection", ambiguous.pendingByFriend.isEmpty())
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            left.recycle()
            right.recycle()
            group.recycle()
        }
    }

    @Test fun changedFriendOrReplacedImageInvalidatesAPreviouslyMatchedPhoto() {
        val group = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val portrait = Bitmap.createBitmap(group, 0, 0, group.width / 2, group.height)
        val uri = insertPhoto(portrait)
        try {
            instrumentation.uiAutomation.grantRuntimePermission(packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            val reference = requireNotNull(OpenCvFaceAnalyzer.get(context).analyzeSingleFace(portrait))
            AndroidGalleryMatcher(context).use { matcher ->
                val received = CountDownLatch(1)
                var outcome: GalleryMatchOutcome? = null
                matcher.scan("owner", listOf(FriendReference("friend", reference.embedding)), FaceMatchingPolicy(.70, .08),
                    ShareLedger("owner"), "first", { "first" }) { outcome = it; received.countDown() }
                assertTrue(received.await(60, TimeUnit.SECONDS))
                val matched = (outcome as GalleryMatchOutcome.Success).result.pendingByFriend.getValue("friend")
                    .single { ContentUris.parseId(it.uri) == ContentUris.parseId(uri) }
                assertTrue(matcher.revalidate(matched, "first") { "first" })
                assertFalse("Recipient's approved reference changed", matcher.revalidate(matched, "first") { "second" })
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                    check(group.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
                assertFalse("Same media URI now contains a different photo", matcher.revalidate(matched, "first") { "first" })
            }
        } finally { context.contentResolver.delete(uri, null, null); portrait.recycle(); group.recycle() }
    }

    @Test fun matchedFriendPhotosCanBeReviewedSharedAndRestored() {
        val arguments = InstrumentationRegistry.getArguments()
        val preview = arguments.getString("keepSyntheticPreview") == "true"
        val hostPhase = arguments.getString("shareLifecycleFixture")
        val hostFixture = File(context.cacheDir, "share-lifecycle-fixture")
        if (preview || hostPhase != null) requirePreviewEmulator()
        val receiver = PairedFriendStore(context)
        if (hostPhase == "cleanup") {
            val (friendId, urls) = hostFixture.readLines().let { it.first() to it.drop(1) }
            val owner = receiver.ownerId()
            val history = EncryptedLedgerStore(context)
            try {
                assertTrue(history.load(owner).entries.none { it.recipientId == friendId })
            } finally {
                val flow = ShareFlow(owner, history)
                history.load(owner).operations.filter { it.recipientId == friendId }.forEach { flow.undo(it.id) }
                urls.forEach { context.contentResolver.delete(Uri.parse(it), null, null) }
                receiver.remove(friendId)
                PairedFriendTestDevices.clear(context, "testFriendJourney")
                assertTrue(hostFixture.delete())
            }
            return
        }
        if (hostPhase != null) check(hostPhase in setOf("keep", "selected") && !hostFixture.exists())
        val sender = PairedFriendStore(context, "testFriendJourney")
        val friendName = "John · test portrait"
        val fixture = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val portrait = Bitmap.createBitmap(fixture, 0, 0, fixture.width / 2, fixture.height)
        val other = Bitmap.createBitmap(fixture, fixture.width / 2, 0, fixture.width / 2, fixture.height)
        val uris = mutableListOf<Uri>()
        var friendId: String? = null
        var verified = false
        try {
            val reference = requireNotNull(OpenCvFaceAnalyzer.get(context).analyzeSingleFace(portrait))
            val reply = sender.makeReply(receiver.createInvitation(), friendName, reference.embedding)
            friendId = receiver.accept(reply, FriendExchange.compareCode(reply)).id
            if (hostPhase == "selected") {
                // Media is inserted separately by shell so the app never owns either permission fixture.
                hostFixture.writeText(requireNotNull(friendId))
                verified = true
                return
            }
            uris.add(insertPhoto(fixture))
            uris.add(insertPhoto(portrait))
            uris.add(insertPhoto(other))
            instrumentation.uiAutomation.grantRuntimePermission(packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                if (!device.hasObject(By.textStartsWith(friendName))) click("people_tab")
                val readyRow = friendName + "\n" + context.resources.getQuantityString(R.plurals.inbox_ready_count, 2, 2)
                requireNotNull(device.wait(Until.findObject(By.text(readyRow)), 60000)) { "Friend scan did not settle with two matches" }.click()
                assertTrue("Matched group and individual portrait", device.wait(Until.hasObject(By.text("Send 2 photos")), 60000))
                assertTrue(device.wait(androidx.test.uiautomator.Condition<UiDevice, Boolean> {
                    var loaded = false
                    activity.onActivity { main -> loaded = main.findViewById<ImageView>(R.id.friend_photo_preview)?.drawable != null }
                    loaded
                }, 10000))
                screenshot("friend-matches")
                click("friend_photo_check")
                assertTrue(device.wait(Until.hasObject(By.text("Send 1 photo")), 5000))
                activity.recreate()
                assertTrue("One deliberate selection survives rotation", device.wait(Until.hasObject(By.text("Send 1 photo")), 60000))
                click("friend_photo_send")
                assertTrue("System chooser opens", device.wait(Until.gone(By.pkg(packageName).depth(0)), 10000))
                if (hostPhase == "keep") {
                    try {
                        device.setOrientationLeft()
                        assertTrue("System chooser remains after rotation",
                            device.wait(Until.gone(By.pkg(packageName).depth(0)), 10000))
                        device.pressBack()
                        assertTrue("Original friend and Undo return in landscape",
                            device.wait(Until.hasObject(By.res(packageName, "friend_photo_undo").enabled(true)), 60000))
                    } finally {
                        device.setOrientationNatural()
                        device.unfreezeRotation()
                    }
                } else device.pressBack()
                assertTrue("Second photo remains pending", device.wait(Until.hasObject(By.text("1 pending photo")), 60000))
                val history = EncryptedLedgerStore(context).load(receiver.ownerId())
                assertEquals(1, history.entries.count { it.recipientId == friendId })
                activity.moveToState(Lifecycle.State.CREATED)
                uris.add(insertPhoto(portrait))
                activity.moveToState(Lifecycle.State.RESUMED)
                assertTrue("A new photo appears and the shared revision stays hidden",
                    device.wait(Until.hasObject(By.text("2 pending photos")), 60000))
                click("friend_photo_undo")
                assertTrue("Undo returns the original selection to pending", device.wait(Until.hasObject(By.text("3 pending photos")), 60000))
                assertTrue(EncryptedLedgerStore(context).load(receiver.ownerId()).entries.none { it.recipientId == friendId })
            }
            if (hostPhase == "keep") {
                hostFixture.writeText((listOf(requireNotNull(friendId)) + uris.map(Uri::toString)).joinToString("\n"))
            }
            verified = true
        } finally {
            if ((!preview && hostPhase !in setOf("keep", "selected")) || !verified) {
                uris.forEach { context.contentResolver.delete(it, null, null) }
                friendId?.let(receiver::remove)
                PairedFriendTestDevices.clear(context, "testFriendJourney")
                context.getSharedPreferences("MainActivity", 0).edit().putBoolean("has-local-friends", receiver.revisions().isNotEmpty()).commit()
            }
            portrait.recycle()
            other.recycle()
            fixture.recycle()
        }
    }

    /** Observe aggregate process counters only. Never open a non-fixture image. */
    @Test fun boundedMixedGalleryProbe() {
        requirePreviewEmulator()
        fun counter(file: String, field: String) = runCatching {
            File("/proc/self/$file").useLines { lines ->
                lines.first { it.startsWith("$field:") }.substringAfter(':').trim().substringBefore(' ').toLong()
            }
        }.getOrNull()
        fun cacheBytes() = context.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        val image = instrumentation.context.assets.open("fictional_faces.png").use { requireNotNull(BitmapFactory.decodeStream(it)) }
        val left = Bitmap.createBitmap(image, 0, 0, image.width / 2, image.height)
        val right = Bitmap.createBitmap(image, image.width / 2, 0, image.width / 2, image.height)
        val uris = mutableListOf<Uri>()
        try {
            val engine = OpenCvFaceAnalyzer.get(context)
            val other = requireNotNull(engine.analyzeSingleFace(right)).embedding
            val references = listOf(FriendReference("left", requireNotNull(engine.analyzeSingleFace(left)).embedding),
                FriendReference("right", other), FriendReference("ambiguous", other))
            val groups = InstrumentationRegistry.getArguments().getString("probeGroups")?.toInt() ?: 1
            require(groups in 1..16)
            repeat(groups) { for (fixture in listOf(image, left, right)) uris.add(insertPhoto(fixture)) }
            uris.add(insertPhoto(image))
            requireNotNull(context.contentResolver.openOutputStream(uris.last(), "wt")).use {
                it.write(byteArrayOf(0, 1, 2, 3))
            }
            val ids = uris.map(ContentUris::parseId).toSet()
            val policy = FaceMatchingPolicy(.70, .08)
            val calls = AtomicInteger()
            val ledger = ShareLedger("owner")
            val cancelling = CountDownLatch(1)
            AndroidGalleryMatcher(context, pageSize = if (groups == 1) 2 else 32) { bitmap ->
                check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
                if (calls.incrementAndGet() > groups * 3) cancelling.countDown()
                engine.analyze(bitmap)
            }.use { matcher ->
                repeat(2) { pass ->
                    val done = CountDownLatch(1)
                    var result: GalleryMatchOutcome? = null
                    val before = cacheBytes()
                    val priorCalls = calls.get()
                    var firstMs = -1L
                    val reads = counter("io", "syscr")
                    val start = SystemClock.elapsedRealtime()
                    matcher.scan("owner", references, policy, ledger, "probe", { "probe" },
                        photoAllowed = { ContentUris.parseId(it) in ids }, onBatch = { batch ->
                            check(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())
                            if (firstMs < 0 && (batch.pendingByFriend.isNotEmpty() || batch.reviewByFriend.isNotEmpty()))
                                firstMs = SystemClock.elapsedRealtime() - start
                        }) { result = it; done.countDown() }
                    assertTrue(done.await(45, TimeUnit.SECONDS))
                    val ms = SystemClock.elapsedRealtime() - start
                    val delta = reads?.let { previous -> counter("io", "syscr")?.minus(previous) }
                    val rows = (result as GalleryMatchOutcome.Success).result
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString("mixed_probe", "size=${uris.size} pass=$pass firstMs=$firstMs ms=$ms calls=${calls.get()-priorCalls} skipped=${rows.unavailableCount} syscr=$delta highKiB=${counter("status", "VmHWM")} cacheDelta=${cacheBytes()-before}")
                    })
                    assertTrue(firstMs in 0..ms)
                    assertEquals(uris.size, rows.scannedCount)
                    assertEquals(1, rows.unavailableCount)
                    assertEquals(groups * 3, calls.get())
                    assertEquals(setOf("left"), rows.pendingByFriend.keys)
                    // One tied face sends the entire group photo to manual review, including left.
                    assertEquals(uris.filterIndexed { i, _ -> i % 3 == 1 }.map { requireNotNull(it.lastPathSegment) }.sorted(),
                        rows.pendingByFriend.getValue("left").map { requireNotNull(it.uri.lastPathSegment) }.sorted())
                    assertEquals(mapOf("left" to groups, "right" to groups * 2, "ambiguous" to groups * 2),
                        rows.reviewByFriend.mapValues { it.value.size })
                    assertTrue(rows.reviewByFriend.values.all { queue -> queue.any { it.uri.lastPathSegment == uris[0].lastPathSegment } })
                }
                if (groups > 1) {
                    val done = CountDownLatch(1)
                    var cancelled: GalleryMatchOutcome? = null
                    val job = matcher.scan("owner", references, policy, ledger, "interrupt", { "interrupt" },
                        photoAllowed = { ContentUris.parseId(it) in ids }) { cancelled = it; done.countDown() }
                    assertTrue(cancelling.await(10, TimeUnit.SECONDS))
                    val start = SystemClock.elapsedRealtime()
                    job.cancel()
                    assertTrue(done.await(10, TimeUnit.SECONDS))
                    val elapsed = SystemClock.elapsedRealtime() - start
                    assertEquals(GalleryMatchFailure.CANCELLED, (cancelled as? GalleryMatchOutcome.Failure)?.reason)
                    instrumentation.sendStatus(2, Bundle().apply {
                        putString("mixed_probe", "cancelMs=$elapsed interruptedCalls=${calls.get()-groups*3}")
                    })
                }
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            listOf(left, right, image).forEach(Bitmap::recycle)
        }
    }

    private fun requirePreviewEmulator() {
        check(Build.FINGERPRINT.contains("generic") || Build.HARDWARE.startsWith("ranchu"))
        val avd = instrumentation.uiAutomation.executeShellCommand("getprop ro.boot.qemu.avd_name")
        val name = android.os.ParcelFileDescriptor.AutoCloseInputStream(avd).bufferedReader().use { it.readText().trim() }
        check(name == "PhotoFriends_UI")
    }

    private fun insertPhoto(bitmap: Bitmap): Uri {
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "fictional-friend-${UUID.randomUUID()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    private fun click(id: String) {
        val item = requireNotNull(device.wait(Until.findObject(By.res(packageName, id).enabled(true)), 15000)) { "Missing action: " + id }
        item.click()
    }

    private fun screenshot(name: String) {
        device.waitForIdle()
        assertTrue(device.takeScreenshot(File(context.cacheDir, name + ".png")))
    }
}
