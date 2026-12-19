package org.jeelunbound.photofriends.core

import java.math.BigInteger
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.web3j.crypto.ECKeyPair
import org.web3j.crypto.Keys
import org.web3j.crypto.Sign
import org.web3j.crypto.StructuredDataEncoder
import org.web3j.utils.Numeric

/** Fresh in-memory fixture keys only. Tests never print, serialize or persist private keys. */
class EthereumIdentityTest {
    private val issued = Instant.parse("2026-11-22T10:00:00Z")
    private val device = "ab".repeat(32)
    private val nonce = "cd".repeat(32)
    private fun wallet(key: ECKeyPair) = "0x" + Keys.getAddress(key.publicKey)
    private fun challenge(key: ECKeyPair) = EthereumIdentity.challenge(wallet(key), device, nonce, issued)
    private fun signature(key: ECKeyPair, request: EthereumIdentityChallenge): String {
        val signed = Sign.signTypedData(request.typedDataJson, key)
        return Numeric.toHexString(signed.r + signed.s + signed.v)
    }

    @Test fun encoderMatchesTheOfficialEthereumMailVector() {
        // https://github.com/ethereum/EIPs/blob/master/assets/eip-712/Example.js
        val json = """
            {"types":{"EIP712Domain":[{"name":"name","type":"string"},{"name":"version","type":"string"},{"name":"chainId","type":"uint256"},{"name":"verifyingContract","type":"address"}],"Person":[{"name":"name","type":"string"},{"name":"wallet","type":"address"}],"Mail":[{"name":"from","type":"Person"},{"name":"to","type":"Person"},{"name":"contents","type":"string"}]},"primaryType":"Mail","domain":{"name":"Ether Mail","version":"1","chainId":1,"verifyingContract":"0xCcCCccccCCCCcCCCCCCcCcCccCcCCCcCcccccccC"},"message":{"from":{"name":"Cow","wallet":"0xCD2a3d9F938E13CD947Ec05AbC7FE734Df8DD826"},"to":{"name":"Bob","wallet":"0xbBbBBBBbbBBBbbbBbbBbbbbBBbBbbbbBbBbbBBbB"},"contents":"Hello, Bob!"}}
        """.trimIndent()
        assertEquals("0xbe609aee343fb3c4b28e1df9e632fca64fcfaede20f02e86244efddf30957bd2",
            Numeric.toHexString(StructuredDataEncoder(json).hashStructuredData()))
    }

    @Test fun walletProofBindsExactlyTheRequestedDevice() {
        val key = Keys.createEcKeyPair()
        val request = challenge(key)
        val proof = EthereumIdentity.verify(request, signature(key, request), issued.plusSeconds(2))
        assertEquals(wallet(key), proof.walletAddress)
        assertEquals(device, proof.deviceKeyId)
        assertEquals("0x$nonce", proof.nonceHex)
        assertEquals(issued.plusSeconds(900), request.expiresAt)
        assertTrue(request.typedDataJson.contains("\"chainId\":\"11155111\""))
        assertFalse(proof.toString().contains(proof.walletAddress))
        assertFalse(request.toString().contains(device))
    }

    @Test fun anotherWalletCannotClaimTheRequestedAddress() {
        val request = challenge(Keys.createEcKeyPair())
        val wrong = signature(Keys.createEcKeyPair(), request)
        assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.verify(request, wrong, issued) }
    }

    @Test fun alteredNonceDeviceOrIssuanceInvalidatesTheProof() {
        val key = Keys.createEcKeyPair()
        val request = challenge(key)
        val proof = signature(key, request)
        for (altered in listOf(
            EthereumIdentity.challenge(wallet(key), device, "ef".repeat(32), issued),
            EthereumIdentity.challenge(wallet(key), "12".repeat(32), nonce, issued),
            EthereumIdentity.challenge(wallet(key), device, nonce, issued.plusSeconds(1)),
        )) assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.verify(altered, proof, issued.plusSeconds(2)) }
    }

    @Test fun futureAndExpiredRequestsFailAtTheBoundaries() {
        val key = Keys.createEcKeyPair()
        val request = challenge(key)
        val proof = signature(key, request)
        assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.verify(request, proof, issued.minusNanos(1)) }
        assertNotNull(EthereumIdentity.verify(request, proof, issued.plusSeconds(899)))
        assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.verify(request, proof, issued.plusSeconds(900)) }
    }

    @Test fun malformedAndMalleableSignaturesAreRejected() {
        val key = Keys.createEcKeyPair()
        val request = challenge(key)
        val valid = Numeric.hexStringToByteArray(signature(key, request))
        val curve = BigInteger("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141", 16)
        val highS = valid.copyOf()
        Numeric.toBytesPadded(curve - BigInteger(1, valid.copyOfRange(32, 64)), 32).copyInto(highS, 32)
        highS[64] = if (valid[64].toInt() == 27) 28 else 27
        val badV = valid.copyOf().apply { this[64] = 0 }
        val zeroR = valid.copyOf().apply { fill(0, 0, 32) }
        for (candidate in listOf("0x", "0x" + "f".repeat(1000), Numeric.toHexString(highS),
            Numeric.toHexString(badV), Numeric.toHexString(zeroR))) {
            assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.verify(request, candidate, issued) }
        }
    }

    @Test fun publicInputBoundsAndChecksumAreValidated() {
        val key = Keys.createEcKeyPair()
        assertEquals(wallet(key), EthereumIdentity.challenge(Keys.toChecksumAddress(wallet(key)), device, nonce, issued).walletAddress)
        for (address in listOf("0x" + "0".repeat(40), "0x123", "0x" + "x".repeat(40), "0x52908400098527886E0F7030069857D2E4169Ee7")) {
            assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.challenge(address, device, nonce, issued) }
        }
        assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.challenge(wallet(key), device, "0".repeat(64), issued) }
        assertThrows(IllegalArgumentException::class.java) { EthereumIdentity.challenge(wallet(key), "ab".repeat(33), nonce, issued) }
    }
}
