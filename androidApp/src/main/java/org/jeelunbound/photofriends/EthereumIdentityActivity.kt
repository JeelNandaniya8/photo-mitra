package org.jeelunbound.photofriends

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.Instant
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import org.jeelunbound.photofriends.ethereum.EthereumIdentityStore
import org.jeelunbound.photofriends.ethereum.WalletSignatureResponse

/** Optional external-wallet signature flow. No transaction or wallet signing secret is requested here. */
class EthereumIdentityActivity : PhotoScreen() {
    private lateinit var body: LinearLayout
    private val gateway by lazy { FirebaseSignupGateway.get(applicationContext) }
    private val accountRequested by lazy { intent.hasExtra(EXTRA_ACCOUNT) }
    private val access by lazy {
        intent.getStringExtra(EXTRA_ACCOUNT)?.let { uid ->
            gateway.verifiedAccess(uid)?.takeIf { it.generation == intent.getLongExtra(EXTRA_GENERATION, -1L) }
        }
    }
    private val store by lazy { EthereumIdentityStore(applicationContext, access) }
    private var sessionWatch: AutoCloseable? = null
    private val accountCurrent get() = !accountRequested || access?.let(gateway::isVerifiedAccount) == true
    private var status: String? = null
    private var busy = false
    private var epoch = 0
    private var exportJson: String? = null
    private var wallet: String? = null
    private var pending = false
    private var requestedWallet: String? = null
    private var requestNonce: String? = null
    private var requestIssuedAt: Instant? = null
    private var requestExpiresAt: Instant? = null
    private var resumed = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val expiryCheck = Runnable { checkExpiry() }
    private var responseNonce: String? = null
    private var responseSignature: String? = null
    @Volatile private var documentIo: DocumentIo? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!accountCurrent) { finish(); return }
        val root = FrameLayout(this)
        val layout = column(this)
        layout.addView(screenBar(getString(R.string.account_settings), getString(R.string.reference_back)) { finish() })
        body = formColumn()
        layout.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout); install(root)
        if (accountRequested) sessionWatch = gateway.watchSession { if (!accountCurrent) finish() }
        refresh()
    }

    private fun refresh() = work {
        val nonce = intent.getStringExtra(RESULT_NONCE)
        val signature = intent.getStringExtra(RESULT_SIGNATURE)
        wallet = store.verifiedAddress()
        val wasPending = pending
        updateRequest(runCatching { store.pending() }.getOrNull())
        if (wasPending && !pending) status = getString(R.string.eth_expired)
        // Consume the incoming result once, including rejected/stale callbacks. Returning
        // from a picker must not repeatedly process an old Intent after a new request.
        intent.removeExtra(RESULT_NONCE); intent.removeExtra(RESULT_SIGNATURE)
        if (nonce != null && signature != null) {
            val uri = android.net.Uri.Builder().scheme("photomitra").authority("wallet-signature").path("/callback")
                .appendQueryParameter("nonce", nonce).appendQueryParameter("signature", signature).build()
            val response = WalletSignatureResponse.parseCallback(uri)
            response.requireCurrent(store)
            responseNonce = response.nonce
            responseSignature = response.signature
            status = getString(R.string.eth_result_ready)
        }
    }

    private fun render() {
        body.removeAllViews()
        val title = if (accountRequested) R.string.eth_account_title else R.string.eth_title
        body.addView(emblem(Mark.PRIVACY))
        body.addView(pageTitle(getString(title), 29f), block(this))
        body.addView(text(getString(R.string.eth_intro), 16f, color = R.color.secondary), block(this, 10))
        val disclosure = if (accountRequested) R.string.eth_account_disclosure else R.string.eth_disclosure
        body.addView(text(getString(disclosure), 14f, color = R.color.secondary), block(this, 12))
        body.addView(text(getString(R.string.eth_scope), 14f, color = R.color.secondary), block(this, 10))
        val saved = wallet
        if (saved != null && !pending) {
            body.addView(text(getString(R.string.eth_verified), 24f, true), block(this, 24))
            body.addView(text(saved, 15f).apply { setTextIsSelectable(true) }, block(this, 12))
            action(R.string.eth_renew, R.id.eth_renew) { prepare(saved) }
            val address = field(R.string.eth_new_address, R.id.eth_address)
            action(R.string.eth_replace, R.id.eth_replace, false) {
                val value = address.text.toString().trim()
                AlertDialog.Builder(this).setTitle(R.string.eth_replace)
                    .setMessage(getString(R.string.eth_replace_confirm, saved, value))
                    .setNegativeButton(R.string.not_now, null)
                    .setPositiveButton(R.string.eth_prepare) { _, _ -> prepare(value, approved = true) }
                    .show()
            }
            disconnectAction()
        } else if (pending) {
            body.addView(text(getString(R.string.eth_sign_help), 16f), block(this, 24))
            body.addView(text(getString(R.string.eth_request_wallet, requestedWallet.orEmpty()), 15f), block(this, 10))
            if (saved != null) body.addView(text(getString(R.string.eth_prior_wallet, saved), 14f,
                color = R.color.secondary), block(this, 8))
            action(R.string.eth_export, R.id.eth_export) {
                val picker = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "PhotoMitra-wallet-signing-request.json")
                    .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(picker, 201)
                } catch (_: Exception) { status = getString(R.string.eth_failed); render() }
            }
            action(R.string.eth_import, R.id.eth_import, primary = false) {
                val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(picker, 202)
                } catch (_: Exception) { status = getString(R.string.eth_failed); render() }
            }
            val signature = field(R.string.eth_signature, R.id.eth_signature)
            signature.setText(responseSignature.orEmpty())
            action(R.string.eth_verify, R.id.eth_verify) {
                val value = signature.text.toString().trim()
                val expectedNonce = requestNonce
                signature.text.clear()
                work {
                    require(responseNonce == null || responseNonce == expectedNonce)
                    wallet = store.verify(value, requireNotNull(expectedNonce))
                    updateRequest(null); clearResponse(); status = getString(R.string.eth_verified)
                }
            }
            action(R.string.eth_cancel, R.id.eth_cancel, false) {
                work { store.cancelPending(); updateRequest(null); status = null }
            }
            if (saved != null) disconnectAction()
        } else {
            val address = field(R.string.eth_address, R.id.eth_address)
            action(R.string.eth_prepare, R.id.eth_prepare) {
                prepare(address.text.toString().trim())
            }
        }
        if (status != null || busy) body.addView(text(if (busy) getString(R.string.eth_working) else status.orEmpty(), 15f)
            .apply { accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE }, block(this, 20))
    }

    private fun prepare(address: String, approved: Boolean = false) = work {
        updateRequest(store.create(address, approveReplacement = approved))
        status = null
    }

    private fun disconnectAction() = action(R.string.eth_disconnect, R.id.eth_disconnect, false) {
        AlertDialog.Builder(this).setTitle(R.string.eth_disconnect)
            .setMessage(R.string.eth_disconnect_confirm)
            .setNegativeButton(R.string.not_now, null)
            .setPositiveButton(R.string.eth_disconnect) { _, _ ->
                work { store.clear(); wallet = null; updateRequest(null); status = null }
            }.show()
    }

    private fun field(label: Int, id: Int): EditText {
        val caption = text(getString(label), 15f, true)
        val input = EditText(this).apply {
            albumInput()
            this.id = id; isSaveEnabled = false; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isEnabled = !busy; textSize = 16f; minimumHeight = px(56)
            filters = arrayOf(android.text.InputFilter.LengthFilter(132))
            setTextColor(getColor(R.color.ink))
        }
        caption.labelFor = id
        body.addView(caption, block(this, 20)); body.addView(input, block(this, 6))
        return input
    }

    private fun action(label: Int, id: Int, primary: Boolean = true, click: () -> Unit) {
        body.addView(button(getString(label), primary, click).apply { this.id = id; isEnabled = !busy }, block(this, 12))
    }

    private fun work(operation: () -> Unit) {
        if (busy) return
        if (!accountCurrent) { finish(); return }
        val ticket = ++epoch
        busy = true; render()
        executor.execute {
            val error = runCatching(operation).isFailure
            runOnUiThread {
                if (isDestroyed || isFinishing || ticket != epoch) return@runOnUiThread
                if (!accountCurrent) { finish(); return@runOnUiThread }
                busy = false
                if (error) status = getString(R.string.eth_failed)
                render()
                scheduleExpiryCheck()
            }
        }
    }

    @Deprecated("The system file picker returns a temporary write grant.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || requestCode !in setOf(201, 202)) return
        val uri = data?.data?.takeIf { it.scheme == "content" } ?: return
        if (requestCode == 202) {
            work {
                val response = WalletSignatureResponse.parseJson(readResponse(uri))
                response.requireCurrent(store)
                responseNonce = response.nonce; responseSignature = response.signature
                status = getString(R.string.eth_result_ready)
            }
            return
        }
        val json = exportJson ?: return
        val expectedNonce = requestNonce ?: return
        work {
            require(store.pending()?.nonceHex == expectedNonce) { "Signing request changed" }
            withDocumentIo { io ->
                requireNotNull(contentResolver.openAssetFileDescriptor(uri, "wt", io.signal)).use { descriptor ->
                    descriptor.createOutputStream().use { output ->
                        io.stream = output
                        io.signal.throwIfCanceled()
                        output.write(json.toByteArray(Charsets.UTF_8))
                        output.flush()
                    }
                }
            }
            status = getString(R.string.eth_exported)
        }
    }

    private fun readResponse(uri: android.net.Uri): ByteArray = withDocumentIo { io ->
        val output = java.io.ByteArrayOutputStream()
        requireNotNull(contentResolver.openAssetFileDescriptor(uri, "r", io.signal)).use { descriptor ->
            descriptor.createInputStream().use { input ->
                io.stream = input
                val buffer = ByteArray(512)
                while (true) {
                    io.signal.throwIfCanceled()
                    val count = input.read(buffer)
                    if (count == -1) break
                    require(output.size() + count <= WalletSignatureResponse.MAX_BYTES)
                    output.write(buffer, 0, count)
                }
            }
        }
        output.toByteArray()
    }

    private fun <T> withDocumentIo(operation: (DocumentIo) -> T): T {
        val io = DocumentIo()
        documentIo = io
        // Provider cancellation and stream close may themselves block: keep both off
        // the main thread, and bind the deadline to this exact transfer.
        val timeout = cancellationExecutor.schedule({ io.cancel() }, 30, java.util.concurrent.TimeUnit.SECONDS)
        return try {
            if (isDestroyed) io.cancel()
            io.signal.throwIfCanceled()
            val result = operation(io)
            io.signal.throwIfCanceled()
            result
        } finally {
            timeout.cancel(false)
            documentIo = null
            io.stream = null
        }
    }

    private class DocumentIo {
        val signal = android.os.CancellationSignal()
        @Volatile var stream: java.io.Closeable? = null
        fun cancel() {
            try { signal.cancel() } finally { runCatching { stream?.close() } }
        }
    }

    private fun updateRequest(challenge: org.jeelunbound.photofriends.core.EthereumIdentityChallenge?) {
        if (requestNonce != challenge?.nonceHex) clearResponse()
        pending = challenge != null
        requestedWallet = challenge?.walletAddress
        exportJson = challenge?.typedDataJson
        requestNonce = challenge?.nonceHex
        requestIssuedAt = challenge?.issuedAt
        requestExpiresAt = challenge?.expiresAt
    }

    private fun scheduleExpiryCheck() {
        main.removeCallbacks(expiryCheck)
        if (!resumed || busy || !pending) return
        // Periodically re-evaluate wall time too, in case the device clock changes.
        val remaining = java.time.Duration.between(Instant.now(), requestExpiresAt ?: return).toMillis()
        main.postDelayed(expiryCheck, remaining.coerceIn(1L, 30_000L))
    }

    private fun checkExpiry() {
        if (!resumed || isDestroyed) return
        val now = Instant.now()
        val issued = requestIssuedAt ?: return
        val expires = requestExpiresAt ?: return
        if (!busy && (now < issued || now >= expires)) refresh() else scheduleExpiryCheck()
    }

    override fun onResume() {
        super.onResume()
        if (!accountCurrent) { finish(); return }
        resumed = true
        checkExpiry()
        scheduleExpiryCheck()
    }

    override fun onPause() {
        resumed = false
        main.removeCallbacks(expiryCheck)
        super.onPause()
    }

    private fun clearResponse() {
        responseNonce = null; responseSignature = null
        intent.removeExtra(RESULT_NONCE); intent.removeExtra(RESULT_SIGNATURE)
    }

    override fun onDestroy() {
        epoch++
        sessionWatch?.close()
        main.removeCallbacks(expiryCheck)
        documentIo?.let { io -> cancellationExecutor.execute { io.cancel() } }
        super.onDestroy()
    }
    companion object {
        private const val EXTRA_ACCOUNT = "wallet_account"
        private const val EXTRA_GENERATION = "wallet_account_generation"

        internal fun accountIntent(context: Context, access: VerifiedAccountAccess): Intent =
            Intent(context, EthereumIdentityActivity::class.java)
                .putExtra(EXTRA_ACCOUNT, access.userId)
                .putExtra(EXTRA_GENERATION, access.generation)

        internal const val RESULT_NONCE = "wallet_result_nonce"
        internal const val RESULT_SIGNATURE = "wallet_result_signature"
        private val executor = Executors.newSingleThreadExecutor()
        private val cancellationExecutor = Executors.newScheduledThreadPool(2)
    }
}
