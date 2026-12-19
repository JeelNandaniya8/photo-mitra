package org.jeelunbound.photofriends

import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.jeelunbound.photofriends.core.EnrollmentConsent
import org.jeelunbound.photofriends.core.EnrollmentRecord
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer

/** Device-local reference setup for offline use or a separately verified account. */
class LocalFaceReferenceActivity : PhotoScreen() {
    private enum class State { LOADING, EMPTY, WORKING, READY, SAVED, ERROR }
    private val gateway by lazy { FirebaseSignupGateway.get(applicationContext) }
    private var accountAccess: VerifiedAccountAccess? = null
    private var sessionWatch: AutoCloseable? = null
    private val ownerId: String
        get() = accountAccess?.let { accountOwner(it.userId) } ?: LOCAL_OWNER

    private fun <T : Any> authorized(operation: () -> T): T {
        val access = accountAccess ?: return operation()
        return gateway.withVerifiedAccount(access, operation) ?: error("Account session changed")
    }

    private val analysisWorker = Executors.newSingleThreadExecutor()
    private val storeWorker get() = STORE_WORKER
    @Volatile private var selectedInput: InputStream? = null
    @Volatile private var selectedOpen: CancellationSignal? = null
    private val epoch = AtomicLong()
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var state = State.LOADING
    private var candidate: EnrollmentRecord? = null
    private var pendingConsent: EnrollmentConsent? = null
    private var hasSaved = false
    private var choosing = false
    private var reloadOnStart = false
    private var failureText = R.string.reference_failed

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.hasExtra(EXTRA_ACCOUNT)) {
            accountAccess = intent.getStringExtra(EXTRA_ACCOUNT)?.let(gateway::verifiedAccess)
            if (accountAccess == null) { finish(); return }
        }
        val root = FrameLayout(this)
        val layout = column(this)
        layout.addView(screenBar(getString(R.string.reference_screen), getString(R.string.reference_back)) { finish() })
        content = formColumn()
        scroll = ScrollView(this).apply { isFillViewport = true; addView(content) }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        install(root)
        reload()
    }

    private fun render() {
        content.removeAllViews()
        if (state == State.EMPTY || state == State.READY) {
            content.addView(emblem(Mark.FACE))
            content.appear()
        }
        val title = when (state) {
            State.SAVED -> R.string.reference_saved
            State.READY -> R.string.reference_ready
            State.WORKING -> R.string.reference_working
            State.ERROR -> R.string.reference_error_title
            else -> R.string.reference_title
        }
        content.addView(pageTitle(getString(title), 30f).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, block(this))
        val body = when (state) {
            State.LOADING -> R.string.reference_loading
            State.SAVED -> R.string.reference_saved_body
            State.READY -> R.string.reference_ready_body
            State.WORKING -> R.string.reference_working_body
            State.ERROR -> failureText
            State.EMPTY -> R.string.reference_intro
        }
        content.addView(text(getString(body), 16f, color = R.color.secondary), block(this, 10))
        if (state == State.READY) {
            content.addView(button(getString(R.string.reference_save)) { save() }.apply { id = R.id.reference_save }, block(this, 28))
            content.addView(button(getString(R.string.reference_discard), false) { candidate = null; reload() }, block(this, 8))
        } else if (state == State.EMPTY || state == State.SAVED || state == State.ERROR) {
            content.addView(button(getString(if (hasSaved) R.string.reference_replace else R.string.reference_choose)) { choose() }
                .apply { id = R.id.reference_choose }, block(this, 28))
        }
        if (hasSaved || state == State.ERROR) {
            content.addView(button(getString(R.string.reference_delete), false) { confirmDelete() }.apply { id = R.id.reference_delete }, block(this, 8))
        }
        content.addView(rule(), block(this, 18).apply { height = px(1) })
        content.addView(text(getString(R.string.reference_limit), 14f, color = R.color.secondary), block(this, 12))
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun reload() {
        val ticket = epoch.incrementAndGet()
        candidate = null; pendingConsent = null
        state = State.LOADING; render()
        storeWorker.execute {
            if (epoch.get() != ticket) return@execute
            try {
                val enrolled = authorized { EncryptedEnrollmentStore(applicationContext).load(ownerId) != null }
                runOnUiThread {
                    if (epoch.get() == ticket && !isDestroyed) {
                        hasSaved = enrolled
                        state = if (hasSaved) State.SAVED else State.EMPTY
                        render()
                    }
                }
            } catch (_: Exception) { showFailure(ticket) }
        }
    }

    private fun choose() {
        AlertDialog.Builder(this).setTitle(R.string.reference_consent_title).setMessage(R.string.reference_consent_body)
            .setNegativeButton(R.string.not_now, null)
            .setPositiveButton(R.string.reference_agree) { _, _ ->
                pendingConsent = EnrollmentConsent(CONSENT_VERSION, Instant.now())
                candidate = null
                choosing = true
                val intent = if (Build.VERSION.SDK_INT >= 33) Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
                    else Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                try {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, PICK_REFERENCE)
                } catch (_: Exception) { choosing = false; pendingConsent = null; showFailure(epoch.get()) }
            }.show()
    }

    @Deprecated("Platform callback retained for the native Activity; no persistent URI grant is taken.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_REFERENCE) return
        choosing = false
        val consent = pendingConsent
        pendingConsent = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri?.scheme != "content" || consent == null) { reload(); return }
        val ticket = epoch.incrementAndGet()
        state = State.WORKING; render()
        analysisWorker.execute {
            var bitmap: Bitmap? = null
            try {
                if (epoch.get() != ticket) return@execute
                bitmap = decodeSelected(uri, ticket)
                val face = OpenCvFaceAnalyzer.get(applicationContext).analyzeSingleFace(bitmap)
                if (face == null) { showFailure(ticket, R.string.reference_one_face); return@execute }
                val record = EnrollmentRecord(ownerId, face.embedding, consent)
                runOnUiThread {
                    if (epoch.get() == ticket && !isDestroyed) { candidate = record; state = State.READY; render() }
                }
            } catch (_: Exception) { showFailure(ticket) }
            finally { bitmap?.recycle() }
        }
    }

    private fun decodeSelected(uri: Uri, ticket: Long): Bitmap {
        // Bound encoded data as well as decoded pixels. No portrait is written to disk.
        val output = object : ByteArrayOutputStream() { fun wipe() { buf.fill(0); reset() } }
        var bytes: ByteArray? = null
        val cancellation = CancellationSignal()
        selectedOpen = cancellation
        try {
            check(epoch.get() == ticket)
            contentResolver.openAssetFileDescriptor(uri, "r", cancellation).use { descriptor ->
                requireNotNull(descriptor).createInputStream().use { input ->
                    selectedInput = input
                    val chunk = ByteArray(8192)
                    try {
                        while (true) {
                            check(epoch.get() == ticket)
                            val read = input.read(chunk)
                            if (read < 0) break
                            require(output.size().toLong() + read <= MAX_PHOTO_BYTES)
                            output.write(chunk, 0, read)
                        }
                    } finally { chunk.fill(0) }
                }
            }
            bytes = output.toByteArray()
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSampleSize(previewSampleSize(info.size.width, info.size.height))
            }
        } finally { selectedOpen = null; selectedInput = null; bytes?.fill(0); output.wipe() }
    }

    private fun save() {
        val record = candidate ?: return
        val ticket = epoch.incrementAndGet()
        candidate = null
        state = State.WORKING; render()
        storeWorker.execute {
            // Save was explicitly accepted. Finish it across recreation; later Delete is ordered after it.
            try {
                val (saved, isNewReference) = authorized {
                    val store = EncryptedEnrollmentStore(applicationContext)
                    try { store.replace(ownerId, record) }
                    catch (_: Exception) { /* A write may have committed; verify before retrying. */ }
                    val committed = store.load(ownerId)
                    (committed != null) to (committed != null && committed.consent.acceptedAt == record.consent.acceptedAt &&
                        committed.consent.version == record.consent.version && committed.modelVersion == record.modelVersion)
                }
                runOnUiThread {
                    if (epoch.get() == ticket && !isDestroyed) {
                        hasSaved = saved
                        if (isNewReference) { state = State.SAVED; render() }
                        else showFailure(ticket, R.string.reference_save_failed)
                    }
                }
            } catch (_: Exception) { showFailure(ticket, R.string.reference_save_failed) }
        }
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this).setTitle(R.string.reference_delete).setMessage(R.string.reference_delete_body)
            .setNegativeButton(R.string.not_now, null).setPositiveButton(R.string.reference_delete_confirm) { _, _ ->
                val ticket = epoch.incrementAndGet()
                candidate = null; pendingConsent = null
                state = State.WORKING; render()
                storeWorker.execute {
                    try {
                        authorized { EncryptedEnrollmentStore(applicationContext).delete(ownerId) }
                        runOnUiThread {
                            if (epoch.get() == ticket && !isDestroyed) { hasSaved = false; state = State.EMPTY; render() }
                        }
                    } catch (_: Exception) { showFailure(ticket, R.string.reference_delete_failed) }
                }
            }.show()
    }

    private fun showFailure(ticket: Long, message: Int = R.string.reference_failed) = runOnUiThread {
        if (epoch.get() == ticket && !isDestroyed) { candidate = null; failureText = message; state = State.ERROR; render() }
    }

    override fun onStop() {
        sessionWatch?.close()
        sessionWatch = null
        if (!choosing) {
            epoch.incrementAndGet(); candidate = null; pendingConsent = null; reloadOnStart = true
            selectedOpen?.cancel()
            try { selectedInput?.close() } catch (_: Exception) { }
        }
        super.onStop()
    }
    override fun onStart() {
        super.onStart()
        accountAccess?.let { access ->
            if (!gateway.isVerifiedAccount(access)) { finish(); return }
            sessionWatch = gateway.watchSession {
                if (!gateway.isVerifiedAccount(access)) {
                    epoch.incrementAndGet()
                    candidate = null
                    pendingConsent = null
                    finish()
                }
            }
        }
        if (reloadOnStart) { reloadOnStart = false; reload() }
    }
    override fun onDestroy() {
        epoch.incrementAndGet(); candidate = null; pendingConsent = null
        selectedOpen?.cancel()
        try { selectedInput?.close() } catch (_: Exception) { }
        analysisWorker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        internal const val EXTRA_ACCOUNT = "reference_account"
        internal fun accountOwner(uid: String) = "firebase-account:$uid"
        internal const val LOCAL_OWNER = "device-local-reference-preview-v1"
        internal const val CONSENT_VERSION = "local-reference-v1"
        private const val PICK_REFERENCE = 71
        private const val MAX_PHOTO_BYTES = 20L * 1024 * 1024
        // Only persistence is serialized across Activity instances. Slow photo providers cannot block Delete.
        private val STORE_WORKER = Executors.newSingleThreadExecutor()
    }
}
