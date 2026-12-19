package org.jeelunbound.photofriends.ethereum

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.SignupActivity
import org.jeelunbound.photofriends.WalletSignatureCallbackActivity
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.SignupKind
import org.jeelunbound.photofriends.auth.SignupOutcome
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.junit.Assume.assumeTrue
import org.jeelunbound.photofriends.core.EthereumIdentity
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder
import org.web3j.utils.Numeric
import java.math.BigInteger
import java.security.SecureRandom
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EthereumIdentityStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun key(): ECKeyPair {
        // Disposable random test key exists only in memory. Never a user's wallet.
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return try { ECKeyPair.create(BigInteger(1, bytes)) } finally { bytes.fill(0) }
    }
    private fun address(key: ECKeyPair) = "0x" + Keys.getAddress(key.publicKey)
    private fun sign(key: ECKeyPair, json: String): String {
        val data = Sign.signMessage(StructuredDataEncoder(json).hashStructuredData(), key, false)
        return Numeric.toHexString(data.r + data.s + data.v)
    }

    @Test fun exactWalletSignatureSurvivesRestartAndChallengeIsConsumed() {
        val store = EthereumIdentityStore(context)
        store.clear()
        try {
            val wallet = key()
            val challenge = store.create(address(wallet))
            assertEquals(challenge.typedDataJson, EthereumIdentityStore(context).pending()!!.typedDataJson)
            val signature = sign(wallet, challenge.typedDataJson)
            assertEquals(address(wallet), store.verify(signature))
            assertEquals(address(wallet), EthereumIdentityStore(context).pairingProof().walletAddress)
            assertNull(EthereumIdentityStore(context).pending())
            assertEquals(address(wallet), store.read().getJSONObject("verified").getString("wallet"))
            assertThrows(Exception::class.java) { store.verify(signature) }
            assertFalse(store.read().toString().contains("face"))
            store.clear()
            assertEquals(0, store.read().length())
            assertThrows(Exception::class.java) { store.pairingProof() }
        } finally { store.clear() }
    }

    @Test fun replacementAndOtherWalletProofAreRejectedWithoutInventingALink() {
        val store = EthereumIdentityStore(context)
        store.clear()
        try {
            val wallet = key()
            val first = store.create(address(wallet))
            val previousSignature = sign(wallet, first.typedDataJson)
            val current = store.create(address(wallet))
            assertNotEquals(first.nonceHex, current.nonceHex)
            assertThrows(Exception::class.java) { store.verify(previousSignature) }
            assertThrows(Exception::class.java) { store.verify(sign(key(), current.typedDataJson)) }
            assertFalse(store.read().has("verified"))
            assertEquals(current.nonceHex, store.pending()!!.nonceHex)
        } finally { store.clear() }
    }
    @Test fun accountProofRequiresTheActiveAccountAndDeviceAndSupportsExplicitReplacement() {
        val gateway = FirebaseSignupGateway.get(context)
        assumeTrue(gateway.emulated)
        val fixture = requireNotNull(InstrumentationRegistry.getArguments().getString("walletFixture"))
        ActivityScenario.launch(SignupActivity::class.java).use { screen ->
            fun auth(expect: SignupKind, email: String? = null) {
                val done = CountDownLatch(1)
                var result: SignupKind? = null
                screen.onActivity { activity ->
                    val callback: (SignupOutcome) -> Unit = {
                        result = it.kind
                        done.countDown()
                    }
                    if (email == null) gateway.signOut(activity, callback)
                    else gateway.signInEmail(activity, email, "synthetic-fixture-password", callback)
                }
                assertTrue(done.await(15, TimeUnit.SECONDS))
                assertEquals(expect, result)
            }

            val firstEmail = "wallet-alpha-$fixture@example.invalid"
            val secondEmail = "wallet-bravo-$fixture@example.invalid"
            auth(SignupKind.SIGNED_OUT)
            auth(SignupKind.VERIFIED, firstEmail)
            val first = requireNotNull(gateway.verifiedAccess())
            val time = Instant.now()
            var now = time
            var device = PairedFriendStore(context).ownerId()
            val store = EthereumIdentityStore(context, first, { now }, { device })
            var secondUid: String? = null
            try {
                val original = key()
                val replacement = key()
                val challenge = store.create(address(original))
                assertNotNull(challenge.accountBinding)
                assertFalse(challenge.typedDataJson.contains(first.userId))
                val signature = sign(original, challenge.typedDataJson)
                val response = WalletSignatureResponse.parseJson(
                    """{"nonce":"${challenge.nonceHex}","signature":"$signature"}""".toByteArray()
                )
                response.requireCurrent(store)
                assertNull(store.verifiedAddress())
                assertThrows(IllegalArgumentException::class.java) {
                    store.verify(sign(replacement, challenge.typedDataJson), challenge.nonceHex)
                }
                device = "2".repeat(64)
                assertThrows(IllegalArgumentException::class.java) { store.verify(signature) }
                device = challenge.deviceKeyId
                now = challenge.expiresAt
                assertThrows(IllegalArgumentException::class.java) { store.verify(signature) }
                now = time
                val wrongBinding = EthereumIdentity.challenge(address(original), device, challenge.nonceHex,
                    time, "ab".repeat(32))
                assertThrows(IllegalArgumentException::class.java) {
                    store.verify(sign(original, wrongBinding.typedDataJson))
                }
                val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                val callback = Uri.Builder().scheme("photomitra").authority("wallet-signature").path("/callback")
                    .appendQueryParameter("nonce", response.nonce)
                    .appendQueryParameter("signature", response.signature).build()
                context.startActivity(Intent(Intent.ACTION_VIEW, callback, context, WalletSignatureCallbackActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                assertTrue(ui.wait(Until.hasObject(By.text("Optional wallet verification")), 10_000))
                val verifyId = context.packageName + ":id/eth_verify"
                UiScrollable(UiSelector().className("android.widget.ScrollView"))
                    .scrollIntoView(UiSelector().resourceId(verifyId))
                val verify = requireNotNull(ui.wait(Until.findObject(By.res(verifyId).enabled(true)), 5_000))
                assertNull(store.verifiedAddress())
                verify.click()
                assertTrue(ui.wait(Until.hasObject(By.text("Wallet linked on this phone")), 10_000))
                assertEquals(address(original), store.verifiedAddress())
                ui.pressBack()
                assertThrows(IllegalArgumentException::class.java) { store.verify(signature) }
                assertThrows(IllegalArgumentException::class.java) { store.pairingProof() }
                assertThrows(IllegalArgumentException::class.java) { store.create(address(replacement)) }
                val abandoned = store.create(address(replacement), approveReplacement = true)
                store.cancelPending()
                assertNull(store.pending())
                assertEquals(address(original), store.verifiedAddress())
                val changed = store.create(address(replacement), approveReplacement = true)
                assertNotEquals(abandoned.nonceHex, changed.nonceHex)
                assertEquals(address(original), store.verifiedAddress())
                assertEquals(address(replacement), store.verify(sign(replacement, changed.typedDataJson)))

                auth(SignupKind.SIGNED_OUT)
                auth(SignupKind.VERIFIED, secondEmail)
                val second = requireNotNull(gateway.verifiedAccess())
                secondUid = second.userId
                val otherStore = EthereumIdentityStore(context, second, { now }, { device })
                assertThrows(IllegalArgumentException::class.java) { store.verifiedAddress() }
                assertNull(otherStore.verifiedAddress())
                val own = otherStore.create(address(original))
                assertNotEquals(own.accountBinding, challenge.accountBinding)
                assertThrows(IllegalArgumentException::class.java) { response.requireCurrent(otherStore) }
                assertThrows(IllegalArgumentException::class.java) { otherStore.verify(signature) }
                otherStore.clear()

                auth(SignupKind.SIGNED_OUT)
                auth(SignupKind.VERIFIED, firstEmail)
                val recovered = EthereumIdentityStore(context, requireNotNull(gateway.verifiedAccess(first.userId)),
                    { now }, { device })
                assertEquals(address(replacement), recovered.verifiedAddress())
                device = "2".repeat(64)
                assertNull(recovered.verifiedAddress())
                val newDevice = recovered.create(address(original))
                assertNotEquals(changed.deviceKeyId, newDevice.deviceKeyId)
                assertThrows(IllegalArgumentException::class.java) {
                    recovered.verify(sign(replacement, changed.typedDataJson))
                }
                assertEquals(address(original), recovered.verify(sign(original, newDevice.typedDataJson)))
                recovered.clear()
                assertNull(recovered.verifiedAddress())
                assertNull(recovered.pending())
            } finally {
                EthereumIdentityStore.clearAccount(context, first.userId)
                secondUid?.let { EthereumIdentityStore.clearAccount(context, it) }
                auth(SignupKind.SIGNED_OUT)
            }
        }
    }

}
