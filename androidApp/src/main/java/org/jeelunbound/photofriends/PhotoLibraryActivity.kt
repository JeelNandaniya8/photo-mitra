package org.jeelunbound.photofriends

import android.os.Bundle
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Secondary standalone entry used by the native library checks. */
class PhotoLibraryActivity : PhotoScreen() {
    private lateinit var gallery: PhotoGrid
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val body = column(this)
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(12), px(8), px(20), px(8)) }
        header.addView(icon(Mark.BACK, getString(R.string.library_back)) { finish() })
        header.addView(text(getString(R.string.library_title), 23f, true), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(8) })
        body.addView(header)
        val summary = text(getString(R.string.device_library), 14f, color = R.color.secondary).apply { setPadding(px(20), px(8), px(20), px(4)) }
        body.addView(summary)
        gallery = PhotoGrid(this) { count, _ -> summary.text = if (count == null) getString(R.string.library_failed) else resources.getQuantityString(R.plurals.photo_count, count, count) }
        body.addView(gallery, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(body); install(root)
    }
    override fun onResume() { super.onResume(); gallery.load(false) }
    override fun onDestroy() { gallery.dispose(); super.onDestroy() }
}
