package org.jeelunbound.photofriends.pairing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.math.BigInteger
import java.security.SecureRandom
import java.time.Instant
import java.util.UUID
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder
import org.web3j.utils.Numeric
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WalletPairingTest {
    @Test fun walletProofBindsTheActualKeystoreSenderAndSurvivesReopen() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val seed = UUID.randomUUID().toString().replace("-", "")
        val aName = "testWalletReceiver" + seed
        val bName = "testWalletSender" + seed
        try {
            val a = PairedFriendStore(context, aName)
            val b = PairedFriendStore(context, bName)
            val face = FaceEmbedding(OpenCvFaceAnalyzer.MODEL_VERSION, FloatArray(128) { if (it == 3) 1f else 0f })
            val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
            val wallet = try { ECKeyPair.create(BigInteger(1, bytes)) } finally { bytes.fill(0) }
            val address = "0x" + Keys.getAddress(wallet.publicKey)
            fun proof(device: String, signer: ECKeyPair = wallet): EthereumDeviceProof {
                val nonce = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
                val challenge = EthereumIdentity.challenge("0x" + Keys.getAddress(signer.publicKey), device, nonce, Instant.now())
                val signed = Sign.signMessage(StructuredDataEncoder(challenge.typedDataJson).hashStructuredData(), signer, false)
                return EthereumDeviceProof.from(challenge, Numeric.toHexString(signed.r + signed.s + signed.v), Instant.now())
            }
            val invite = a.createInvitation()
            assertThrows(Exception::class.java) { b.makeReply(invite, "Wrong device", face, proof(a.ownerId())) }
            val reply = b.makeReply(invite, "Wallet friend", face, proof(b.ownerId()))
            assertEquals(address, a.inspect(reply).walletAddress)
            val friend = a.accept(reply, FriendExchange.compareCode(reply))
            assertEquals(b.ownerId(), friend.id)
            assertEquals(address, friend.walletAddress)
            assertEquals(address, PairedFriendStore(context, aName).friends().single().walletAddress)
            assertThrows(Exception::class.java) { a.accept(reply, FriendExchange.compareCode(reply)) }
            val downgrade = b.makeReply(a.createInvitation(), "Proof removed", face)
            assertThrows(Exception::class.java) { a.accept(downgrade, FriendExchange.compareCode(downgrade)) }
            assertEquals(address, a.friends().single().walletAddress)
            val fresh = b.makeReply(a.createInvitation(), "Updated reference", face, proof(b.ownerId()))
            assertEquals(address, a.accept(fresh, FriendExchange.compareCode(fresh)).walletAddress)
            val changedWallet = ECKeyPair.create(BigInteger(255, SecureRandom()).add(BigInteger.ONE))
            val changed = b.makeReply(a.createInvitation(), "Changed wallet", face, proof(b.ownerId(), changedWallet))
            assertThrows(Exception::class.java) { a.accept(changed, FriendExchange.compareCode(changed)) }
            assertThrows(Exception::class.java) { a.accept(changed, FriendExchange.compareCode(changed), "0x" + "1".repeat(40)) }
            assertEquals("0x" + Keys.getAddress(changedWallet.publicKey),
                a.accept(changed, FriendExchange.compareCode(changed), address).walletAddress)
        } finally {
            PairedFriendTestDevices.clear(context, aName)
            PairedFriendTestDevices.clear(context, bName)
        }
    }
}
