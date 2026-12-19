package org.jeelunbound.photofriends

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.ethereum.EthereumIdentityStore
import org.jeelunbound.photofriends.ethereum.WalletSignatureResponse

/** Receives only a bounded signature result. Verification requires a separate user action. */
class WalletSignatureCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action != Intent.ACTION_VIEW) { finish(); return }
        val response = runCatching { WalletSignatureResponse.parseCallback(requireNotNull(intent.data)) }.getOrNull()
        if (response == null) { finish(); return }
        val context = applicationContext
        val gateway = FirebaseSignupGateway.get(context)
        val access = gateway.verifiedAccess()
        worker.execute {
            val accountMatch = access != null && runCatching {
                response.requireCurrent(EthereumIdentityStore(context, access))
            }.isSuccess
            val offlineMatch = !accountMatch && runCatching {
                response.requireCurrent(EthereumIdentityStore(context))
            }.isSuccess
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                val destination = when {
                    accountMatch && access != null && gateway.isVerifiedAccount(access) ->
                        EthereumIdentityActivity.accountIntent(this, access)
                    offlineMatch -> Intent(this, EthereumIdentityActivity::class.java)
                    else -> null
                }
                if (destination != null) startActivity(destination
                    .putExtra(EthereumIdentityActivity.RESULT_NONCE, response.nonce)
                    .putExtra(EthereumIdentityActivity.RESULT_SIGNATURE, response.signature))
                finish()
            }
        }
    }

    private companion object {
        val worker = Executors.newSingleThreadExecutor()
    }
}
