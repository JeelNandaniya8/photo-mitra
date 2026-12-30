package org.jeelunbound.photofriends

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.jeelunbound.photofriends.gallery.AndroidGalleryMatcher

/** Photos are the primary destination. Sample assets never represent user or friend data. */
class MainActivity : PhotoScreen() {
    private lateinit var stage: LinearLayout
    private lateinit var contentRoot: FrameLayout
    private lateinit var cover: FrameLayout
    private lateinit var toolbar: LinearLayout
    private lateinit var navigation: LinearLayout
    private var lastTab: Mark? = null
    private var devicePage = 0
    private var densityStep = 0
    private val compact get() = resources.configuration.screenHeightDp < 480
    private var gallery: PhotoGrid? = null
    private var photoFocusOnReturn: GalleryFocus? = null
    private var sample = false
    private var people = false
    private var ready = false
    private var inbox: PeopleInbox? = null
    private var position: InboxPosition? = null
    private var backCallback: android.window.OnBackInvokedCallback? = null
    private var scrollState = GalleryScrollState()
    private var renderedSample = false
    private var connected: ConnectedInboxSource? = null
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        densityStep = savedInstanceState?.getInt("density") ?: 0
        devicePage = savedInstanceState?.getInt("library_page") ?: 0
        if (intent.getBooleanExtra("connected_photo_inbox", false)) connected = LocalConnectedInbox.source(this)
        sample = savedInstanceState?.getBoolean("sample") ?: intent.getBooleanExtra("show_sample", false)
        people = savedInstanceState?.getBoolean("people") ?: (connected != null || (!sample && getPreferences(MODE_PRIVATE).getBoolean("has-local-friends", false)))
        position = lastNonConfigurationInstance as? InboxPosition
        scrollState = GalleryScrollState.restore(savedInstanceState?.getInt("device_scroll", 0) ?: 0, savedInstanceState?.getInt("sample_scroll", 0) ?: 0)
        val root = FrameLayout(this)
        val layout = column(this)
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(px(22), 0, px(12), 0); minimumHeight = px(56) }
        bar.addView(FrameLayout(this), LinearLayout.LayoutParams(0,-2,1f))
        if (connected != null) bar.addView(icon(Mark.PRIVACY,getString(R.string.privacy)) {
            showPrivacy()
        }.apply { id=R.id.privacy_action })
        toolbar = bar
        layout.addView(bar)
        stage = column(this)
        layout.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        navigation = column(this)
        layout.addView(navigation)
        root.addView(layout)
        contentRoot = root
        cover = FrameLayout(this)
        install(root,underlay=cover)
        ready = true
    }

    private fun openFinder() {
        lastTab = Mark.FINDER
        startActivityForResult(Intent(this,PhotoFinderActivity::class.java).putExtra("fromPeople",people),OPEN_FINDER)
    }

    private fun render() {
        val restorePhotoFocus = photoFocusOnReturn
        photoFocusOnReturn = null
        rememberScroll()
        releaseInbox()
        gallery?.dispose(); gallery = null
        stage.removeAllViews(); navigation.removeAllViews()
        val current = if(people) Mark.PEOPLE else Mark.PHOTOS
        if (connected == null) navigation.addView(albumDock(current,lastTab) { mark ->
            if(mark == Mark.FINDER) {
                openFinder()
            } else {
                people = mark==Mark.PEOPLE
                render()
            }
        })
        if (lastTab != null && lastTab != current) stage.appear(5, 180)
        lastTab = current
        val welcome = !people && !sample && !photoAccess()
        val first = welcome && !getPreferences(MODE_PRIVATE).getBoolean("photo-permission-requested", false)
        navigation.visibility = if (first) View.GONE else View.VISIBLE
        toolbar.visibility = if (compact && !welcome) View.GONE else View.VISIBLE
        val title = toolbar.getChildAt(0) as FrameLayout
        title.removeAllViews()
        immersiveCover(contentRoot,first)
        if (!first) cover.removeAllViews()
        if (connected == null) {
            toolbar.removeViews(1,toolbar.childCount-1)
            val tint = if (first) R.color.viewer_ink else R.color.ink
            toolbar.addView(icon(Mark.ACCOUNT,getString(R.string.account_settings),tint) {
                startActivity(Intent(this,SignupActivity::class.java))
            }.apply { id=R.id.account_action })
            toolbar.addView(icon(Mark.PRIVACY,getString(R.string.privacy),tint) { showPrivacy() }
                .apply { id=R.id.privacy_action })
        }
        if (welcome) {
            if (first) {
                if (cover.childCount==0) cover.addView(coverPhoto())
                title.addView(wordmark())
                stage.addView(openingActions(::openFinder,::explainPhotoPermission,
                    { sample=true; render() },{ people=true; render() }),LinearLayout.LayoutParams(-1,0,1f))
            } else {
                title.addView(pageTitle(getString(R.string.photos_tab)))
                renderPermission()
            }
            return
        }
        if (people) {
            if (connected == null) title.addView(pageTitle(getString(R.string.people_tab)))
            renderPeople()
            return
        }
        val heading = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(AlbumInset),0,px(12),0)
        }
        val photosTitle = pageTitle(getString(R.string.photos_tab), if (compact) 24f else 36f)
        if (compact) heading.addView(photosTitle, LinearLayout.LayoutParams(0,-2,1f))
        else title.addView(photosTitle)
        fun textAction(label: Int, id: Int, click: () -> Unit) = button(getString(label), false, click).apply {
            this.id = id
            textSize = 14f
            setPadding(px(12), px(8), px(12), px(8))
        }
        val summary = text("",15f,color=R.color.secondary)
        if (!compact) heading.addView(summary,LinearLayout.LayoutParams(0,-2,1f))
        if (sample) heading.addView(textAction(R.string.exit_preview, R.id.sample_exit) { sample = false; render() })
        else heading.addView(textAction(R.string.access_manage, R.id.photo_access, ::explainPhotoPermission))
        if (sample) {
            summary.setTextColor(getColor(R.color.accent))
            summary.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        renderedSample = sample
        gallery = PhotoGrid(this, heading) { count, isSample ->
            summary.visibility = if (count == null) View.GONE else View.VISIBLE
            summary.text = when {
                count == null -> getString(R.string.library_failed)
                isSample -> resources.getQuantityString(R.plurals.sample_summary, count, count)
                Build.VERSION.SDK_INT>=34 && checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)!=PackageManager.PERMISSION_GRANTED ->
                    "Limited access · "+resources.getQuantityString(R.plurals.photo_count,count,count)
                else -> resources.getQuantityString(R.plurals.photo_count, count, count)
            }
        }.also {
            it.onFocusedPhotoOpened = { focus -> photoFocusOnReturn = focus }
            stage.addView(it, LinearLayout.LayoutParams(-1, 0, 1f))
            it.densityStep=densityStep
            it.page = if (sample) 0 else devicePage
            it.onPage = { page -> devicePage = page }
            it.load(sample, scrollState.offsetFor(sample), restorePhotoFocus)
        }
    }

    private fun renderPermission() {
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val empty = formColumn()
        empty.addView(emblem(Mark.PHOTOS))
        empty.addView(pageTitle(getString(R.string.access_intro),30f),block(this,20))
        val description = if (Build.VERSION.SDK_INT >= 34) R.string.access_description else R.string.access_description_library
        empty.addView(text(getString(description),16f,color=R.color.secondary),block(this,10))
        empty.addView(button(getString(R.string.access_action),action=::explainPhotoPermission)
            .apply { id=R.id.photo_access },block(this,24))
        empty.addView(button(getString(R.string.explore_sample),false) { sample=true;render() }
            .apply { id=R.id.sample_action },block(this,6))
        scroll.addView(empty)
        stage.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private companion object { const val OPEN_FINDER = 82 }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode == OPEN_FINDER && resultCode == RESULT_OK) people=data?.getBooleanExtra("people",people) ?: people
    }

    private val galleryMatcher = lazy { connected?.matcher() ?: AndroidGalleryMatcher(applicationContext) }

    private fun renderPeople() {
        inbox = PeopleInbox(this, stage, galleryMatcher.value, position, ::explainPhotoPermission, ::setDetailVisible, connected) { paired ->
            getPreferences(MODE_PRIVATE).edit().putBoolean("has-local-friends", paired).apply()
        }.also { it.load() }
        if (Build.VERSION.SDK_INT >= 33) {
            val callback = android.window.OnBackInvokedCallback { backFromPeople() }
            backCallback = callback
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        }
    }

    private fun setDetailVisible(detail: Boolean) {
        val visibility = if (detail) View.GONE else View.VISIBLE
        toolbar.visibility = if (compact && people) View.GONE else visibility
        navigation.visibility = visibility
    }

    private fun backFromPeople() {
        if (inbox?.back() != true) {
            if (connected != null) finish() else { people = false; render(); position = null }
        }
    }

    // API 33+ registers the platform predictive back callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Compatibility with Android 10–12 system Back.")
    override fun onBackPressed() {
        if (people) backFromPeople() else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    private fun releaseInbox() {
        inbox?.let { if (people) position = it.position(); it.dispose() }
        inbox = null
        setDetailVisible(false)
        if (Build.VERSION.SDK_INT >= 33) backCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        backCallback = null
    }

    override fun onRetainNonConfigurationInstance(): Any? = inbox?.position() ?: position

    private fun showPrivacy() {
        AlertDialog.Builder(this).setTitle(R.string.privacy_title).setMessage(R.string.privacy_body)
            .setNeutralButton(R.string.sample_credits) { _, _ -> AlertDialog.Builder(this).setTitle(R.string.sample_credits).setMessage(R.string.sample_credits_body).setPositiveButton(R.string.done, null).show() }
            .setPositiveButton(R.string.done, null).show()
    }

    private fun explainPhotoPermission() {
        AlertDialog.Builder(this).setTitle(R.string.permission_title).setMessage(R.string.permission_body)
            .setNegativeButton(R.string.not_now, null).setPositiveButton(R.string.continue_action) { _, _ -> requestPhotoAccess() }.show()
    }
    private fun requestPhotoAccess() {
        val permissions = when {
            Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
            else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val asked = getPreferences(MODE_PRIVATE).getBoolean("photo-permission-requested", false)
        val limited = Build.VERSION.SDK_INT >= 34 && checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED
        if (checkSelfPermission(permissions.first()) == PackageManager.PERMISSION_GRANTED || (asked && !limited && !shouldShowRequestPermissionRationale(permissions.first()))) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } else {
            getPreferences(MODE_PRIVATE).edit().putBoolean("photo-permission-requested", true).apply()
            requestPermissions(permissions, 1)
        }
    }
    override fun onResume() {
        super.onResume()
        resumed = true
        // Only bundled samples can survive a return without an access refresh.
        val reuseSamples = sample && renderedSample && !people && lastTab == Mark.PHOTOS &&
            gallery != null && photoFocusOnReturn == null
        if (ready && !reuseSamples) render()
    }

    override fun onPause() { resumed = false; releaseInbox(); super.onPause() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && resumed) render()
    }
    private fun rememberScroll() {
        gallery?.let { densityStep=it.densityStep;scrollState = scrollState.remember(renderedSample, it.scrollY) }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        rememberScroll()
        outState.putInt("density",densityStep)
        outState.putInt("library_page",devicePage)
        outState.putBoolean("sample", sample); outState.putBoolean("people", people)
        outState.putInt("device_scroll", scrollState.deviceOffset); outState.putInt("sample_scroll", scrollState.sampleOffset)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
        releaseInbox()
        if (galleryMatcher.isInitialized()) galleryMatcher.value.close()
        gallery?.dispose()
        super.onDestroy()
    }
}
