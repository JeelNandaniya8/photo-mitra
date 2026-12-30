package org.jeelunbound.photofriends

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.text.TextUtils
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.core.PhotoRevision

/** A friend detail screen. The controller supplies current, approved revisions and handles handoff. */
@android.annotation.SuppressLint("ViewConstructor")
internal class FriendPhotoScreen(
    private val owner: Activity,
    friendName: String,
    private val resolvePhoto: (PhotoRevision) -> Uri?,
    onBack: () -> Unit,
    private val onPreview: (PhotoRevision) -> Unit,
    private val onSend: (List<PhotoRevision>) -> Unit,
    onRetry: () -> Unit,
    private val onUndo: () -> Unit,
    startInReview: Boolean,
    displayImage: Int? = null,
) : LinearLayout(owner) {
    private val worker = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>())
    private var disposed = false
    private var busy = false
    private var photos = emptyList<PhotoRevision>()
    private var suggested = emptyList<PhotoRevision>()
    private var uncertain = emptyList<PhotoRevision>()
    private val selected = LinkedHashSet<PhotoRevision>()
    private var inspectingSelection = false
    var reviewMode = startInReview
        private set
    var selectionEdited = false
        private set
    private val controls = column(owner)
    private val progress = ProgressBar(owner, null, android.R.attr.progressBarStyleHorizontal).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        indeterminateTintList = ColorStateList.valueOf(owner.getColor(R.color.accent))
    }
    private val summary = owner.text("", 15f, color = R.color.secondary)
    private val detail = owner.text("", 15f, color = R.color.secondary).apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val choose = owner.button("", false) {
        selectionEdited = true
        if (selected.isNotEmpty()) selected.clear()
        else if (!reviewMode && !inspectingSelection) selected.addAll(suggested.take(MAX_SHARE))
        updateSelection()
    }.apply { id = R.id.friend_photo_select }
    private val retry = owner.button(owner.getString(R.string.friend_retry), false, onRetry).apply { id = R.id.friend_photo_retry }
    private val undo = owner.button(owner.getString(R.string.friend_undo_last), false, onUndo).apply { id = R.id.friend_photo_undo }
    private val suggestedTab = owner.button(owner.getString(R.string.friend_suggested_photos), false) { showReview(false) }
        .apply { id = R.id.friend_photo_suggestions }
    private val reviewTab = owner.button("", false) { showReview(true) }.apply { id = R.id.friend_photo_review }
    private val tabs = LinearLayout(owner).apply {
        background=owner.fill(R.color.surface,ControlRadius)
        setPadding(owner.px(4),owner.px(4),owner.px(4),owner.px(4))
        listOf(suggestedTab, reviewTab).forEach { tab ->
            tab.textSize = 14f
            tab.setPadding(owner.px(8), owner.px(8), owner.px(8), owner.px(8))
            addView(tab, LayoutParams(0, -2, 1f))
        }
    }
    private val reviewHelp = owner.text(owner.getString(R.string.friend_review_help), 15f, color = R.color.secondary)
    private val send = owner.button("") {
        if (selected.isNotEmpty()) onSend((suggested + uncertain).filter { it in selected })
    }.apply { id = R.id.friend_photo_send }
    private val shareHint = owner.text(owner.getString(R.string.friend_share_where), 14f, color = R.color.secondary).apply {
        gravity = Gravity.CENTER
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val inspectSelection = owner.button("", false, ::toggleSelectionView).apply {
        id = R.id.friend_inspect_selection
    }
    private val emptyMessage = owner.text("", 15f, color = R.color.secondary).apply {
        gravity = Gravity.CENTER
        setPadding(owner.px(18), owner.px(10), owner.px(18), owner.px(12))
    }
    private val emptyReview = owner.button(owner.getString(R.string.friend_open_uncertain), false) { showReview(true) }
        .apply { id = R.id.friend_open_uncertain }
    private val emptyContent = ScrollView(owner).apply {
        isFillViewport = true
        addView(column(owner).apply {
            gravity = Gravity.CENTER
            setPadding(owner.px(14), owner.px(8), owner.px(14), owner.px(8))
            addView(emptyMessage, block(owner))
            addView(emptyReview, LayoutParams(-2, -2))
        })
    }
    private val tiles = Tiles()
    private val grid = GridView(owner).apply {
        id = R.id.friend_photo_grid
        clipToPadding = false
        setPadding(0, owner.px(4), 0, owner.px(16))
        columnWidth = owner.px(140)
        numColumns = GridView.AUTO_FIT
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        horizontalSpacing = owner.px(PrintGap)
        verticalSpacing = owner.px(PrintGap)
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        setRecyclerListener { (it as? Tile)?.unbind() }
        adapter = tiles
    }
    private val photoArea = FrameLayout(owner).apply {
        addView(grid, FrameLayout.LayoutParams(-1, -1))
        addView(emptyContent, FrameLayout.LayoutParams(-1, -1))
        grid.emptyView = emptyContent
    }
    private val wide = resources.configuration.run { screenWidthDp > screenHeightDp && screenWidthDp >= 520 }

    init {
        orientation = if (wide) HORIZONTAL else VERTICAL
        controls.setPadding(owner.px(18), owner.px(2), owner.px(18), owner.px(4))
        val heading = LinearLayout(owner).apply { gravity = Gravity.CENTER_VERTICAL }
        heading.addView(owner.icon(Mark.BACK, owner.getString(R.string.reference_back), action = onBack),
            LayoutParams(owner.px(48), owner.px(48)).apply { marginEnd=owner.px(8) })
        val panelWidth = resources.configuration.screenWidthDp * if (wide) .4f else 1f
        val withInitial = panelWidth >= 320 && resources.configuration.fontScale < 1.5f
        if (withInitial) heading.addView(owner.identityPortrait(friendName,displayImage,64))
        heading.addView(column(owner).apply {
            addView(owner.pageTitle(friendName, if(friendName.length>18) 23f else 30f).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }, block(owner))
            addView(summary, block(owner, 4))
        }, LayoutParams(0, -2, 1f).apply { marginStart = if (withInitial) owner.px(12) else 0 })
        controls.addView(heading, block(owner, 4))
        controls.addView(progress, LayoutParams(-1, owner.px(2)).apply { topMargin = owner.px(10) })
        controls.addView(tabs, block(owner, 10))
        controls.addView(reviewHelp, block(owner, 8))
        controls.addView(detail.apply { setPadding(0, 0, 0, owner.px(2)) }, block(owner, 8))
        controls.addView(choose, block(owner))
        controls.addView(retry, block(owner))
        // Keep actions reachable without letting wrapped labels squeeze out the photo grid.
        val dock = object : ScrollView(owner) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                // In portrait LinearLayout has already deducted the header's height.
                val limit = (MeasureSpec.getSize(heightMeasureSpec) * (if (wide) .52f else .62f)).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            background = owner.fill(R.color.surface)
            elevation=owner.px(3).toFloat()
            addView(column(owner).apply {
                setPadding(owner.px(18), owner.px(8), owner.px(18), owner.px(8))
                addView(inspectSelection, block(owner))
                addView(shareHint, block(owner))
                addView(send, block(owner, 6))
                addView(undo, block(owner))
            }, FrameLayout.LayoutParams(-1, -2))
        }
        val controlsScroll = object : ScrollView(owner) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                if (wide) { super.onMeasure(widthMeasureSpec, heightMeasureSpec); return }
                // Allow large text or long recovery messages to scroll without pushing all photos away.
                val limit = (MeasureSpec.getSize(heightMeasureSpec) * 0.42f).toInt()
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply { addView(controls) }
        if (wide) {
            val sidebar = column(owner).apply {
                addView(controlsScroll, LayoutParams(-1, 0, 1f))
                addView(dock, block(owner))
            }
            addView(sidebar, LayoutParams(0, -1, 0.4f))
            addView(photoArea, LayoutParams(0, -1, 0.6f))
        } else {
            addView(controlsScroll, block(owner))
            addView(photoArea, LayoutParams(-1, 0, 1f))
            addView(dock, block(owner))
        }
        showLoading()
    }

    fun showLoading(message: String = owner.getString(R.string.friend_searching)) = status(message, false)
    fun showError(message: String) = status(message, true)

    private var scanNote: String? = null

    fun updateScanProgress(message: String) {
        if (busy) return
        if (suggested.isEmpty() && uncertain.isEmpty()) summary.text = message
        else detail.text = scanNote?.let { "$message\n$it" } ?: message
    }

    fun showOperationProgress(message: String) {
        busy = true
        detail.text = message
        detail.visibility = VISIBLE
        progress.isIndeterminate = true
        progress.visibility = VISIBLE
        updateSelection()
    }

    private fun status(message: String, allowRetry: Boolean) {
        busy = false
        replacePhotos(emptyList())
        suggested = emptyList()
        uncertain = emptyList()
        selected.clear()
        inspectingSelection = false
        summary.text = message
        progress.visibility = if (allowRetry) GONE else VISIBLE
        progress.isIndeterminate = true
        detail.visibility = GONE
        choose.visibility = GONE
        undo.visibility = GONE
        tabs.visibility = GONE
        reviewHelp.visibility = GONE
        send.visibility = GONE
        shareHint.visibility = GONE
        inspectSelection.visibility = GONE
        emptyMessage.visibility = GONE
        emptyReview.visibility = GONE
        retry.setText(R.string.friend_retry)
        retry.isEnabled = true
        retry.visibility = if (allowRetry) VISIBLE else GONE
    }

    fun showReady(suggestedPhotos: List<PhotoRevision>, reviewPhotos: List<PhotoRevision>, canUndo: Boolean,
        notice: String?, suggestedSelection: Set<PhotoRevision>, reviewSelection: Set<PhotoRevision>, scanningMessage: String?,
    ) {
        busy = false
        suggested = suggestedPhotos.distinct()
        uncertain = reviewPhotos.distinct()
        val pendingCount = suggested.size + uncertain.size
        if (uncertain.isEmpty() && scanningMessage == null) reviewMode = false
        if (pendingCount == 0) inspectingSelection = false
        selected.clear()
        // Rehydrate uncertain selections only when those same revisions were explicitly chosen in review.
        selected.addAll((uncertain.asSequence().filter { it in reviewSelection } +
            suggested.asSequence().filter { it in suggestedSelection }).take(MAX_SHARE).toList())
        progress.isIndeterminate = scanningMessage != null
        progress.visibility = if (scanningMessage == null) GONE else VISIBLE
        summary.text = if (pendingCount == 0) owner.getString(R.string.friend_no_pending)
            else resources.getQuantityString(R.plurals.friend_pending_count, pendingCount, pendingCount)
        scanNote = notice
        detail.text = listOfNotNull(scanningMessage, notice).joinToString("\n")
        detail.visibility = if (detail.text.isBlank()) GONE else VISIBLE
        send.visibility = if (pendingCount == 0) GONE else VISIBLE
        shareHint.visibility = send.visibility
        undo.visibility = if (canUndo) VISIBLE else GONE
        retry.setText(R.string.friend_scan_again)
        retry.visibility = if (pendingCount == 0 && scanningMessage == null) VISIBLE else GONE
        updateReviewView()
    }

    fun selectedPhotos(): Set<PhotoRevision> = selected.toSet()
    fun selectedForReview(): Set<PhotoRevision> = uncertain.filterTo(linkedSetOf()) { it in selected }

    private fun showReview(enabled: Boolean) {
        if (reviewMode == enabled && !inspectingSelection) return
        inspectingSelection = false
        reviewMode = enabled
        updateReviewView()
        grid.setSelection(0)
    }

    private fun updateReviewView() {
        if (!inspectingSelection) replacePhotos(if (reviewMode) uncertain else suggested)
        suggestedTab.text = owner.getString(R.string.friend_suggested_count, suggested.size)
        reviewTab.text = owner.getString(R.string.friend_show_uncertain, uncertain.size)
        tabs.visibility = if (uncertain.isNotEmpty() || reviewMode) VISIBLE else GONE
        suggestedTab.isSelected = !reviewMode && !inspectingSelection
        reviewTab.isSelected = reviewMode && !inspectingSelection
        listOf(suggestedTab,reviewTab).forEach {
            it.background=owner.pressable(if(it.isSelected) R.color.accent else null,ControlRadius)
            it.setTextColor(owner.getColor(if(it.isSelected) R.color.canvas else R.color.ink))
        }
        reviewHelp.setText(when {
            inspectingSelection -> R.string.friend_inspect_help
            reviewMode -> R.string.friend_review_help
            else -> R.string.friend_suggested_photos
        })
        reviewHelp.visibility = if (inspectingSelection || (reviewMode && uncertain.isNotEmpty())) VISIBLE else GONE
        updateSelection()
    }

    private fun toggleSelectionView() {
        inspectingSelection = !inspectingSelection
        updateReviewView()
        grid.setSelection(0)
    }

    private var pendingIndex=0
    fun firstIndex()=grid.firstVisiblePosition.coerceAtLeast(0)
    fun restoreIndex(index:Int) { pendingIndex=index }
    private fun replacePhotos(next: List<PhotoRevision>) {
        if (next == photos) return
        val appending = next.size >= photos.size && photos.indices.all { next[it] == photos[it] }
        if (!appending) for (index in 0 until grid.childCount) (grid.getChildAt(index) as? Tile)?.unbind()
        photos = next
        grid.numColumns=if(next.size==1) 1 else GridView.AUTO_FIT
        tiles.notifyDataSetChanged()
        if(pendingIndex in 1 until next.size){grid.setSelection(pendingIndex);pendingIndex=0}
        if(!appending || next.size==1) grid.appear(8,190)
    }

    private fun updateSelection() {
        if (inspectingSelection) replacePhotos((suggested + uncertain).filter { it in selected })
        val inReview = uncertain.count { it in selected }
        val inSuggested = selected.size - inReview
        val outsideTab = if (reviewMode) inSuggested else inReview
        choose.text = when {
            selected.isNotEmpty() -> owner.getString(R.string.friend_clear_selection)
            suggested.size > MAX_SHARE -> owner.getString(R.string.friend_select_first, MAX_SHARE)
            else -> owner.getString(R.string.friend_select_all)
        }
        send.text = if (selected.isEmpty()) owner.getString(R.string.friend_send_empty)
            else resources.getQuantityString(R.plurals.friend_send_count, selected.size, selected.size)
        shareHint.text = when {
            outsideTab > 0 -> owner.getString(R.string.friend_selection_breakdown, inSuggested, inReview)
            selected.isEmpty() -> owner.getString(R.string.friend_nothing_selected)
            else -> owner.getString(R.string.friend_share_where)
        }
        inspectSelection.text = if (inspectingSelection) owner.getString(R.string.friend_back_to_tab)
            else resources.getQuantityString(R.plurals.friend_inspect_count, selected.size, selected.size)
        inspectSelection.visibility = if (selected.isNotEmpty() || inspectingSelection) VISIBLE else GONE
        val canOpenUncertain = !inspectingSelection && !reviewMode && suggested.isEmpty() && uncertain.isNotEmpty()
        val emptyLabel = when {
            inspectingSelection -> R.string.friend_empty_selection
            canOpenUncertain -> R.string.friend_no_suggested_photos
            suggested.isEmpty() && uncertain.isEmpty() && progress.visibility != VISIBLE -> R.string.friend_empty_queue
            else -> null
        }
        emptyMessage.visibility = if (emptyLabel != null) VISIBLE else GONE
        emptyLabel?.let(emptyMessage::setText)
        emptyReview.visibility = if (canOpenUncertain) VISIBLE else GONE
        emptyReview.isEnabled = !busy
        inspectSelection.isEnabled = !busy
        choose.isEnabled = !busy
        choose.visibility = if (selected.isNotEmpty() || (!reviewMode && !inspectingSelection && suggested.isNotEmpty())) VISIBLE else GONE
        reviewTab.isEnabled = !busy
        suggestedTab.isEnabled = !busy
        undo.isEnabled = !busy
        retry.isEnabled = !busy
        send.isEnabled = !busy && selected.isNotEmpty()
        for (index in 0 until grid.childCount) (grid.getChildAt(index) as? Tile)?.updateCheck()
    }

    private inner class Tiles : BaseAdapter() {
        override fun getCount() = photos.size
        override fun getItem(position: Int) = photos[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            ((convertView as? Tile) ?: Tile()).apply { bind(position, photos[position]) }
    }

    private inner class Tile : FrameLayout(owner) {
        private val picture = ImageButton(owner).apply {
            id = R.id.friend_photo_preview
            isSaveEnabled = false
            setPadding(0, 0, 0, 0)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = owner.fill(R.color.surface)
            foreground = owner.pressable(radius = 8)
            clipToOutline = true
        }
        private val check = owner.photoCheck().apply {
            id = R.id.friend_photo_check
            isSaveEnabled = false
            minimumHeight = 0
            minWidth = 0
            buttonDrawable = null
            background = owner.pressable(radius = 24)
        }
        private var bound: PhotoRevision? = null
        private var pictureChecked: Boolean? = null
        private var signal: CancellationSignal? = null
        private var task: Runnable? = null

        init {
            layoutParams = AbsListView.LayoutParams(-1, -2)
            addView(picture, FrameLayout.LayoutParams(-1, -1))
            addView(check, FrameLayout.LayoutParams(owner.px(48), owner.px(48), Gravity.TOP or Gravity.END).apply {
                topMargin = owner.px(4); marginEnd = owner.px(4)
            })
            picture.setOnClickListener { bound?.let(onPreview) }
            check.setOnClickListener {
                val photo = bound ?: return@setOnClickListener
                check.confirmTap()
                selectionEdited = true
                if (!selected.remove(photo)) {
                    if (selected.size < MAX_SHARE) selected.add(photo)
                    else android.widget.Toast.makeText(owner, owner.getString(R.string.friend_selection_limit, MAX_SHARE), android.widget.Toast.LENGTH_SHORT).show()
                }
                updateSelection()
            }
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val side=MeasureSpec.getSize(widthMeasureSpec)
            val bitmap=(picture.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            val ratio=if(bitmap==null) 1f else bitmap.height.toFloat()/bitmap.width
            val height=if(photos.size==1) minOf(owner.px(354),(side*ratio.coerceIn(.5f,1f)).toInt()) else side
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }

        fun updateCheck() {
            check.isChecked = bound in selected
            if (pictureChecked != check.isChecked) {
                val scale = if (check.isChecked) .955f else 1f
                picture.animate().cancel()
                if (pictureChecked == null || picture.drawable == null || !android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    picture.scaleX = scale
                    picture.scaleY = scale
                } else {
                    picture.animate().scaleX(scale).scaleY(scale).setDuration(StateMotion).setInterpolator(settle).start()
                }
                pictureChecked = check.isChecked
            }
            check.isEnabled = !busy
            picture.isEnabled = !busy
        }

        fun bind(position: Int, photo: PhotoRevision) {
            picture.contentDescription = owner.getString(R.string.friend_open_photo, position + 1)
            check.contentDescription = owner.getString(R.string.friend_choose_photo, position + 1)
            if (bound == photo) { updateCheck(); return }
            unbind()
            bound = photo
            updateCheck()
            if (disposed) return
            val cancellation = CancellationSignal()
            signal = cancellation
            val target=if(photos.size==1) 720 else 360
            val load = Runnable {
                val bitmap: Bitmap? = try {
                    cancellation.throwIfCanceled()
                    val uri = resolvePhoto(photo)
                    if (uri?.scheme == "content" && uri.authority == MediaStore.AUTHORITY && owner.photoAccess()) {
                        owner.contentResolver.loadThumbnail(uri, Size(target,target), cancellation)
                    } else null
                } catch (_: OperationCanceledException) { null }
                  catch (_: IOException) { null }
                  catch (_: SecurityException) { null }
                  catch (_: IllegalArgumentException) { null }
                  catch (_: IllegalStateException) { null }
                owner.runOnUiThread {
                    if (!disposed && !cancellation.isCanceled && bound == photo && owner.photoAccess()) {
                        // Keep both ends of a wide group photo visible during review.
                        picture.scaleType = if (bitmap != null && bitmap.width > bitmap.height * 1.2f) ImageView.ScaleType.FIT_CENTER
                            else ImageView.ScaleType.CENTER_CROP
                        picture.setImageBitmap(bitmap)
                        if(photos.size==1) requestLayout()
                    } else bitmap?.recycle()
                }
            }
            task = load
            worker.execute(load)
        }

        fun unbind() {
            signal?.cancel()
            task?.let { worker.remove(it) }
            signal = null
            task = null
            bound = null
            pictureChecked = null
            picture.animate().cancel()
            check.animate().cancel()
            check.scaleX = 1f
            check.scaleY = 1f
            picture.setImageDrawable(null)
        }
    }

    fun dispose() {
        disposed = true
        replacePhotos(emptyList())
        worker.shutdownNow()
    }

    private companion object { const val MAX_SHARE = 100 }
}
