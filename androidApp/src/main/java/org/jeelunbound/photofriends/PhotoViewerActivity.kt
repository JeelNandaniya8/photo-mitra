package org.jeelunbound.photofriends

import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.vision.FaceAnalysisException
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer

class PhotoViewerActivity : PhotoScreen() {
    private class FriendSuggestion(val id: String, val revision: String)

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val epoch = AtomicLong()
    @Volatile private var active = false
    private var decoded: Bitmap? = null
    private var sample = 0
    private var photoUri: Uri? = null
    private var friendSuggestion: FriendSuggestion? = null
    private val friendStore by lazy { PairedFriendStore(applicationContext) }
    private var connectionMonitor: AutoCloseable? = null
    private var connected: ConnectedInboxSource? = null
    private var connectedOwner: String? = null
    private var friendSubscription: AutoCloseable? = null
    private lateinit var image: ImageView
    private lateinit var faceAction: Button
    private lateinit var faceStatus: TextView
    private lateinit var faceOverlay: FaceRegionOverlay
    private lateinit var gestures: PhotoGestures
    private lateinit var loading: android.widget.ProgressBar
    private val indicateLoading = Runnable {
        if (active && image.drawable == null) loading.visibility = View.VISIBLE
    }
    private fun stopLoading() {
        main.removeCallbacks(indicateLoading)
        if (::loading.isInitialized) loading.visibility = View.GONE
    }
    private lateinit var chrome: List<View>
    private var tiles = listOf<String>()
    private var index = 0
    private var origin: IntArray? = null
    private var observingMedia = false
    private val recheckSource = Runnable {
        val ticket = epoch.get()
        worker.execute {
            if (current(ticket)) verifySource(ticket)
        }
    }
    private val mediaChanges = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = scheduleSourceCheck()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connectedOwner = intent.getStringExtra(CONNECTED_OWNER)
        if (connectedOwner != null) connected = LocalConnectedInbox.source(this)
        sample = intent.getIntExtra("sample", 0)
        photoUri = intent.data
        val friendId = intent.getStringExtra(FRIEND_ID)
        val friendRevision = intent.getStringExtra(FRIEND_REVISION)
        if (friendId != null && friendRevision != null) friendSuggestion = FriendSuggestion(friendId, friendRevision)
        val validMedia = photoUri?.scheme == "content" && photoUri?.authority == "media" &&
            Regex("/(external|external_primary|internal)/images/media/[0-9]+").matches(photoUri?.path.orEmpty())
        if ((friendId == null) != (friendRevision == null) || (sample !in 1..5 && !validMedia)) { finish(); return }
        if(friendId==null && connectedOwner==null) {
            val given=intent.getStringArrayListExtra("tiles").orEmpty()
            val position=intent.getIntExtra("position",0)-1
            if(given.size in 1..60 && given.getOrNull(position)==(if(sample!=0) sample.toString() else photoUri.toString()) &&
                given.all { if(sample!=0) it.toIntOrNull() in 1..5 else Regex("content://media/(external|external_primary|internal)/images/media/[0-9]+").matches(it) }) {
                tiles=given
                index=savedInstanceState?.getInt("tile")?.takeIf { it in tiles.indices } ?: position
                readTile()
                if(savedInstanceState==null) origin=intent.getIntArrayExtra("sourceRect")
            }
        }
        val root = FrameLayout(this)
        val layout = FrameLayout(this)
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(6), 0, px(8), 0)
        }
        bar.addView(icon(Mark.CLOSE, getString(R.string.close_preview), R.color.viewer_ink) { finish() })
        val title = if (sample in 1..5) R.string.sample_preview else R.string.photo_preview
        bar.addView(text(getString(title), 15f, true, R.color.viewer_ink),
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })

        val stage = FrameLayout(this)
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.photo_preview)
        }
        stage.addView(image, FrameLayout.LayoutParams(-1, -1))
        faceOverlay = FaceRegionOverlay(this, image)
        stage.addView(faceOverlay, FrameLayout.LayoutParams(-1, -1))
        val actions = column(this).apply {
            gravity = Gravity.CENTER
            setPadding(px(12), px(2), px(12), px(6))
        }
        faceStatus = text("", 14f, color = R.color.viewer_secondary).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        faceAction = button(getString(R.string.find_faces), false) { findFaces() }.apply {
            isEnabled = false
            background = pressable()
            setTextColor(getColor(R.color.viewer_ink))
        }
        actions.addView(faceAction, LinearLayout.LayoutParams(-2, -2))
        actions.addView(faceStatus, block(this, 2))
        val host=FrameLayout(this)
        host.addView(stage)
        loading = android.widget.ProgressBar(this).apply {
            visibility = View.GONE
            contentDescription = getString(R.string.finder_loading_photo)
            indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.viewer_ink))
        }
        host.addView(loading, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        layout.addView(host)
        bar.setBackgroundColor(0xBD100F10.toInt())
        actions.setBackgroundColor(0xBD100F10.toInt())
        if(tiles.size>1) {
            bar.addView(text("",13f,true,R.color.viewer_ink))
            bar.addView(icon(Mark.BACK,"Previous photo",R.color.viewer_ink){move(-1)})
            bar.addView(icon(Mark.NEXT,"Next photo",R.color.viewer_ink){move(1)})
        }
        bar.isClickable=true
        layout.addView(bar,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        layout.addView(ScrollView(this).apply { addView(actions) },FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
        chrome=listOf(bar,actions.parent as View)
        gestures=PhotoGestures(stage,image,::finish,::move) {
            controls(bar.visibility!=View.VISIBLE)
        }
        gestures.bind(host)
        refreshArrows()
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        install(root, true)
    }

    private fun controls(show:Boolean) {
        chrome.forEachIndexed { i, control ->
            control.visibility = if (show) View.VISIBLE else View.GONE
            if (show) control.appear(if (i == 0) -5 else 5,StateMotion)
        }
    }
    private fun readTile() {
        if(sample!=0) sample=tiles[index].toInt() else photoUri=Uri.parse(tiles[index])
    }
    private fun refreshArrows(){
        if(tiles.size<2)return
        val bar=chrome.first() as LinearLayout
        for(i in 3..4) bar.getChildAt(i).apply {
            isEnabled=if(i==3) index>0 else index<tiles.lastIndex
            alpha=if(isEnabled) 1f else .4f
        }
        (bar.getChildAt(2) as TextView).text=getString(R.string.viewer_index,index+1,tiles.size)
    }
    private fun move(delta:Int):Boolean {
        if(!active || index+delta !in tiles.indices)return false
        val ticket=epoch.incrementAndGet()
        origin=null
        image.setImageDrawable(null)
        faceOverlay.regions=emptyList()
        faceAction.isEnabled=false
        faceStatus.visibility=View.GONE
        releaseDecoded()
        index+=delta
        readTile()
        refreshArrows()
        gestures.reset()
        load(ticket, delta)
        return true
    }
    override fun onSaveInstanceState(outState:Bundle){
        outState.putInt("tile",index)
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        if (!::image.isInitialized) return
        active = true
        val ticket = epoch.incrementAndGet()
        faceAction.isEnabled = false
        if (sample !in 1..5) {
            observingMedia = try {
                contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaChanges)
                true
            } catch (_: SecurityException) { false }
        }
        friendSuggestion?.let { suggestion ->
            if (connectedOwner != null) {
                friendSubscription = connected?.observe { scheduleSourceCheck() }
                connectionMonitor = connected?.monitor(sync = false)
            } else {
                friendSubscription = friendStore.observeLocalChanges { id ->
                    if (id == suggestion.id) main.post { scheduleSourceCheck() }
                }
            }
        }
        load(ticket)
    }

    private fun load(ticket: Long, direction: Int = 0) {
        stopLoading()
        main.postDelayed(indicateLoading, 160L)
        val requestedSample = sample
        val requestedUri = photoUri
        worker.execute {
            if (!current(ticket)) return@execute
            if (!verifySource(ticket)) return@execute
            val existing = decoded
            if (existing != null) {
                runOnUiThread {
                    if (current(ticket)) {
                        if (!connectedCurrent()) { showUnavailable(R.string.friend_preview_unavailable); return@runOnUiThread }
                        stopLoading()
                        image.setImageBitmap(existing)
                        showDetectionHint()
                        faceAction.isEnabled = true
                    }
                }
                return@execute
            }
            if (!current(ticket)) return@execute
            val bitmap = try {
                val source = if (requestedSample in 1..5) ImageDecoder.createSource(assets, "samples/photo$requestedSample.jpg")
                    else ImageDecoder.createSource(contentResolver, requireNotNull(requestedUri))
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    decoder.setTargetSampleSize(previewSampleSize(info.size.width, info.size.height))
                }
            } catch (_: Exception) { null }
            if (!current(ticket) || !verifySource(ticket)) { bitmap?.recycle(); return@execute }
            runOnUiThread {
                if (!current(ticket)) { bitmap?.recycle(); return@runOnUiThread }
                if (!connectedCurrent()) { bitmap?.recycle(); showUnavailable(R.string.friend_preview_unavailable); return@runOnUiThread }
                if (bitmap != null) {
                    decoded = bitmap
                    stopLoading()
                    image.setImageBitmap(bitmap)
                    if (direction != 0) gestures.pageIn(direction)
                    else image.post { if (current(ticket)) { gestures.enter(origin); origin = null } }
                    showDetectionHint()
                    faceAction.isEnabled = true
                } else showUnavailable()
            }
        }
    }

    override fun onPause() {
        active = false
        stopLoading()
        if (::gestures.isInitialized) gestures.reset()
        epoch.incrementAndGet()
        main.removeCallbacks(recheckSource)
        friendSubscription?.close()
        friendSubscription = null
        connectionMonitor?.close()
        connectionMonitor = null
        if (observingMedia) {
            contentResolver.unregisterContentObserver(mediaChanges)
            observingMedia = false
        }
        if (::image.isInitialized) image.setImageDrawable(null)
        if (::faceAction.isInitialized) faceAction.isEnabled = false
        if (::faceOverlay.isInitialized) faceOverlay.regions = emptyList()
        super.onPause()
    }

    private fun current(ticket: Long) = active && epoch.get() == ticket

    private fun scheduleSourceCheck() {
        if (!active) return
        main.removeCallbacks(recheckSource)
        main.post(recheckSource)
    }

    /** Check the exact selected URI, not just the broad permission flag. Worker only. */
    private fun sourceReadable(): Boolean {
        if (sample in 1..5) return true
        if (!photoAccess()) return false
        return try { contentResolver.openFileDescriptor(requireNotNull(photoUri), "r")?.use { true } ?: false }
        catch (_: Exception) { false }
    }

    private fun connectedCurrent(): Boolean {
        if (connectedOwner == null) return true
        val source = connected ?: return false
        val suggestion = friendSuggestion ?: return false
        val uri = photoUri ?: return false
        return source.ownerId == connectedOwner && source.revisions()[suggestion.id] == suggestion.revision && source.photoAllowed(uri)
    }

    /** Validate the exact local reference as well as the source URI. Worker only. */
    private fun verifySource(ticket: Long): Boolean {
        val suggestion = friendSuggestion
        val message = when {
            !connectedCurrent() -> R.string.friend_preview_unavailable
            connectedOwner == null && suggestion != null && !runCatching { friendStore.revisions()[suggestion.id] == suggestion.revision }
                .getOrDefault(false) -> R.string.friend_preview_unavailable
            !sourceReadable() -> R.string.preview_failed
            else -> return true
        }
        runOnUiThread { if (current(ticket)) showUnavailable(message) }
        return false
    }

    private fun showUnavailable(message: Int = R.string.preview_failed) {
        epoch.incrementAndGet()
        stopLoading()
        controls(true)
        faceAction.isEnabled = false
        faceOverlay.regions = emptyList()
        image.setImageDrawable(null)
        faceStatus.visibility = View.VISIBLE
        faceStatus.setText(message)
        releaseDecoded()
    }

    private fun showDetectionHint() {
        faceStatus.setText(R.string.detection_hint)
        faceStatus.visibility=View.VISIBLE
    }

    private fun findFaces() {
        val bitmap = decoded ?: return
        val ticket = epoch.get()
        faceAction.isEnabled = false
        faceOverlay.regions = emptyList()
        faceStatus.visibility = View.VISIBLE
        faceStatus.setText(R.string.face_check_running)
        worker.execute {
            if (!current(ticket)) return@execute
            if (!verifySource(ticket)) return@execute
            try {
                val regions = OpenCvFaceAnalyzer.get(applicationContext).detect(bitmap)
                if (!verifySource(ticket)) return@execute
                runOnUiThread {
                    if (current(ticket)) {
                        faceOverlay.regions = regions
                        faceStatus.text = if (regions.isEmpty()) getString(R.string.face_check_none)
                            else resources.getQuantityString(R.plurals.detected_faces, regions.size, regions.size)
                        faceAction.isEnabled = true
                    }
                }
            } catch (_: FaceAnalysisException) {
                runOnUiThread {
                    if (current(ticket)) { faceStatus.setText(R.string.face_check_failed); faceAction.isEnabled = true }
                }
            }
        }
    }

    private fun releaseDecoded() {
        val old = decoded
        decoded = null
        // Queued behind any native inference that may still hold this bitmap.
        worker.execute { old?.recycle() }
    }

    override fun onDestroy() {
        active = false
        epoch.incrementAndGet()
        if (::image.isInitialized) image.setImageDrawable(null)
        releaseDecoded()
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        internal const val CONNECTED_OWNER = "photo_connected_owner"
        internal const val FRIEND_ID = "photo_friend_id"
        internal const val FRIEND_REVISION = "photo_friend_revision"
    }
}
