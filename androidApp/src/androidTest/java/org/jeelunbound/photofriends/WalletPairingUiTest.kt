package org.jeelunbound.photofriends

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentValues
import android.content.Intent
import android.content.IntentFilter
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import java.io.File
import java.math.BigInteger
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.pairing.*
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.web3j.crypto.*
import org.web3j.utils.Numeric
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletPairingUiTest {
    @Test fun walletIsVisibleBeforeTheRealApprovalAction() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val senderName = "testWalletScreen" + UUID.randomUUID().toString().replace("-", "")
        val receiver = PairedFriendStore(context)
        val sender = PairedFriendStore(context, senderName)
        val random = ByteArray(32).also(SecureRandom()::nextBytes)
        val key = try { ECKeyPair.create(BigInteger(1, random)) } finally { random.fill(0) }
        val address = "0x" + Keys.getAddress(key.publicKey)
        val request = EthereumIdentity.challenge(address, sender.ownerId(), "ab".repeat(32), Instant.now())
        val signed = Sign.signMessage(StructuredDataEncoder(request.typedDataJson).hashStructuredData(), key, false)
        val proof = EthereumDeviceProof.from(request, Numeric.toHexString(signed.r + signed.s + signed.v), Instant.now())
        val face = FaceEmbedding(OpenCvFaceAnalyzer.MODEL_VERSION, FloatArray(128) { if (it == 2) 1f else 0f })
        val reply = sender.makeReply(receiver.createInvitation(), "Wallet test friend", face, proof)
        val resolver = context.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "wallet-test-" + UUID.randomUUID() + ".pmr")
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
        }))
        var monitor: Instrumentation.ActivityMonitor? = null
        try {
            requireNotNull(resolver.openOutputStream(uri)).use { it.write(reply) }
            val filter = IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); addDataType("*/*") }
            monitor = instrumentation.addMonitor(filter, Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri)), true)
            ActivityScenario.launch(FriendPairingActivity::class.java).use {
                requireNotNull(device.wait(Until.findObject(By.text("Open a friend’s reply")), 5000)).click()
                assertTrue(device.wait(Until.hasObject(By.textContains("Wallet signature checked")), 15000))
                assertTrue(device.hasObject(By.textContains(address)))
                assertFalse(receiver.friends().any { it.id == sender.ownerId() })
                assertTrue(device.takeScreenshot(File(context.cacheDir, "wallet-pairing-approval.png")))
                UiScrollable(UiSelector().className("android.widget.ScrollView")).scrollIntoView(UiSelector().text("Codes match · Add friend"))
                requireNotNull(device.wait(Until.findObject(By.text("Codes match · Add friend")), 5000)).click()
                assertTrue(device.wait(Until.hasObject(By.textContains("Wallet test friend is ready")), 15000))
                assertEquals(address, receiver.friends().single { it.id == sender.ownerId() }.walletAddress)
                assertTrue(requireNotNull(monitor).hits > 0)
            }
            requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(sender.createInvitation()) }
            ActivityScenario.launch(FriendPairingActivity::class.java).use {
                requireNotNull(device.wait(Until.findObject(By.text("Open a friend’s invitation")), 5000)).click()
                UiScrollable(UiSelector().className("android.widget.ScrollView")).scrollIntoView(UiSelector().text("The invitation codes match"))
                requireNotNull(device.wait(Until.findObject(By.text("The invitation codes match")), 5000)).click()
                UiScrollable(UiSelector().className("android.widget.ScrollView"))
                    .scrollIntoView(UiSelector().resourceId(context.packageName + ":id/pair_include_wallet"))
                val consent = requireNotNull(device.wait(Until.findObject(By.res(context.packageName, "pair_include_wallet")), 5000))
                assertFalse("Wallet sharing always starts as a separate opt-in", consent.isChecked)
                assertTrue(device.takeScreenshot(File(context.cacheDir, "wallet-pairing-consent.png")))
            }
        } finally {
            monitor?.let(instrumentation::removeMonitor)
            resolver.delete(uri, null, null)
            receiver.remove(sender.ownerId())
            PairedFriendTestDevices.clear(context, senderName)
        }
    }
}
