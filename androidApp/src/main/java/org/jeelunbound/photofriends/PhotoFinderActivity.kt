package org.jeelunbound.photofriends

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.finder.*
import org.jeelunbound.photofriends.sharing.AndroidShareHandoff
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class PhotoFinderActivity : PhotoScreen() {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var body: LinearLayout
    private var scope: FinderScope? = null
    private var guestGrant: android.net.Uri? = null
    private var control = SearchControl()
    private var source: FinderSource? = null
    private var album = ""
    private var available = listOf<Person>()
    private var chosen = linkedSetOf<Person>()
    private var search: FinderSearch? = null
    private val review = FinderReview()
    private val hits get() = review.hits
    private val visible get() = review.visible
    private val selected get() = review.selected
    private var selectedTab: Button? = null
    private var previewChoice: Button? = null
    private var exportDialog: AlertDialog? = null
    private var state = SearchState.PAUSED
    private var status: SearchUpdate? = null
    private var meter: ProgressBar?=null
    private var progress: TextView? = null
    private var pause: Button? = null
    private var endSearch: Button? = null
    private var clearSelection:Button?=null
    private var select: Button? = null
    private var save: Button? = null
    private var share: Button? = null
    private var grid: GridView? = null
    private var placeholder: TextView? = null
    private var previewHit: FinderHit? = null
    private var viewing = false
    private var previewTicket = 0
    private var picking = false
    private var inFlight = false
    private val foreground = AtomicBoolean()
    private val thumbnails = object : LruCache<String,Bitmap>(8*1024*1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private var thumbnailPending = false
    private var fillPosted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false)
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,::back)
        }
        install(root)
        home()
    }
    private fun message(value: String) = Toast.makeText(this,value,Toast.LENGTH_LONG).show()
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun weight() = LinearLayout.LayoutParams(0,-2,1f)
    private fun fillSpace() = LinearLayout.LayoutParams(-1,0,1f)
    private fun action(label: String, click: () -> Unit) = button(label,false,click).apply {
        setPadding(px(12),px(8),px(12),px(8)); textSize = 15f
    }
    private fun screen(scroll: Boolean, back: () -> Unit) {
        root.removeAllViews()
        val frame = column(this)
        if(source!=null) frame.addView(screenBar(getString(R.string.finder_title),"Back",back))

        body = if (scroll) formColumn() else column(this)
        if (scroll) frame.addView(ScrollView(this).apply { addView(body) },fillSpace())
        else frame.addView(body,fillSpace())
        if(source==null) frame.addView(albumDock(Mark.FINDER,
            if(intent.getBooleanExtra("fromPeople",false)) Mark.PEOPLE else Mark.PHOTOS) { mark ->
            setResult(RESULT_OK,Intent().putExtra("people",mark==Mark.PEOPLE))
            finish()
        })
        root.addView(frame)
        body.appear()
    }
    private fun note(value: String) { body.addView(text(value,16f,color=R.color.secondary),block(this,12)) }
    private fun home() {
        clear()
        screen(true,::finish)
        body.addView(pageTitle(getString(R.string.finder_title)))
        note(getString(R.string.finder_intro))
        val sources = listOf(
            Triple("Choose a folder","Includes subfolders",Mark.FOLDER),
            Triple("Select photos","Pick from your library",Mark.PHOTOS),
            Triple("Open ZIP archive","Search without unpacking",Mark.ZIP),
            Triple("Google Drive","Import files or a ZIP. Links unavailable.",Mark.CLOUD)
        )
        val paired = resources.configuration.run { screenWidthDp >= 320 && fontScale < 1.2f }
        val coverHeight = (minOf(520,resources.configuration.screenWidthDp - 48) - 8) / 2
        val compactCover = coverHeight < 164
        if (!paired && resources.configuration.screenHeightDp >= 680) {
            body.addView(contactStrip(R.drawable.print_3,R.drawable.print_4,R.drawable.print_5,true).apply {
                (layoutParams as LinearLayout.LayoutParams).topMargin = px(16)
            })
        }
        val choices = row().apply { gravity = Gravity.TOP }
        if (paired) body.addView(choices,block(this,24))
        sources.forEachIndexed { i,(title,hint,mark) ->
            val lead = i < 2 && paired
            val item = row().apply {
                if (lead) {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.START
                }
                minimumHeight = px(72)
                background = pressable()
                if (lead) {
                    val art = if (i == 0) R.drawable.print_3 else R.drawable.print_4
                    addView(FrameLayout(context).apply {
                        background=fill(R.color.surface,22)
                        clipToOutline=true
                        addView(printImage(art))
                        addView(View(context).apply {
                            background=android.graphics.drawable.GradientDrawable(
                                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                                intArrayOf(0x78010C10,0))
                        })
                        addView(PhotoMark(context,mark,R.color.viewer_ink).apply {
                            background=glass(24,true)
                        },FrameLayout.LayoutParams(px(42),px(42),Gravity.BOTTOM or Gravity.START).apply {
                            marginStart=px(12)
                            bottomMargin=px(12)
                        })
                    },LinearLayout.LayoutParams(-1,px((coverHeight*1.38).toInt())))
                    foreground = pressable()
                } else setPadding(0,px(12),0,px(12))
                val symbol = PhotoMark(context,mark,R.color.accent)
                val name = text(title,if (lead && compactCover) 16f else 17f,true)
                if (lead) {
                    addView(name,block(context,10))
                    addView(text(hint,14f,color=R.color.secondary),block(context,4))
                } else {
                    addView(symbol,LinearLayout.LayoutParams(px(28),px(28)))
                    addView(column(context).apply {
                        addView(name)
                        addView(text(hint,14f,color=R.color.secondary),block(context,4))
                    },weight().apply { marginStart=px(12) })
                    addView(PhotoMark(context,Mark.NEXT,R.color.secondary),LinearLayout.LayoutParams(px(24),px(24)))
                }
                for (child in 0 until childCount) getChildAt(child).importantForAccessibility =
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                contentDescription="$title, $hint"
                isFocusable = true
                setOnClickListener { if(i==3) drive() else pick(i+1) }
            }
            if (lead) choices.addView(item,LinearLayout.LayoutParams(0,-1,1f).apply { if (i==1) marginStart=px(8) })
            else body.addView(item,block(this,if(i==2 && paired) 28 else if(i==0) 12 else 0))
        }
    }
    private fun drive() {
        if (!DriveAccess.folderEnabled) {
            AlertDialog.Builder(this).setTitle(R.string.finder_from_drive)
                .setMessage(R.string.finder_drive)
                .setPositiveButton(R.string.finder_choose_files) { _,_ -> pick(2) }
                .setNeutralButton(R.string.finder_choose_zip) { _,_ -> pick(3) }
                .setNegativeButton(android.R.string.cancel,null).show()
            return
        }
        val link = EditText(this).apply {
            hint = "https://drive.google.com/drive/folders/…"
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val wifi = CheckBox(this).apply { setText(R.string.finder_wifi); isChecked = true; minHeight = px(48) }
        val area = formColumn().apply { addView(link); addView(wifi) }
        AlertDialog.Builder(this).setTitle("Google Drive").setMessage(getString(R.string.finder_drive_visible))
            .setView(area).setNegativeButton("Close",null).setNeutralButton("Choose files") { _,_ -> pick(2) }
            .setPositiveButton("Check link") { _,_ ->
                val parsed = runCatching { DriveFolder.parse(link.text.toString().trim()) }.getOrNull()
                link.text.clear()
                if (parsed == null) message("Use a drive.google.com folder link.")
                else {
                    val transport = DriveAccess.transport(this,parsed,wifi.isChecked,control)
                    if (transport == null) message("Valid link format. Direct Drive access is unavailable.")
                    else openAlbum(DrivePhotos(parsed,transport,control),"Drive folder")
                }
            }.show()
    }
    private fun pick(code: Int) {
        val intent = Intent(if (code==1) Intent.ACTION_OPEN_DOCUMENT_TREE else Intent.ACTION_OPEN_DOCUMENT)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (code != 1) {
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            intent.type = if (code==3) "application/zip" else "image/*"
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,code==2)
        }
        picking = true
        try { startActivityForResult(intent,code) }
        catch (_: Exception) { picking = false; message("File picker unavailable.") }
    }
    override fun onActivityResult(requestCode: Int,resultCode: Int,data: Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        picking = false
        if (requestCode == 6 && source != null) { loadPeople(); return }
        if (resultCode != RESULT_OK || data == null) return
        val docs = Documents(applicationContext,control)
        try {
            val clip = data.clipData
            val uris = if (clip == null) listOf(requireNotNull(data.data)) else {
                require(clip.itemCount in 1..10000)
                List(clip.itemCount) { requireNotNull(clip.getItemAt(it).uri) }
            }
            require(uris.all { it.scheme == "content" })
            when (requestCode) {
                1 -> openAlbum(docs.folder(uris.single()),"Folder and subfolders")
                2 -> {
                    val photos = docs.photos(uris)
                    openAlbum(photos, if (photos.total == 1) "1 chosen photo" else "${photos.total} chosen photos")
                }
                3 -> openAlbum(ZipPhotos({docs.open(uris.single())},docs.control,uris.single()) { docs.requireGrant(uris.single()) },"ZIP archive")
                5 -> guest(docs.file(uris.single()))
            }
        } catch (_: Exception) { message("Choose a readable folder or file.") }
    }
    private fun openAlbum(input: FinderSource, title: String) {
        source = input
        album = title
        loadPeople()
    }
    private fun loadPeople() {
        available.forEach { it.face.embedding.clearTransient() }
        available = emptyList()
        guestGrant = null
        scope?.close()
        val access = FinderScope(this)
        scope = access
        chosen.clear()
        screen(true,::home)
        note("Checking who you can search for…")
        val token = control
        worker.execute {
            val people = runCatching { access.people() }.getOrNull()
            runOnUiThread {
                if (token.cancelled || scope !== access) return@runOnUiThread
                if (people == null) { home(); message("Unlock your verified account or check your saved reference."); return@runOnUiThread }
                available = people
                choosePeople()
            }
        }
    }
    // The frame marks a display portrait chosen by hand. It never detects or enrols a face.
    private fun personStrip(onChange:()->Unit) {
        val people=available.map { person ->
            val id=person.face.friendId
            val print=if(scope?.uid==null && id!="guest" && id!="self") displayPrint(id,person.version) else null
            person to Portrait(id,person.label,print)
        }.sortedWith(compareBy({it.second.print==null},{it.second.name.lowercase(java.util.Locale.ROOT)}))
        val hero=FrameLayout(this).apply {
            background=fill(R.color.surface,24)
            clipToOutline=true
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val compact=resources.configuration.run { fontScale>1.3f || screenHeightDp<520 || screenWidthDp>screenHeightDp }
        val height=resources.configuration.run { minOf(screenWidthDp-50, (screenHeightDp*.33f).toInt(),320) }
        if(!compact) body.addView(hero,block(this,12).apply { this.height=px(height) })
        fun focus(p:Portrait,selected:Boolean) {
            if(compact) return
            hero.removeAllViews()
            val image=portrait(p)
            if(image is ImageView) image.framePrint(.21f)
            hero.addView(image)
            if(p.print!=null) hero.addView(focusFrame(),FrameLayout.LayoutParams(
                px((height*.53).toInt()),px((height*.58).toInt()),Gravity.CENTER_HORIZONTAL).apply {
                    topMargin=px(height/10)
                })
            hero.addView(text((if(selected) "✓  " else "")+p.name,17f,true,R.color.viewer_ink).apply {
                background=glass(25,true)
                setPadding(px(18),px(9),px(18),px(9))
                maxLines=1
                ellipsize=android.text.TextUtils.TruncateAt.END
            },FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin=px(14)
            })
        }
        val strip=row().apply { gravity=Gravity.TOP }
        body.addView(HorizontalScrollView(this).apply {
            addView(strip)
            isHorizontalScrollBarEnabled=false
        },block(this,12))
        people.forEach { (person,p) ->
            val tile=column(this).apply { gravity=Gravity.CENTER_HORIZONTAL }
            val thumb=FrameLayout(this)
            tile.addView(thumb,LinearLayout.LayoutParams(px(62),px(62)))
            val check=CheckBox(this).apply {
                text=person.label
                textSize=15f
                buttonDrawable=null
                gravity=Gravity.CENTER
                setPadding(px(5),0,px(5),0)
                isSaveEnabled=false
                isChecked=person in chosen
            }
            fun refresh() {
                thumb.removeAllViews()
                thumb.addView(roundPortrait(p,check.isChecked))
                if(check.isChecked) thumb.addView(text("✓",14f,true,R.color.canvas).apply {
                    background=fill(R.color.accent,18)
                    gravity=Gravity.CENTER
                },FrameLayout.LayoutParams(px(22),px(22),Gravity.END or Gravity.BOTTOM))
            }
            refresh()
            check.setOnCheckedChangeListener { _,yes ->
                if (yes) chosen.add(person) else chosen.remove(person)
                onChange()
                refresh()
                focus(p,yes)
            }
            tile.addView(check)
            tile.contentDescription=person.label
            tile.isFocusable=true
            tile.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES
            tile.accessibilityDelegate=object:View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host:View,info:android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host,info)
                    info.className=CheckBox::class.java.name
                    info.isCheckable=true
                    info.isChecked=check.isChecked
                }
            }
            check.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            check.isFocusable=false
            check.isClickable=false
            thumb.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            tile.setOnClickListener { thumb.confirmTap();check.toggle() }
            strip.addView(tile,LinearLayout.LayoutParams(-2,-2).apply { marginEnd=px(10) })
        }
        val first=people.firstOrNull { it.first in chosen } ?: people.first()
        focus(first.second, first.first in chosen)
    }

    private fun choosePeople() {
        screen(true,::home)
        body.addView(albumHeading(album))
        body.addView(pageTitle("Who should we find?",32f),block(this,14))
        val consent = CheckBox(this).apply { setText(R.string.finder_consent); minHeight = px(56); isSaveEnabled=false }
        val start = button("Start search") { if (consent.isChecked) begin() }
        fun sync() {
            start.isEnabled = chosen.isNotEmpty() && consent.isChecked
            start.text = when(chosen.size) {
                0 -> "Start search"
                1 -> "Find "+chosen.first().label
                else -> "Find "+chosen.size+" people"
            }
        }
        if (available.isNotEmpty()) {
            personStrip { consent.isChecked=false;sync() }
            if (scope?.uid == null && available.any { it.face.friendId !in setOf("self","guest") })
                note("Only choose paired friends who agreed to this album search.")
            body.addView(consent,block(this,6))
            consent.setOnCheckedChangeListener { _,_ -> sync() }
            sync()
            body.addView(start,block(this,8))
            body.addView(text("Matching stays on this device",14f,color=R.color.secondary).apply {
                gravity=Gravity.CENTER
            },block(this,9))
        }
        if (available.none { it.face.friendId=="self" }) {
            body.addView(action("Set up my face reference") {
                val enrollment = Intent(this,LocalFaceReferenceActivity::class.java)
                scope?.uid?.let { enrollment.putExtra(LocalFaceReferenceActivity.EXTRA_ACCOUNT,it) }
                picking = true
                startActivityForResult(enrollment,6)
            }.apply { background=pressable(R.color.surface,ControlRadius) },block(this,14))
        }
        val temporary = available.firstOrNull { it.face.friendId == "guest" }
        body.addView(action(if (temporary == null) "Add a guest for this search" else "Remove guest reference") {
            if (temporary != null) {
                temporary.face.embedding.clearTransient()
                guestGrant = null
                chosen.remove(temporary)
                available = available - temporary
                choosePeople()
            } else AlertDialog.Builder(this).setTitle(R.string.finder_temp).setMessage(R.string.finder_temp_notice)
                .setPositiveButton("I agree · choose my portrait") { _,_ -> pick(5) }
                .setNegativeButton("Cancel",null).show()
        }.apply { background=pressable(R.color.surface,ControlRadius) },block(this,8))
        note(getString(R.string.finder_info))
    }
    private fun guest(file: FinderFile) {
        if (scope==null) return
        screen(true,::home)
        note("Checking portrait…")
        val token = control
        worker.execute {
            val face = runCatching {
                val bytes = file.read()
                try {
                    val image = decodePhoto(bytes).bitmap
                    try { OpenCvFaceAnalyzer.get(applicationContext).analyzeSingleFace(image)?.embedding }
                    finally { image.recycle() }
                } finally { bytes.fill(0) }
            }.getOrNull()
            runOnUiThread {
                if (token.cancelled || !foreground.get()) { face?.clearTransient(); return@runOnUiThread }
                if (face == null) message("Choose a clear portrait of one consenting person.")
                else {
                    val person = Person("Guest · this search only",FriendReference("guest",face),"temporary")
                    guestGrant = file.permission as? android.net.Uri
                    available = available + person
                    chosen.add(person)
                }
                choosePeople()
            }
        }
    }

    private var pumping = false
    private var uncertainCount = 0
    private var overlay: View? = null
    private fun begin() {
        val access = scope ?: return
        val input = source ?: return
        if (!access.active()) return lost()
        if (chosen.isEmpty() || chosen.size > 128) return message("Select up to 128 people.")
        val token = control
        val portrait = guestGrant.takeIf { chosen.any { it.face.friendId=="guest" } }
        val documents = Documents(applicationContext,token)
        search = FinderSearch(input,token,chosen.map { it.face },{
            if (portrait != null) documents.requireGrant(portrait)
            access.active()
        },
            { underPressure(applicationContext) },
            { OpenCvFaceAnalyzer.get(applicationContext).analyze(it).map { face -> face.embedding } },
            { key,image ->
                val scale = minOf(1.0, 300.0 / maxOf(image.width,image.height))
                val small = if (scale == 1.0) image else Bitmap.createScaledBitmap(
                    image, maxOf(1, (scale * image.width).toInt()), maxOf(1, (scale * image.height).toInt()), true
                )
                if (!token.cancelled) {
                    thumbnails.put(key, if (small===image) image.copy(Bitmap.Config.ARGB_8888,false) else small)
                    if (token.cancelled) thumbnails.remove(key)
                }
            })
        state = SearchState.RUNNING
        results()
        pump()
    }
    private fun pump() {
        val task = search ?: return
        if (pumping || state != SearchState.RUNNING || !foreground.get()) return
        pumping = true
        worker.execute {
            val update = runCatching { task.step() }.getOrNull()
            runOnUiThread {
                if (task !== search) return@runOnUiThread
                pumping = false
                if (update == null || scope?.active()!=true) return@runOnUiThread lost()
                status = update
                if (update.state != SearchState.RUNNING || !task.paused) state = update.state
                if (update.hits.isNotEmpty()) {
                    val previousSize = visible.size
                    review.append(update.hits)
                    uncertainCount += update.hits.count { it.uncertain }
                    if (visible.size != previousSize) adapter.notifyDataSetChanged()
                }
                refresh()
                pump()
            }
        }
    }
    private fun stopReading() {
        search?.paused = true
        if (state == SearchState.RUNNING) state = SearchState.PAUSED
        refresh()
    }
    private fun rail(items: LinearLayout) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = true
        addView(items)
        setPadding(px(10),0,px(10),0)
    }
    private fun results() {
        screen(false,::home)
        val header = column(this)
        meter = ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
            importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        header.addView(meter,block(this).apply { height=px(4) })
        progress = text("",18f,true).apply { setPadding(px(18),px(4),px(18),px(6)) }
        header.addView(progress)
        val controls = row()
        pause = action("Pause") {
            if (state == SearchState.RUNNING) stopReading()
            else if (!inFlight && !pumping) {
                search?.paused = false
                state = SearchState.RUNNING
                refresh()
                pump()
            }
        }
        controls.addView(pause)
        endSearch = action("Cancel") { home() }
        controls.addView(endSearch)
        select = action("Select confirmed") {
            if (inFlight) return@action
            review.selectConfirmed()
            adapter.notifyDataSetChanged()
            refresh()
        }
        controls.addView(select)
        clearSelection = action(getString(R.string.finder_clear_shown)) {
            if (inFlight) return@action
            review.clearShown()
            adapter.notifyDataSetChanged()
            refresh()
        }
        controls.addView(clearSelection)
        header.addView(rail(controls))
        val filters = row()
        fun tab(name: String, mode: FinderTab, id: String? = null): Button {
            val index = filters.childCount
            val option = action(name) {
                review.show(mode, id)
                for (i in 0 until filters.childCount) {
                    val child = filters.getChildAt(i) as Button
                    highlight(child,i == index)
                }
                grid?.setSelection(0)
                adapter.notifyDataSetChanged()
                refresh()
            }
            highlight(option, mode == review.tab)
            filters.addView(option)
            return option
        }
        tab("All", FinderTab.ALL)
        selectedTab = tab(getString(R.string.finder_selected, selected.size), FinderTab.SELECTED)
        tab("Uncertain", FinderTab.UNCERTAIN)
        chosen.forEach { tab(it.label, FinderTab.PERSON, it.face.friendId) }
        header.addView(rail(filters))
        body.addView(object : ScrollView(this) {
            override fun onMeasure(widthMeasureSpec: Int,heightMeasureSpec: Int) {
                val limit = (MeasureSpec.getSize(heightMeasureSpec) * 0.54).toInt()
                super.onMeasure(widthMeasureSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST))
            }
        }.apply { addView(header) })
        val frame = FrameLayout(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = px(154)
            verticalSpacing = px(PrintGap)
            horizontalSpacing = px(PrintGap)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            setPadding(0,px(8),0,px(8))
            adapter = this@PhotoFinderActivity.adapter
        }
        frame.addView(grid)
        placeholder = text("",16f,color=R.color.secondary).apply { gravity = Gravity.CENTER; setPadding(px(18),0,px(18),0) }
        frame.addView(placeholder)
        body.addView(frame,fillSpace())
        val dock = row()
        save = action("Save") { confirm(false) }
        share = button("Share") { confirm(true) }
        dock.addView(save,weight())
        dock.addView(share,weight())
        dock.background=fill(R.color.canvas)
        dock.setPadding(px(12),px(6),px(12),px(6))
        body.addView(dock)
        refresh()
    }
    private fun highlight(tab: Button, active: Boolean) {
        tab.isSelected = active
        tab.setTextColor(getColor(if (active) R.color.canvas else R.color.secondary))
        tab.background=pressable(if(active) R.color.accent else null,ControlRadius)
        tab.invalidate()
    }
    private fun refresh() {
        if (search == null) return
        val done = state == SearchState.COMPLETE || state == SearchState.PARTIAL
        val label = when (state) {
            SearchState.RUNNING -> "Searching"
            SearchState.PAUSED -> "Paused"
            SearchState.CONTINUE -> "More to search"
            SearchState.COOL -> "Paused for heat or memory"
            SearchState.NETWORK -> "Waiting for connection"
            SearchState.COMPLETE -> if (source?.remote == true) "Visible files checked" else "Complete"
            SearchState.PARTIAL -> "Incomplete · skipped files or limit"
        }
        val u = status
        val count = (u?.scanned ?: 0).toString() + (source?.total?.let { " of $it" } ?: "")
        val details = buildString {
            if (inFlight) append("Preparing originals…") else append("$label · $count checked")
            append("\n${hits.size-uncertainCount} matches · $uncertainCount uncertain")
            if (u!=null && u.skipped>0) append(" · ${u.skipped} skipped")
            if (u!=null && u.duplicates>0) append(" · ${u.duplicates} duplicates")
            if (source?.remote == true) {
                val estimate = source?.knownBytes ?: 0L
                append("\n${(u?.bytes ?: 0L)/1024} KB scanned · about ${estimate/1024} KB listed so far")
            }
        }
        meter?.apply {
            val total=source?.total
            visibility=if(state==SearchState.RUNNING) View.VISIBLE else View.GONE
            isIndeterminate=total==null || total<=0
            if(total!=null && total>0){ max=total;progress=u?.scanned ?: 0 }
        }
        if (progress?.text?.toString() != details) {
            progress?.text = android.text.SpannableString(details).apply {
                val end = details.indexOf('\n')
                if (end > 0) {
                    setSpan(android.text.style.RelativeSizeSpan(.82f),0,end,33)
                    setSpan(android.text.style.ForegroundColorSpan(getColor(R.color.secondary)),0,end,33)
                }
            }
        }
        pause?.apply {
            visibility = if (done) View.GONE else View.VISIBLE
            val labelText = when(state) { SearchState.RUNNING -> "Pause"; SearchState.CONTINUE -> "Continue"; else -> "Resume" }
            if (text != labelText) text = labelText
            isEnabled = !inFlight && (state == SearchState.RUNNING || !pumping)
        }
        selectedTab?.let { option ->
            val countLabel = getString(R.string.finder_selected, selected.size)
            if (option.text != countLabel) option.text = countLabel
        }
        endSearch?.apply {
            val next = if (done) "New search" else "Cancel"
            if (text != next) text = next
        }
        val reviewing = review.tab == FinderTab.SELECTED
        clearSelection?.apply {
            visibility = if (review.selectedHere > 0) View.VISIBLE else View.GONE
            isEnabled = !inFlight
            val clearLabel = getString(if (reviewing || review.tab == FinderTab.ALL) R.string.finder_clear_all else R.string.finder_clear_shown)
            if (text != clearLabel) text = clearLabel
        }
        select?.visibility = if (reviewing || review.tab == FinderTab.UNCERTAIN) View.GONE else View.VISIBLE
        select?.isEnabled = review.canSelectConfirmed && !inFlight
        placeholder?.apply {
            visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
            if (visible.isEmpty()) {
                val hint = when {
                    reviewing -> getString(R.string.finder_nothing_selected)
                    state == SearchState.CONTINUE -> "Choose Continue to check more photos."
                    !done && state != SearchState.RUNNING -> "Resume the search to check more photos."
                    !done -> "Matches will appear as photos are checked."
                    review.tab == FinderTab.UNCERTAIN -> "No uncertain photos among those checked."
                    review.tab == FinderTab.PERSON -> "No matches for this person yet. Try All."
                    else -> "No matches in the photos checked. Try a different album."
                }
                if (text != hint) text = hint
            }
        }
        val enabled = selected.isNotEmpty() && !inFlight
        save?.apply {
            isEnabled = enabled
            val labelText = getString(R.string.finder_save, selected.size)
            if (text != labelText) text = labelText
        }
        share?.apply {
            val labelText = getString(R.string.finder_share, selected.size)
            isEnabled = enabled
            if (text != labelText) text = labelText
        }
    }

    private fun describe(hit: FinderHit) =
        (if (hit.uncertain) "Uncertain · " else "") + chosen.filter { it.face.friendId in hit.people }.joinToString { it.label }

    private inner class Cell : FrameLayout(this@PhotoFinderActivity) {
        var bound: FinderHit? = null
        fun showThumbnail(bitmap: Bitmap?) {
            photo.scaleType = if (bitmap != null && bitmap.width > 1.55f * bitmap.height)
                ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
            photo.setImageBitmap(bitmap)
        }
        val photo = ImageView(context).apply {
            scaleType=ImageView.ScaleType.CENTER_CROP
            background=fill(R.color.surface)
            isFocusable=true
        }
        val check = context.photoCheck()
        val unsure = text("Uncertain",13f,true).apply {
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(0xc0000000.toInt())
            gravity = Gravity.CENTER
        }
        init {
            addView(photo)
            addView(unsure,LayoutParams(-1,-2,Gravity.BOTTOM))
            addView(check,LayoutParams(px(48),px(48),Gravity.TOP or Gravity.END))
        }
        override fun onMeasure(w: Int,h: Int) = super.onMeasure(w,
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(w)*3/4,MeasureSpec.EXACTLY))
    }
    private val adapter = object : BaseAdapter() {
        override fun getCount() = visible.size
        override fun getItem(position: Int) = visible[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val hit = getItem(position)
            val cell = convertView as? Cell ?: Cell()
            val title = "Photo ${position+1}, ${describe(hit)}"
            cell.photo.contentDescription = "Preview $title"
            cell.photo.setOnClickListener { if (!inFlight) openPhoto(hit) }
            val changed = cell.bound !== hit
            if (changed) {
                cell.bound = hit
                cell.check.animate().cancel()
                cell.check.scaleX = 1f
                cell.check.scaleY = 1f
                cell.showThumbnail(thumbnails.get(hit.revision.revision))
            }
            if (cell.photo.drawable == null) requestThumbnails()
            cell.unsure.visibility = if (hit.uncertain) View.VISIBLE else View.GONE
            cell.check.contentDescription = title
            cell.check.isChecked = hit in selected
            if (changed || cell.photo.isSelected != cell.check.isChecked) {
                cell.photo.isSelected = cell.check.isChecked
                cell.photo.animate().cancel()
                cell.photo.scaleX = if (cell.check.isChecked) .94f else 1f
                cell.photo.scaleY = cell.photo.scaleX
            }
            cell.check.setOnClickListener {
                if (!inFlight) {
                    review.setChecked(hit, cell.check.isChecked)
                    if (review.tab == FinderTab.SELECTED) notifyDataSetChanged()
                    cell.check.confirmTap()
                    cell.photo.isSelected = cell.check.isChecked
                    val size = if (cell.check.isChecked) .94f else 1f
                    cell.photo.animate().cancel()
                    if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                        cell.photo.animate().scaleX(size).scaleY(size).setDuration(StateMotion).setInterpolator(settle).start()
                    } else {
                        cell.photo.scaleX = size
                        cell.photo.scaleY = size
                    }
                    refresh()
                } else cell.check.isChecked = hit in selected
            }
            return cell
        }
    }
    // A recycled grid cell can change owners during I/O. Resolve visible bindings
    // after layout and queue only one cache miss ahead of a preview or export.
    private val fillThumbnails = Runnable {
        fillPosted = false
        val list = grid ?: return@Runnable
        if (!foreground.get() || viewing || inFlight || thumbnailPending || scope == null) return@Runnable
        for (i in 0 until list.childCount) {
            val cell = list.getChildAt(i) as? Cell ?: continue
            val hit = cell.bound ?: continue
            if (cell.photo.drawable != null) continue
            val cached = thumbnails.get(hit.revision.revision)
            if (cached != null) cell.showThumbnail(cached)
            else if (!thumbnailPending) {
                thumbnailPending = true
                loadImage(hit, false)
            }
        }
    }

    private fun requestThumbnails() {
        val list = grid ?: return
        if (fillPosted || thumbnailPending || viewing || !foreground.get()) return
        fillPosted = true
        list.postOnAnimation(fillThumbnails)
    }

    private fun loadImage(hit: FinderHit, full: Boolean) {
        val ticket = previewTicket
        val token = control
        val auth = scope ?: return
        worker.execute {
            val bitmap = runCatching {
                hit.reviewed({ token.check(); if (!auth.active()) throw AccessLost() }) {
                    decodePhoto(it,if (full) 2048 else 300).bitmap
                }
            }.getOrNull()
            runOnUiThread {
                if (token !== control || token.cancelled || (full && ticket != previewTicket)) {
                    bitmap?.recycle()
                    return@runOnUiThread
                }
                if (!full) thumbnailPending = false
                if (bitmap == null || !auth.active()) return@runOnUiThread lost()
                if (full) {
                    (overlay as? ViewGroup)?.findViewWithTag<ImageView>("original")?.let { original ->
                        original.setImageBitmap(bitmap)
                        (overlay as? ViewGroup)?.findViewWithTag<View>("preview-loading")?.visibility = View.GONE
                        previewChoice?.isEnabled = true
                    }
                } else {
                    thumbnails.put(hit.revision.revision,bitmap)
                    grid?.let { list ->
                        for (i in 0 until list.childCount) {
                            val cell = list.getChildAt(i) as? Cell ?: continue
                            if (cell.bound === hit) cell.showThumbnail(bitmap)
                        }
                    }
                    requestThumbnails()
                }
            }
        }
    }
    private fun openPhoto(hit: FinderHit) {
        if (viewing) return
        if (scope?.active()!=true) return lost()
        stopReading()
        viewing = true
        previewHit = hit
        val layer = column(this)
        layer.setBackgroundColor(getColor(R.color.viewer_canvas))
        layer.addView(LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            addView(icon(Mark.CLOSE,"Back",R.color.viewer_ink,::closePhoto))
            addView(text("Preview",16f,true,R.color.viewer_ink))
        })
        val original=ImageView(this).apply {
            tag = "original"
            contentDescription = describe(hit)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val host = FrameLayout(this).apply {
            addView(original)
            addView(ProgressBar(context).apply {
                tag = "preview-loading"
                contentDescription = getString(R.string.finder_loading_photo)
            }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        }
        layer.addView(host,fillSpace())
        PhotoGestures(original,original,::closePhoto) {
            val show=layer.getChildAt(0).visibility!=View.VISIBLE
            for(i in 0 until layer.childCount) if(layer.getChildAt(i)!=host)
                layer.getChildAt(i).visibility=if(show) View.VISIBLE else View.GONE
        }.bind(host)
        layer.addView(text(describe(hit),16f,true).apply {
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
            setPadding(0,px(8),0,px(8))
        })
        val choice = button(if (hit in selected) "Remove from selection" else "Select photo") {
            review.setChecked(hit, hit !in selected)
            closePhoto()
        }
        // A failed or superseded preview must never enable selection of an unseen original.
        choice.isEnabled = hit in selected
        previewChoice = choice
        layer.addView(choice,block(this,6).apply {setMargins(px(14),px(6),px(14),px(10))})
        backdrop(root,true)
        overlay = layer
        root.getChildAt(0).visibility = View.INVISIBLE
        root.addView(layer)
        layer.appear()
        loadImage(hit,true)
    }
    private fun closePhoto() {
        previewTicket++
        viewing = false
        root.removeView(overlay)
        backdrop(root,false)
        overlay = null
        previewChoice = null
        previewHit = null
        root.getChildAt(0).visibility = View.VISIBLE
        adapter.notifyDataSetChanged()
        refresh()
    }
    private fun confirm(sharing: Boolean) {
        if (inFlight || selected.isEmpty() || exportDialog?.isShowing == true) return
        stopReading()
        val items = selected.toList()
        val bytes = items.sumOf { it.bytes.toLong() }
        if (sharing && (items.size>100 || bytes>64L*1024*1024))
            return message("Share up to 100 photos and 64 MB at a time.")
        if (!sharing && !FinderExport.canSave(bytes))
            return message("Free up space or save fewer photos.")
        val label = if (sharing) "Share" else "Save"
        val size = android.text.format.Formatter.formatFileSize(this,bytes)
        val extra = if (source?.remote == true) " May download up to $size again, plus retries and metadata." else ""
        val token = control
        val noun = if (items.size == 1) "original" else "originals"
        val entry = visit
        val outside = review.outsideView
        val warning = if (outside > 0) resources.getQuantityString(R.plurals.finder_outside_view, outside, outside) + "\n\n" else ""
        val dialog = AlertDialog.Builder(this).setTitle("$label ${items.size} $noun ($size)?")
            .setMessage("$warning${items.count { it.uncertain }} uncertain. Originals can include location data. Saved or shared copies can’t be recalled.$extra")
            .setNegativeButton("Cancel", null)
            .setPositiveButton(label) { _, _ ->
                if (entry == visit && token === control && !token.cancelled && foreground.get() && !inFlight &&
                    items == selected.toList()) export(items, sharing)
            }
        if (review.tab != FinderTab.SELECTED) {
            dialog.setNeutralButton(R.string.finder_review) { _, _ ->
                if (entry == visit && token === control && !token.cancelled && foreground.get()) {
                    selectedTab?.performClick()
                    selectedTab?.requestFocus()
                }
            }
        }
        exportDialog = dialog.setOnDismissListener { closed ->
            if (exportDialog === closed) exportDialog = null
        }.show()
    }
    private fun export(items: List<FinderHit>, sharing: Boolean) {
        val auth = scope ?: return
        val people = chosen.toList()
        val token = control
        val session = visit
        val portrait = guestGrant.takeIf { people.any { it.face.friendId=="guest" } }
        inFlight = true
        refresh()
        worker.execute {
            var saved = 0
            fun guard() {
                token.check()
                if (!foreground.get() || session != visit) throw AccessLost()
                if (portrait != null) Documents(applicationContext,token).requireGrant(portrait)
                auth.validate(people)
            }
            val result = runCatching {
                guard()
                if (sharing) FinderExport.stage(applicationContext,items,auth.uid,portrait,::guard)
                else {
                    items.forEach { FinderExport.save(applicationContext,it,::guard); saved++ }
                    null
                }
            }
            runOnUiThread {
                val batch = result.getOrNull()
                if (token.cancelled || !foreground.get() || session != visit || !auth.active()) {
                    batch?.discard()
                    if (!token.cancelled) lost()
                    if (saved > 0) message("$saved originals were already saved.")
                    return@runOnUiThread
                }
                inFlight = false
                if (result.isFailure) {
                    home()
                    message("$saved saved. Check access, original photos and free space. Choose the album again.")
                } else if (batch != null) {
                    try {
                        AndroidShareHandoff(this,batch::uri).launch(items.map { it.revision })
                        message("Share menu opened. Delivery isn’t confirmed.")
                    } catch (_: Exception) { batch.discard(); message("Couldn’t open sharing. Try again.") }
                } else message("Saved $saved to Pictures / Photo Mitra.")
                requestThumbnails()
                refresh()
            }
        }
    }

    @Volatile private var visit = 0L
    private fun lost() { home(); message(getString(R.string.finder_lost)) }
    private var checking = false
    private var nextCheck = 0
    private val watch = object : Runnable {
        override fun run() {
            if (!foreground.get()) return
            if (!picking && (scope?.active()==false || control.cancelled ||
                    (source as? DrivePhotos)?.permit?.valid()==false)) lost()
            else if (!picking && guestGrant?.let { uri ->
                    runCatching { Documents(applicationContext,control).requireGrant(uri) }.isFailure
                } == true) lost()
            else if (search!=null && source?.remote == false && !checking && hits.isNotEmpty()) {
                checking = true
                val token = control
                val sample = hits[nextCheck++ % hits.size]
                val selectedPreview = previewHit
                worker.execute {
                    val valid = runCatching {
                        sample.file.validate()
                        selectedPreview?.file?.validate()
                    }.isSuccess
                    runOnUiThread {
                        checking = false
                        if (!valid && !token.cancelled) lost()
                    }
                }
            }
            main.postDelayed(this,750)
        }
    }
    override fun onStart() {
        super.onStart()
        foreground.set(true)
        main.post(watch)
        val session = scope
        if (session!=null && !picking && search!=null) {
            val entry = visit
            val token = control
            val people = chosen.toList()
            val checks = hits.toList()
            worker.execute {
                val ok = runCatching {
                    session.validate(people)
                    checks.distinctBy { it.file.permission }.forEach { token.check(); it.file.validate() }
                }.isSuccess
                runOnUiThread {
                    if (session === scope && foreground.get() && entry == visit) {
                        if (!ok || token.cancelled) lost()
                        root.visibility = View.VISIBLE
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        } else root.visibility = View.VISIBLE
    }
    override fun onStop() {
        foreground.set(false)
        visit++
        exportDialog?.dismiss()
        main.removeCallbacks(watch)
        if (viewing) closePhoto()
        (source as? DrivePhotos)?.clearBytes()
        if (search!=null) stopReading()
        if (!picking && (available.any { it.face.friendId=="guest" } || inFlight)) home()
        root.visibility = View.INVISIBLE
        super.onStop()
    }
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= 10) { thumbnails.evictAll(); stopReading() }
    }
    // Android 13+ uses the predictive callback registered during onCreate.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Android 10–12 compatibility")
    override fun onBackPressed() = back()
    private fun back() {
        when {
            viewing -> closePhoto()
            source!=null -> home()
            else -> finish()
        }
    }
    private fun clear() {
        exportDialog?.dismiss()
        exportDialog = null
        val old = search
        val input = source
        val refs = available
        if (input!=null) control.cancel()
        control = SearchControl()
        guestGrant = null
        scope?.close()
        scope = null
        if (input!=null) worker.execute {
            runCatching { if (old == null) input.close() else old.close() }
            refs.forEach { it.face.embedding.clearTransient() }
        }
        search = null
        source = null
        available = emptyList()
        chosen.clear()
        review.clear()
        selectedTab = null
        previewChoice = null
        uncertainCount = 0
        previewTicket++
        if (viewing) backdrop(root,false)
        viewing = false
        overlay = null
        previewHit = null
        grid?.removeCallbacks(fillThumbnails)
        thumbnailPending = false
        fillPosted = false
        thumbnails.evictAll()
        status = null
        pumping = false
        inFlight = false
        grid?.adapter = null
        grid = null
        meter = null
        placeholder = null
        progress = null
        save = null
        share = null
        clearSelection=null
        select = null
        endSearch = null
        pause = null
        root.visibility = View.VISIBLE
    }
    override fun onDestroy() {
        clear()
        worker.shutdown()
        super.onDestroy()
    }
}
