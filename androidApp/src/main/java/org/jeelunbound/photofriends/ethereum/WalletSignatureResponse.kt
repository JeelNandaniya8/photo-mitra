package org.jeelunbound.photofriends.ethereum

import android.net.Uri
import org.json.JSONObject

/** Untrusted public wallet result. Only the saved EIP-712 challenge can authorize its signature. */
internal class WalletSignatureResponse private constructor(val nonce: String, val signature: String) {
    override fun toString() = "WalletSignatureResponse(redacted)"

    fun requireCurrent(store: EthereumIdentityStore) {
        require(requireNotNull(store.pending()).nonceHex == nonce) { "Signing request changed" }
    }

    companion object {
        const val MAX_BYTES = 2048
        fun parseJson(bytes: ByteArray): WalletSignatureResponse {
            require(bytes.size in 1..MAX_BYTES)
            val text = bytes.toString(Charsets.UTF_8)
            require(text.toByteArray(Charsets.UTF_8).contentEquals(bytes))
            val objectValue = JSONObject(text)
            require(objectValue.length() == 2 && objectValue.has("nonce") && objectValue.has("signature"))
            return checked(objectValue.getString("nonce"), objectValue.getString("signature"))
        }

        fun parseCallback(uri: Uri): WalletSignatureResponse {
            require(uri.toString().length <= 512 && uri.isHierarchical)
            require(uri.scheme == "photomitra" && uri.host == "wallet-signature" && uri.path == "/callback")
            require(uri.port == -1 && uri.userInfo == null && uri.fragment == null)
            require(uri.queryParameterNames == setOf("nonce", "signature"))
            require(uri.getQueryParameters("nonce").size == 1 && uri.getQueryParameters("signature").size == 1)
            return checked(requireNotNull(uri.getQueryParameter("nonce")), requireNotNull(uri.getQueryParameter("signature")))
        }

        private fun checked(nonce: String, signature: String): WalletSignatureResponse {
            require(Regex("0x[0-9a-fA-F]{64}").matches(nonce))
            require(Regex("0x[0-9a-fA-F]{130}").matches(signature))
            return WalletSignatureResponse(nonce.lowercase(java.util.Locale.ROOT), signature)
        }
    }
}
