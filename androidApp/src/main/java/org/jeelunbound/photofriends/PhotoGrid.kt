package org.jeelunbound.photofriends

import android.Manifest
import android.app.Activity
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.view.ViewGroup
import android.view.ScaleGestureDetector
import android.view.MotionEvent
import android.widget.ImageView
import android.widget.ScrollView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal fun Activity.photoAccess(): Boolean =
    checkSelfPermission(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED ||
        (Build.VERSION.SDK_INT >= 34 && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)

internal data class GalleryPhoto(val uri: Uri?, val sample: Int?, val time: Long)
internal data class GalleryFocus(val photo: GalleryPhoto, val keyboard: Boolean, val accessibility: Boolean)

// Programmatic-only view: requires its owning activity and lifecycle callback; never XML-inflated.
@android.annotation.SuppressLint("ViewConstructor")
internal class PhotoGrid(private val owner: Activity, private val heading: View? = null, private val status: (Int?, Boolean) -> Unit) : ScrollView(owner) {
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>())
    private val body = column(owner)
    @Volatile private var generation = 0
    // The grid supplies EXACTLY both dimensions. A drawable change never resizes a tile.
    private class Thumbnail(context: android.content.Context) : ImageView(context) {
        private var binding = false

        fun bind(bitmap: Bitmap?, unavailable: Boolean = false) {
            binding = true
            try {
                // Keep both ends of wide group shots. Do not retain a reusable bitmap
                // drawable after eviction from the scroll window.
                scaleType = if (bitmap != null && bitmap.width > bitmap.height * 1.65f)
                    ScaleType.FIT_CENTER else ScaleType.CENTER_CROP
                // No opaque backing layer under an opaque, full-bleed photo.
                if (bitmap != null && scaleType == ScaleType.CENTER_CROP && !bitmap.hasAlpha()) background = null
                else setBackgroundColor(context.getColor(R.color.surface))
                if (unavailable) setImageResource(android.R.drawable.ic_dialog_alert)
                else setImageDrawable(bitmap?.let { BitmapDrawable(resources, it) })
            } finally {
                binding = false
            }
        }

        override fun requestLayout() {
            if (!binding) super.requestLayout()
        }
    }

    private class Tile(val grid: ViewGroup, val image: Thumbnail, val photo: GalleryPhoto) {
        var loading = false
        var decodedEdge = 0
        val targetEdge get() = maxOf(image.width, image.height).coerceIn(160, 820)
    }
    private val tiles = ArrayList<Tile>(60)
    private var signal = android.os.CancellationSignal()
    private var pending = 0
    private var queued = false
    private val refreshWindow = Runnable {
        queued = false
        fillWindow()
    }

    private fun scheduleWindow() {
        if (queued || tiles.isEmpty() || worker.isShutdown) return
        queued = true
        postOnAnimation(refreshWindow)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        scheduleWindow()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        scheduleWindow()
    }

    private fun window(tile: Tile): GalleryWindow {
        if (tile.photo.sample != null) return GalleryWindow.VISIBLE
        val top = body.top + tile.grid.top + tile.image.top
        return GalleryWindow.classify(top, top + tile.image.height, scrollY, height)
    }

    // Leave at most one request waiting behind the running decode on the serial worker.
    private fun fillWindow() {
        if (height == 0 || !isAttachedToWindow || worker.isShutdown) return
        var near: Tile? = null
        for (tile in tiles) {
            val band = window(tile)
            if (band == GalleryWindow.OUTSIDE) {
                if (tile.image.drawable != null) tile.image.bind(null)
                continue
            }
            if (tile.loading || pending >= 2) continue
            // On pinch-to-enlarge, keep the current photo visible until the sharper one arrives.
            val enlarge = tile.photo.sample == null && band == GalleryWindow.VISIBLE &&
                tile.targetEdge > tile.decodedEdge * 1.35f
            if (tile.image.drawable != null && !enlarge) continue
            if (band == GalleryWindow.VISIBLE) enqueue(tile)
            else if (band == GalleryWindow.NEAR && near == null) near = tile
        }
        if (pending < 2) near?.let(::enqueue)
    }

    private fun enqueue(tile: Tile) {
        tile.loading = true
        pending++
        val request = generation
        val cancel = signal
        val photo = tile.photo
        val edge = tile.targetEdge
        worker.execute {
            val bitmap = try {
                when {
                    request != generation -> null
                    photo.sample != null -> owner.samplePrint(photo.sample)
                    owner.photoAccess() -> owner.contentResolver.loadThumbnail(requireNotNull(photo.uri), Size(edge, edge), cancel)
                    else -> null
                }
            } catch (_: Exception) { null }
            if (request != generation) return@execute
            bitmap?.prepareToDraw()
            owner.runOnUiThread {
                if (request != generation || owner.isDestroyed) return@runOnUiThread
                pending--
                tile.loading = false
                if (photo.sample == null && !owner.photoAccess()) {
                    accessLost()
                    return@runOnUiThread
                }
                if (window(tile) != GalleryWindow.OUTSIDE) {
                    tile.decodedEdge = edge
                    tile.image.bind(bitmap, unavailable = bitmap == null)
                }
                scheduleWindow()
            }
        }
    }

    private fun resetWindow() {
        generation++
        signal.cancel()
        worker.queue.clear()
        removeCallbacks(refreshWindow)
        queued = false
        pending = 0
        tiles.clear()
    }
    private var restoreY = 0
    var page = 0
    var onPage: (Int)->Unit = {}
    var densityStep = 0
    private val pinch = ScaleGestureDetector(owner,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        private var factor=1f
        override fun onScaleBegin(detector:ScaleGestureDetector):Boolean { factor=1f;return true }
        override fun onScale(detector:ScaleGestureDetector):Boolean {
            factor*=detector.scaleFactor
            if(factor in .77f..1.28f) return true
            val next=(densityStep + if(factor>1) -1 else 1).coerceIn(-1,2)
            if(next!=densityStep) {
                val relative=(scrollY+detector.focusY)/body.height.coerceAtLeast(1)
                val focus=detector.focusY
                densityStep=next
                for(i in 0 until body.childCount) body.getChildAt(i).requestLayout()
                body.viewTreeObserver.addOnGlobalLayoutListener(object:android.view.ViewTreeObserver.OnGlobalLayoutListener {
                    override fun onGlobalLayout() {
                        body.viewTreeObserver.removeOnGlobalLayoutListener(this)
                        scrollTo(0,(relative*body.height-focus).toInt())
                    }
                })
            }
            factor=1f
            return true
        }
    })
    override fun dispatchTouchEvent(ev: MotionEvent):Boolean {
        pinch.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }
    override fun onInterceptTouchEvent(ev:MotionEvent) = pinch.isInProgress || super.onInterceptTouchEvent(ev)
    var onFocusedPhotoOpened: ((GalleryFocus) -> Unit)? = null
    init {
        isFillViewport = true
        clipToPadding = false
        setPadding(0, 0, 0, owner.px(22))
        addView(body, FrameLayout.LayoutParams(-1, -2))
    }

    private fun accessLost() {
        resetWindow()
        body.removeAllViews()
        heading?.let { body.addView(it,block(owner)) }
        status(null,false)
        if (heading != null) body.addView(owner.text(owner.getString(R.string.library_failed),
            16f,color=R.color.secondary).apply {
            setPadding(owner.px(AlbumInset),owner.px(14),owner.px(AlbumInset),0)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        })
    }

    fun load(sample: Boolean, scrollRestore: Int? = null, restoreFocus: GalleryFocus? = null) {
        resetWindow()
        signal = android.os.CancellationSignal()
        val request = generation
        val cancel = signal
        restoreY = scrollRestore ?: scrollY
        body.removeAllViews()
        body.addView(owner.text(owner.getString(R.string.library_loading), 15f, color = R.color.secondary).apply {
            setPadding(owner.px(22), owner.px(14), owner.px(22), 0)
            accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        })
        if (!sample && !owner.photoAccess()) { accessLost(); return }
        val requestedPage=page
        worker.execute {
            var more=false
            var actualPage=requestedPage
            var total = 0
            val photos: List<GalleryPhoto>? = try {
                if (sample) {
                    val names = owner.assets.list("samples").orEmpty()
                    (1..5).filter { "photo$it.jpg" in names }.map { GalleryPhoto(null, it, 0) }
                }
                else {
                    val options = Bundle().apply {
                        // A single direction after a column list only applied to _ID on API 36.
                        val added = MediaStore.Images.Media.DATE_ADDED
                        val id = MediaStore.Images.Media._ID
                        putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "$added DESC, $id DESC")
                    }
                    requireNotNull(owner.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED), options, cancel)).use { cursor ->
                        total = cursor.count
                        actualPage=actualPage.coerceIn(0, maxOf(0,cursor.count-1)/60)
                        cursor.moveToPosition(actualPage*60-1)
                        more=cursor.count-actualPage*60>60
                        buildList<GalleryPhoto> { while (size < 60 && cursor.moveToNext()) add(GalleryPhoto(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0)), null, cursor.getLong(1).coerceIn(0L, System.currentTimeMillis() / 1000) * 1000)) }
                    }
                }
            } catch (_: Exception) { null }
            owner.runOnUiThread {
                if (!owner.isDestroyed && request == generation) {
                    body.removeAllViews()
                    heading?.let { body.addView(it, block(owner)) }
                    status(photos?.let { if (sample) it.size else total }, sample)
                    if (photos == null) body.addView(column(owner).apply {
                        setPadding(owner.px(22), owner.px(20), owner.px(22), 0)
                        addView(owner.text(owner.getString(R.string.library_failed), 16f, color = R.color.secondary))
                        addView(owner.button(owner.getString(R.string.inbox_retry), false) { load(sample) }, block(owner, 8))
                    })
                    else {
                        page=actualPage
                        if(!sample) onPage(page)
                        fun jump(index:Int) {
                            page=index
                            load(false,0)
                        }
                        if(!sample && page>0) body.addView(owner.button("Newer photos",false){jump(page-1)},block(owner))
                        render(photos, sample, request, restoreFocus)
                        if(more) body.addView(owner.button("Older photos",false){jump(page+1)},block(owner))
                    }
                    post { if (request == generation) { scrollTo(0, restoreY); scheduleWindow() } }
                }
            }
        }
    }

    private fun render(photos: List<GalleryPhoto>, sample: Boolean, request: Int, restoreFocus: GalleryFocus?) {
        if (photos.isEmpty()) {
            body.addView(owner.formColumn().apply {
                addView(owner.emblem(Mark.PHOTOS))
                addView(owner.pageTitle(owner.getString(R.string.library_empty),26f))
                if (heading != null && !sample) {
                    addView(owner.text(owner.getString(R.string.empty_access_hint),16f,
                        color=R.color.secondary),block(owner,12))
                }
            },block(owner,18))
            return
        }
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val yesterday = today.minusDays(1)
        val dateLabel = DateTimeFormatter.ofPattern("MMM d, yyyy")
        val groups = photos.withIndex().groupBy { if (sample) today else Instant.ofEpochMilli(it.value.time).atZone(zone).toLocalDate() }
        for ((date, items) in groups) {
            val title = if (sample) owner.getString(R.string.sample_collection) else when (date) {
                today -> owner.getString(R.string.today)
                yesterday -> owner.getString(R.string.yesterday)
                else -> date.format(dateLabel)
            }
            body.addView(owner.text(title, 20f, true).apply {
                isAccessibilityHeading = true
                setPadding(owner.px(20), owner.px(10), owner.px(20), owner.px(8))
            })
            val grid = object: ViewGroup(owner) {
                private var cols=1
                private var side=0
                private var lead=0
                private var spread=false
                private val gap=owner.px(PrintGap)
                private val gutter=0
                override fun onMeasure(w:Int,h:Int) {
                    val width=MeasureSpec.getSize(w)
                    val span=width-2*gutter
                    val wide=resources.configuration.run {screenWidthDp>=560 && screenWidthDp>screenHeightDp}
                    val regular=if(sample && !wide) 2 else (span/owner.px(110)).coerceIn(2,6)
                    cols=(regular+densityStep).coerceIn(1,minOf(childCount,maxOf(1,span/owner.px(72))))
                    spread=!wide && cols==3 && densityStep==0 && childCount>=6 && childCount%3==0
                    lead=if(!wide && (cols==1 || (densityStep==0 && childCount>=4 && childCount%cols==1))) 1 else 0
                    side=(span+gap)/cols-gap
                    val hero=minOf((span * (if (sample) .66f else .85f)).toInt(),owner.px(354))
                    val rows=(childCount-lead+cols-1)/cols + if(spread) 1 else 0
                    for(i in 0 until childCount) {
                        if(spread && i==0) {
                            val big=MeasureSpec.makeMeasureSpec(side*2+gap,MeasureSpec.EXACTLY)
                            getChildAt(i).measure(big,big)
                            continue
                        }
                        val big=i<lead || cols==1
                        getChildAt(i).measure(MeasureSpec.makeMeasureSpec(if(big) span else side,MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(if(big) hero else side,MeasureSpec.EXACTLY))
                    }
                    setMeasuredDimension(width,lead*(hero+gap)+rows*((if(cols==1) hero else side)+gap))
                }
                override fun onLayout(c:Boolean,l:Int,t:Int,r:Int,b:Int) {
                    for(i in 0 until childCount){
                        val view=getChildAt(i)
                        val j=when {
                            !spread -> (i-lead).coerceAtLeast(0)
                            i==0 -> 0
                            i==1 -> 2
                            i==2 -> 5
                            else -> i+3
                        }
                        val x=gutter+(j%cols)*(side+gap)
                        val y=if(i<lead) 0 else lead*(getChildAt(0).measuredHeight+gap)+j/cols*(view.measuredHeight+gap)
                        val start=if(layoutDirection==LAYOUT_DIRECTION_RTL) width-x-view.measuredWidth else x
                        view.layout(start,y,start+view.measuredWidth,y+view.measuredHeight)
                    }
                }
            }
            body.addView(grid, block(owner))
            for ((index, photo) in items) {
                val image = Thumbnail(owner).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(owner.getColor(R.color.surface))
                    contentDescription = owner.getString(R.string.photo_description, index + 1)
                    isFocusable = true
                    setOnClickListener {
                        val keyboardFocus = isFocused && !isInTouchMode
                        if (keyboardFocus || isAccessibilityFocused) {
                            onFocusedPhotoOpened?.invoke(GalleryFocus(photo, keyboardFocus, isAccessibilityFocused))
                        }
                        val intent = Intent(owner, PhotoViewerActivity::class.java).putExtra("position", index + 1)
                        if (photo.sample != null) intent.putExtra("sample", photo.sample) else intent.data = photo.uri
                        intent.putStringArrayListExtra("tiles",ArrayList(photos.map { it.sample?.toString() ?: it.uri.toString() }))
                        intent.putExtra("sourceRect",IntArray(2).also { getLocationOnScreen(it) }+intArrayOf(width,height))
                        owner.startActivity(intent, android.app.ActivityOptions.makeCustomAnimation(owner,0,0).toBundle())
                    }
                }
                grid.addView(image)
                if (restoreFocus?.photo == photo) restoreTileFocus(image, request, !sample, restoreFocus)
                tiles.add(Tile(grid, image, photo))
            }
        }
    }

    // Restore only the tile that held accessibility focus before its viewer opened.
    // A rebuilt grid replaces its View, so the framework cannot restore the old node.
    @android.annotation.SuppressLint("AccessibilityFocus")
    private fun restoreTileFocus(image: ImageView, request: Int, needsGalleryAccess: Boolean, focus: GalleryFocus) {
        image.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(view: View, left: Int, top: Int, right: Int, bottom: Int,
                                        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int) {
                if (view.width == 0 || view.height == 0) return
                view.removeOnLayoutChangeListener(this)
                view.post {
                    if (request != generation || !view.isShown || (needsGalleryAccess && !owner.photoAccess())) return@post
                    val restoreKeyboard = focus.keyboard && !view.isInTouchMode
                    if (!restoreKeyboard && !focus.accessibility) return@post
                    if (!view.getGlobalVisibleRect(Rect())) {
                        view.requestRectangleOnScreen(Rect(0, 0, view.width, view.height), true)
                    }
                    if (restoreKeyboard) view.requestFocus()
                    if (focus.accessibility) {
                        view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                    }
                }
            }
        })
    }

    fun dispose() { resetWindow(); worker.shutdownNow() }
}
