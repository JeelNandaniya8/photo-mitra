package org.jeelunbound.photofriends

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.core.FriendExchange
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import org.jeelunbound.photofriends.ethereum.EthereumIdentityStore

/** Both participants authenticate the files in person before either sends or accepts biometric data. */
class FriendPairingActivity : PhotoScreen() {
    private enum class Page { HOME, INVITED, CHECK_INVITE, OWN_FACE, PREPARED, SENT, CHECK_REPLY, WORKING }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var panel: LinearLayout
    private lateinit var scroll: ScrollView
    private val store by lazy { PairedFriendStore(applicationContext) }
    private var page = Page.HOME
    private var status: String? = null
    private var invitation: ByteArray? = null
    private var reply: ByteArray? = null
    private var friendName: String? = null
    private var myName: String? = null
    private var includeWallet = false
    private var friendWallet: String? = null
    private var previousWallet: String? = null
    private var confirmedWalletChange = false
    @Volatile private var epoch = 0L
    @Volatile private var reading: InputStream? = null
    @Volatile private var opening: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val layout = column(this)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12), px(8), px(20), px(8)) }
        bar.addView(icon(Mark.BACK, getString(R.string.reference_back)) { finish() })
        bar.addView(text(getString(R.string.inbox_connect), 18f, true).apply { letterSpacing = .02f },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
        layout.addView(bar)
        panel = column(this).apply { setPadding(px(24), px(20), px(24), px(32)) }
        scroll = ScrollView(this).apply { isFillViewport = true; addView(panel) }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout)
        install(root)
        if (savedInstanceState != null) {
            // Only already-public invitations and encrypted replies are retained, never portrait bytes or vectors.
            invitation = savedInstanceState.getByteArray("invite")
            reply = savedInstanceState.getByteArray("reply")
            page = when (savedInstanceState.getString("page")) {
                Page.INVITED.name -> Page.INVITED
                Page.CHECK_INVITE.name, Page.OWN_FACE.name -> Page.CHECK_INVITE
                Page.PREPARED.name -> Page.PREPARED
                Page.SENT.name -> Page.SENT
                else -> Page.HOME
            }
            if (page == Page.HOME) status = getString(R.string.pair_resume)
        }
        render()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("page", page.name)
        out.putByteArray("invite", invitation)
        out.putByteArray("reply", reply)
    }

    private fun render() {
        panel.removeAllViews()
        when (page) {
            Page.HOME -> {
                panel.addView(contactStrip(R.drawable.print_2,R.drawable.print_4,R.drawable.print_0,true).apply {
                    (layoutParams as LinearLayout.LayoutParams).bottomMargin = px(22)
                })
                panel.appear()
                heading(R.string.pair_title)
                paragraph(R.string.pair_intro)
                action(R.string.pair_invite) { filePicker(SAVE_INVITE, "application/octet-stream", "PhotoMitra-invitation.pmi") }
                panel.addView(rule(), block(this, 26).apply { height = px(1) })
                panel.addView(text(getString(R.string.pair_existing_file), 16f, true).apply { isAccessibilityHeading = true }, block(this, 16))
                panel.addView(button(getString(R.string.pair_open_invite), false) { filePicker(OPEN_INVITE, "*/*") }
                    .apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, block(this, 6))
                panel.addView(button(getString(R.string.pair_open_reply), false) { filePicker(OPEN_REPLY, "*/*") }
                    .apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }, block(this))
            }
            Page.INVITED -> {
                heading(R.string.pair_invite_saved); paragraph(R.string.pair_invite_saved_body)
                showCode(invitation)
                action(R.string.pair_open_reply) { filePicker(OPEN_REPLY, "*/*") }
            }
            Page.CHECK_INVITE -> {
                heading(R.string.pair_check_invite); paragraph(R.string.pair_check_invite_body)
                showCode(invitation)
                action(R.string.pair_invite_matches) { page = Page.OWN_FACE; render() }
                cancel()
            }
            Page.OWN_FACE -> {
                heading(R.string.pair_face_title); paragraph(R.string.pair_face_notice)
                val label = text(getString(R.string.pair_name), 15f, true)
                val name = EditText(this).apply {
            albumInput()
                    id = View.generateViewId(); isSingleLine = true; isSaveEnabled = false
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS
                    minimumHeight = px(52)
                    setTextColor(getColor(R.color.ink))
                }
                label.labelFor = name.id
                panel.addView(label, block(this, 24)); panel.addView(name, block(this, 4))
                panel.addView(CheckBox(this).apply {
                    id = R.id.pair_include_wallet
                    text = getString(R.string.pair_include_wallet)
                    setTextColor(getColor(R.color.ink)); textSize = 16f; minimumHeight = px(48)
                    isChecked = includeWallet
                    setOnCheckedChangeListener { _, checked -> includeWallet = checked }
                }, block(this, 16))
                paragraph(R.string.pair_wallet_notice)
                action(R.string.eth_title, false) { startActivity(Intent(this, EthereumIdentityActivity::class.java)) }
                action(R.string.pair_select_photo) {
                    val value = runCatching { FriendExchange.displayName(name.text.toString()) }.getOrNull()
                    if (value == null) { name.error = getString(R.string.pair_name); name.requestFocus() }
                    else { myName = value; filePicker(OWN_PHOTO, "image/*") }
                }
                cancel()
            }
            Page.PREPARED -> {
                heading(R.string.pair_prepared); paragraph(R.string.pair_prepared_body)
                action(R.string.pair_choose_reply) { filePicker(SAVE_REPLY, "application/octet-stream", "PhotoMitra-reply.pmr") }
                cancel()
            }
            Page.SENT -> {
                heading(R.string.pair_saved_reply); paragraph(R.string.pair_reply_code_help)
                showCode(reply); action(R.string.pair_done) { finish() }
            }
            Page.CHECK_REPLY -> {
                panel.addView(text(getString(R.string.pair_check_reply, friendName), 28f, true))
                paragraph(R.string.pair_check_reply_body)
                panel.addView(text(friendWallet?.let { getString(R.string.pair_wallet_checked, it) }
                    ?: getString(R.string.pair_wallet_absent), 15f, color = R.color.secondary), block(this, 16))
                if (previousWallet != null && previousWallet != friendWallet) {
                    panel.addView(text(getString(R.string.pair_previous_wallet, previousWallet), 15f), block(this, 16))
                    panel.addView(CheckBox(this).apply {
                        text = getString(R.string.pair_confirm_wallet_change)
                        setTextColor(getColor(R.color.ink)); minimumHeight = px(48)
                        isChecked = confirmedWalletChange
                        setOnCheckedChangeListener { _, checked -> confirmedWalletChange = checked }
                    }, block(this, 12))
                }
                showCode(reply)
                action(R.string.pair_add) {
                    if (previousWallet != null && previousWallet != friendWallet && !confirmedWalletChange) {
                        status = getString(R.string.pair_confirm_wallet_change); render(); return@action
                    }
                    val file = requireNotNull(reply)
                    work({ store.accept(file, FriendExchange.compareCode(file), if (confirmedWalletChange) previousWallet else null) }) {
                        setResult(RESULT_OK)
                        reset(getString(R.string.pair_added, it.name))
                    }
                }
                cancel()
            }
            Page.WORKING -> paragraph(R.string.pair_wait)
        }
        status?.let {
            panel.addView(text(it, 15f, color = R.color.secondary).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, block(this, 20))
        }
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun heading(res: Int) = panel.addView(pageTitle(getString(res), 32f))
    private fun paragraph(res: Int) = panel.addView(text(getString(res), 16f, color = R.color.secondary), block(this, 12))
    private fun action(res: Int, primary: Boolean = true, callback: () -> Unit) =
        panel.addView(button(getString(res), primary, callback), block(this, 12))
    private fun showCode(file: ByteArray?) {
        if (file == null) return
        panel.addView(text(getString(R.string.pair_compare_label), 14f, true), block(this, 24))
        panel.addView(text(FriendExchange.compareCode(file), 22f, true, R.color.accent), block(this, 6))
    }
    private fun cancel() = action(R.string.pair_cancel, false) { reset() }
    private fun reset(message: String? = null) {
        page = Page.HOME; invitation = null; reply = null; myName = null; friendName = null; friendWallet = null; includeWallet = false
        previousWallet = null; confirmedWalletChange = false
        status = message; render()
    }

    private fun filePicker(request: Int, format: String, title: String? = null) {
        val picker = Intent(if (title == null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(format).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        if (title != null) picker.putExtra(Intent.EXTRA_TITLE, title)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(picker, request)
        } catch (_: Exception) { reset(getString(R.string.pair_error)) }
    }

    @Deprecated("Native Activity handles only temporary grants from the system file picker.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri?.scheme != "content") return
        when (requestCode) {
            SAVE_INVITE -> work({ store.createInvitation().also { writeFile(uri, it) } }) {
                invitation = it; page = Page.INVITED; render()
            }
            OPEN_INVITE -> work({ readFile(uri, FriendExchange.MAX_FILE_BYTES).also { FriendExchange.recipient(it) } }) {
                invitation = it; page = Page.CHECK_INVITE; render()
            }
            OWN_PHOTO -> {
                val request = invitation
                val name = myName
                myName = null
                if (request == null || name == null || page != Page.OWN_FACE) { reset(getString(R.string.pair_resume)); return }
                work({
                    val proof = if (includeWallet) try {
                        EthereumIdentityStore(applicationContext).pairingProof()
                    } catch (_: Exception) { throw WalletProofUnavailable() } else null
                    val bytes = readFile(uri, MAX_PHOTO_BYTES)
                    val bitmap = try { portrait(bytes) } finally { bytes.fill(0) }
                    try {
                        val one = requireNotNull(OpenCvFaceAnalyzer.get(applicationContext).analyzeSingleFace(bitmap))
                        store.makeReply(request, name, one.embedding, proof)
                    } finally { bitmap.recycle() }
                }, R.string.pair_portrait_error) { reply = it; page = Page.PREPARED; render() }
            }
            SAVE_REPLY -> {
                val file = reply
                if (file == null) { reset(getString(R.string.pair_resume)); return }
                work({ writeFile(uri, file) }) { page = Page.SENT; render() }
            }
            OPEN_REPLY -> work({
                val file = readFile(uri, FriendExchange.MAX_FILE_BYTES)
                val friend = store.inspect(file)
                Triple(file, friend, store.friends().firstOrNull { it.id == friend.id }?.walletAddress)
            }) { (file, friend, previous) ->
                reply = file; friendName = friend.name; friendWallet = friend.walletAddress
                previousWallet = previous; confirmedWalletChange = false; page = Page.CHECK_REPLY; render()
            }
        }
    }

    private fun <T> work(operation: () -> T, failure: Int = R.string.pair_error, completed: (T) -> Unit) {
        val ticket = ++epoch
        page = Page.WORKING; status = null; render()
        worker.execute {
            try {
                val value = operation()
                runOnUiThread { if (epoch == ticket && !isDestroyed && !isFinishing) completed(value) }
            } catch (error: Exception) {
                runOnUiThread { if (epoch == ticket && !isDestroyed && !isFinishing)
                    reset(getString(if (error is WalletProofUnavailable) R.string.pair_wallet_failed else failure)) }
            }
        }
    }

    private fun readFile(uri: Uri, limit: Int): ByteArray {
        val output = object : ByteArrayOutputStream() { fun wipe() = buf.fill(0) }
        val signal = CancellationSignal()
        opening = signal
        val chunk = ByteArray(8192)
        try {
            check(!Thread.currentThread().isInterrupted)
            contentResolver.openAssetFileDescriptor(uri, "r", signal).use { descriptor ->
                requireNotNull(descriptor).createInputStream().use { input ->
                    reading = input
                    while (true) {
                        check(!Thread.currentThread().isInterrupted)
                        val n = input.read(chunk)
                        if (n < 0) break
                        require(n > 0 && output.size() + n <= limit)
                        output.write(chunk, 0, n)
                    }
                }
            }
            return output.toByteArray()
        } finally { opening = null; reading = null; chunk.fill(0); output.wipe() }
    }

    private fun writeFile(uri: Uri, bytes: ByteArray) {
        requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
    }

    private fun portrait(bytes: ByteArray): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        decoder.setTargetSampleSize(previewSampleSize(info.size.width, info.size.height))
    }

    override fun onDestroy() {
        epoch++
        worker.shutdownNow()
        opening?.cancel()
        try { reading?.close() } catch (_: Exception) { }
        super.onDestroy()
    }

    companion object {
        private const val SAVE_INVITE = 101
        private const val OPEN_INVITE = 102
        private const val OWN_PHOTO = 103
        private const val SAVE_REPLY = 104
        private const val OPEN_REPLY = 105
        private const val MAX_PHOTO_BYTES = 20 * 1024 * 1024
    }

    private class WalletProofUnavailable : IllegalStateException("Fresh wallet proof required")
}
