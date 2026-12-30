package org.jeelunbound.photofriends

import android.app.AlertDialog
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.atomic.AtomicReference
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.pairing.PairedFriend
import org.jeelunbound.photofriends.pairing.PairedFriendStore
import org.jeelunbound.photofriends.sharing.AndroidShareHandoff
import org.jeelunbound.photofriends.sharing.NativeShareSnapshots
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.storage.EncryptedLedgerStore
import org.jeelunbound.photofriends.gallery.*

/** In-memory choices survive rotation. A fresh process always starts at the friend list. */
internal class InboxPosition(
    val friendId: String?,
    val excluded: Set<PhotoRevision>?,
    val selectedForReview: Set<PhotoRevision>,
    val reviewMode: Boolean,
    val seenRevisions: Map<String, PhotoRevision>,
    val listTop:Int=0,
    val detailTop:Int=0,
    val focusId:String?=null,
    val listMode:Boolean=false,
)

internal class PeopleInbox(
    private val owner: MainActivity,
    private val stage: LinearLayout,
    private val matcher: AndroidGalleryMatcher,
    position: InboxPosition?,
    private val requestAccess: () -> Unit,
    private val showDetail: (Boolean) -> Unit,
    private val connected: ConnectedInboxSource? = null,
    private val rememberPaired: (Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var job: GalleryMatchJob? = null
    private var screen: FriendPhotoScreen? = null
    private var focusId=position?.focusId
    private var listMode=position?.listMode ?: false
    private var deck:PortraitDeck?=null
    private var listTop=position?.listTop ?: 0
    private var detailTop=position?.detailTop ?: 0
    private var listScroll:ScrollView?=null
    private val covers=mutableListOf<android.widget.ImageView>()
    private fun clearCovers() {
        covers.forEach { it.setImageDrawable(null) }
        covers.clear()
    }
    private var friendId = position?.friendId
    private var excluded = position?.excluded
    private var selectedForReview = position?.selectedForReview.orEmpty()
    private var reviewMode = position?.reviewMode ?: false
    private val seenRevisions = position?.seenRevisions.orEmpty().toMutableMap()
    private var scope: Scope? = null
    private val rows = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
    private val reviewRows = linkedMapOf<String, MutableList<MatchedGalleryPhoto>>()
    private var operations: List<ShareOperation> = emptyList()
    private var notice: String? = null
    private var scanNotice: String? = null
    private var scanError: String? = null
    private var scanRunning = false
    private var scannedCount = 0
    private val friendButtons = mutableMapOf<String, Button>()
    private val friendRows = mutableMapOf<String, LinearLayout>()
    private var uncertainGroup: LinearLayout? = null
    private var readyGroup: LinearLayout? = null
    private var otherGroup: LinearLayout? = null
    private var groupedReady = emptyList<String>()
    private var detailPhotos: AtomicReference<Map<PhotoRevision, MatchedGalleryPhoto>>? = null
    private var listProgressLabel: TextView? = null
    private var listProgressBar: ProgressBar? = null
    private var settled = false
    private var processing = false
    @Volatile private var generation = 0
    @Volatile private var disposed = false
    private var observingGallery = false
    @Volatile private var shareRevision = 0
    private val refreshFromGallery = object : Runnable {
        override fun run() {
            if (disposed) return
            if (processing || (scope == null && scanError == null)) {
                main.postDelayed(this, 500)
                return
            }
            if (scope?.friends?.isNotEmpty() == true) load()
        }
    }
    private val galleryChanges = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (disposed) return
            clearCovers()
            shareRevision++
            main.removeCallbacks(refreshFromGallery)
            // Coalesce a burst of photos into one fresh scan.
            main.postDelayed(refreshFromGallery, 750)
        }
    }

    private fun referenceChanged() = main.post {
        shareRevision++
        if (!disposed && (scope != null || connected != null) && !processing) {
            resetPicking()
            reload(false)
            if (connected == null) matcher.clearCache()
        }
    }
    private val friendSubscription = connected?.observe { referenceChanged() }
        ?: PairedFriendStore(owner.applicationContext).observeLocalChanges { referenceChanged() }
    private val connectionMonitor = connected?.monitor()

    private class Scope(val id: String, val store: PairedFriendStore, val friends: List<PairedFriend>,
                        val version: String, val status: Map<String, Int>)

    fun position(): InboxPosition {
        rememberPicking()
        return InboxPosition(friendId, excluded, selectedForReview, reviewMode, seenRevisions.toMap(),listScroll?.scrollY ?: listTop,screen?.firstIndex() ?: detailTop,focusId,listMode)
    }

    private fun rememberPicking() {
        val shown = screen
        if (!processing && shown != null && (settled || rows.isNotEmpty() || reviewRows.isNotEmpty())) {
            val picked = shown.selectedPhotos()
            excluded = rows[friendId].orEmpty().map { it.photo }.filterNot(picked::contains).toSet()
            selectedForReview = shown.selectedForReview()
            reviewMode = shown.reviewMode
            picked.forEach { seenRevisions[it.mediaId] = it }
        }
    }

    private fun resetPicking() {
        excluded = null
        selectedForReview = emptySet()
        reviewMode = false
        seenRevisions.clear()
    }

    fun load() = reload(true)

    private fun reload(keepSelection: Boolean) {
        if (!observingGallery && owner.photoAccess()) {
            observingGallery = try {
                // A volume-specific MediaStore URI can notify independently of the aggregate URI.
                val collections = MediaStore.getExternalVolumeNames(owner).map(MediaStore.Images.Media::getContentUri) +
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                collections.distinct().forEach { owner.contentResolver.registerContentObserver(it, true, galleryChanges) }
                true
            } catch (_: SecurityException) {
                owner.contentResolver.unregisterContentObserver(galleryChanges)
                false
            }
        }
        job?.cancel()
        if (!owner.photoAccess()) matcher.clearCache()
        val ticket = ++generation
        if (keepSelection) rememberPicking()
        scope = null
        rows.clear()
        reviewRows.clear()
        operations = emptyList()
        settled = false
        scanRunning = false
        scannedCount = 0
        scanNotice = null
        scanError = null
        render()
        disk.execute {
            try {
                val store = PairedFriendStore(owner.applicationContext)
                val connectedState = connected?.snapshot()
                val friends = connectedState?.friends ?: store.friends()
                val id = connected?.ownerId ?: store.ownerId()
                val version = version(friends.associate { it.id to it.revision })
                val history = EncryptedLedgerStore(owner.applicationContext).load(id)
                val ledger = ShareLedger.restore(id, history)
                val loaded = Scope(id, store, friends, version, connectedState?.statuses.orEmpty())
                main.post {
                    if (!current(ticket)) return@post
                    scope = loaded
                    if (connected != null && currentVersion(ticket, loaded) != version) { reload(false); return@post }
                    operations = history.operations
                    if (connected == null) rememberPaired(friends.isNotEmpty())
                    if (friends.none { it.id == friendId }) { friendId = null; resetPicking() }
                    settled = friends.isEmpty()
                    if (settled) matcher.clearCache()
                    scanRunning = friends.isNotEmpty() && owner.photoAccess()
                    render()
                    if (scanRunning) scan(ticket, loaded, ledger)
                }
            } catch (_: Exception) { fail(ticket, R.string.inbox_load_failed) }
        }
    }

    private fun scan(ticket: Int, loaded: Scope, ledger: ShareLedger) {
        job = matcher.scan(loaded.id, loaded.friends.map { it.reference }, MATCH_POLICY,
            ledger, loaded.version, { currentVersion(ticket, loaded) },
            photoAllowed = { connected?.photoAllowed(it) ?: true },
            onBatch = onBatch@{ batch ->
                if (current(ticket) && scanRunning && owner.photoAccess()) {
                    if (connected != null && currentVersion(ticket, loaded) != loaded.version) { reload(false); return@onBatch }
                    rememberPicking()
                    appendResults(rows, batch.pendingByFriend)
                    appendResults(reviewRows, batch.reviewByFriend)
                    scannedCount = batch.scannedCount
                    updateScanViews(loaded, batch.pendingByFriend.keys, batch.reviewByFriend.keys)
                }
            }) resultCallback@{ result ->
            if (!current(ticket) || !scanRunning) return@resultCallback
            if (!owner.photoAccess() || (connected != null && currentVersion(ticket, loaded) != loaded.version)) {
                reload(false)
                return@resultCallback
            }
            rememberPicking()
            scanRunning = false
            job = null
            when (result) {
                is GalleryMatchOutcome.Success -> {
                    val matches = result.result
                    rows.clear()
                    reviewRows.clear()
                    appendResults(rows, matches.pendingByFriend)
                    appendResults(reviewRows, matches.reviewByFriend)
                    settled = true
                    val checked = if (matches.truncated || matches.unavailableCount > 0) R.plurals.inbox_checked else R.plurals.inbox_scan_complete
                    val summary = mutableListOf(owner.resources.getQuantityString(checked, matches.scannedCount, matches.scannedCount))
                    if (matches.unavailableCount > 0) summary.add(owner.resources.getQuantityString(R.plurals.inbox_skipped, matches.unavailableCount, matches.unavailableCount))
                    if (matches.truncated) summary.add(owner.getString(R.string.inbox_scan_limit, AndroidGalleryMatcher.MAX_PHOTOS))
                    scanNotice = summary.joinToString("\n")
                    updateScanViews(loaded)
                    connected?.scanSettled()
                }
                is GalleryMatchOutcome.Failure -> {
                    if (result.reason == GalleryMatchFailure.BUSY) {
                        scanRunning = true
                        main.postDelayed({ if (current(ticket) && scanRunning) scan(ticket, loaded, ledger) }, 350)
                    } else {
                        fail(ticket, R.string.inbox_scan_failed)
                    }
                }
            }
        }
    }

    private fun appendResults(
        destination: MutableMap<String, MutableList<MatchedGalleryPhoto>>,
        additions: Map<String, List<MatchedGalleryPhoto>>,
    ) {
        additions.forEach { (friend, photos) -> destination.getOrPut(friend) { mutableListOf() }.addAll(photos) }
    }

    private fun current(ticket: Int) = !disposed && generation == ticket
    private fun currentVersion(ticket: Int, loaded: Scope): String =
        if (!current(ticket)) "" else if (connected != null && connected.ownerId != loaded.id) ""
        else version(connected?.revisions() ?: loaded.store.revisions())

    private fun render() {
        clearCovers()
        listScroll?.takeIf { it.scrollY>0 }?.let { listTop=it.scrollY }
        listScroll=null
        deck=null
        screen?.dispose()
        screen = null
        detailPhotos = null
        friendButtons.clear()
        friendRows.clear()
        uncertainGroup = null
        readyGroup = null
        otherGroup = null
        groupedReady = emptyList()
        listProgressLabel = null
        listProgressBar = null
        stage.removeAllViews()
        val loaded = scope
        val person = loaded?.friends?.firstOrNull { it.id == friendId }
        val inDetail = person != null && owner.photoAccess()
        showDetail(inDetail)
        if (person != null && inDetail) detail(loaded, person) else list(loaded)
    }

    private fun list(loaded: Scope?) {
        val content = owner.formColumn()
        listScroll=ScrollView(owner).apply { addView(content) }
        stage.addView(listScroll, LinearLayout.LayoutParams(-1, -1))
        val stackHeading = owner.resources.configuration.run { screenWidthDp < 360 || fontScale >= 1.4f }
        val heading = LinearLayout(owner).apply {
            orientation = if (stackHeading) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (stackHeading) Gravity.START else Gravity.CENTER_VERTICAL
        }
        if (connected != null || owner.resources.configuration.screenHeightDp < 480) heading.addView(owner.pageTitle(owner.getString(if (connected == null) R.string.people_tab else R.string.connected_photo_inbox), 36f),
            if (stackHeading) block(owner) else LinearLayout.LayoutParams(0, -2, 1f))
        if (loaded != null && connected == null) heading.addView(owner.button(owner.getString(R.string.inbox_options), false) { options(loaded) }
            .apply { setPadding(owner.px(10), owner.px(8), owner.px(10), owner.px(8)) })
        val inlineConnect = heading.childCount == 1 && connected == null && loaded != null &&
            loaded.friends.isNotEmpty() && owner.resources.configuration.screenHeightDp >= 480
        val emptyMenu = connected == null && loaded?.friends?.isEmpty() == true &&
            owner.resources.configuration.screenHeightDp >= 480
        if (!emptyMenu && !inlineConnect && heading.childCount > 0) {
            if (connected == null && !stackHeading) heading.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            content.addView(heading, block(owner))
        }
        val gateway = org.jeelunbound.photofriends.auth.FirebaseSignupGateway.get(owner)
        fun openConnections() {
            owner.startActivity(Intent(owner, ConnectedFriendActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }

        fun message(value: String) = content.addView(owner.text(value, 15f, color = R.color.secondary).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, block(owner, 12))
        fun action(label: Int, id: Int, primary: Boolean, click: () -> Unit) {
            content.addView(owner.button(owner.getString(label), primary, click).apply { this.id = id }, block(owner, 12))
        }
        val connect = {
            fun pair() { owner.startActivity(Intent(owner, FriendPairingActivity::class.java)) }
            if (gateway.connectedFriends) AlertDialog.Builder(owner)
                .setTitle(R.string.people_connection_choice)
                .setItems(arrayOf(owner.getString(R.string.people_open_connections), owner.getString(R.string.people_offline_pairing))) { _, index ->
                    if (index == 0) openConnections() else pair()
                }.setNegativeButton(R.string.not_now, null).show().let { Unit }
            else pair()
        }
        if (loaded == null) {
            message(scanError ?: owner.getString(R.string.inbox_loading))
            if (scanError != null) action(R.string.inbox_retry, R.id.inbox_retry, true, ::load)
            return
        }
        val attention = loaded.status.filter { (_, status) -> status != R.string.connected_reference_active }
        if (attention.isNotEmpty()) {
            owner.section(content, R.string.people_needs_attention)
            attention.forEach { (name, status) ->
                if (name.isNotBlank()) content.addView(owner.text(name, 16f, true), block(owner, 12))
                message(owner.getString(status))
            }
        }
        if (connected != null && gateway.connectedFriends) {
            content.addView(owner.button(owner.getString(R.string.people_open_connections), false, ::openConnections),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = owner.px(6) })
        }
        if (connected != null && loaded.friends.isEmpty()) {
            if (loaded.status.isEmpty()) message(owner.getString(R.string.connected_reference_wait_friend))
            return
        }
        if (loaded.friends.isEmpty()) {
            content.addView(owner.together())
            content.addView(owner.pageTitle(owner.getString(R.string.inbox_empty_title), 30f), block(owner))
            message(owner.getString(R.string.inbox_first_friend))
            action(R.string.inbox_connect, R.id.inbox_connect, true, connect)
            if (emptyMenu) {
                heading.gravity = Gravity.CENTER
                content.addView(heading,block(owner,6))
            }
            return
        }
        val canBrowse = inlineConnect && owner.photoAccess() && scanError==null &&
            owner.resources.configuration.run { screenHeightDp >= 500 && screenWidthDp >= 320 && fontScale <= 1.4f }
        if (canBrowse && !listMode) {
            content.setPadding(0,0,0,owner.px(12))
            val tools=LinearLayout(owner).apply {
                gravity=Gravity.CENTER_VERTICAL
                setPadding(owner.px(16),0,owner.px(16),0)
            }
            tools.addView(owner.button("List",false) { listMode=true;render() }.apply {
                contentDescription="Show friend list"
            })
            tools.addView(android.widget.Space(owner),LinearLayout.LayoutParams(0,1,1f))
            tools.addView(heading)
            tools.addView(owner.button("+",false,connect).apply {
                id=R.id.inbox_connect
                textSize=26f
                contentDescription=owner.getString(R.string.inbox_connect)
                setPadding(0,0,0,0)
                background=owner.glass(24)
            },LinearLayout.LayoutParams(owner.px(48),owner.px(48)))
            content.addView(tools,block(owner,6))
            val portraits=loaded.friends.map { Portrait(it.id,it.name,owner.displayPrint(it.id,it.revision)) }
                .sortedWith(compareBy({it.print==null},{it.name.lowercase(java.util.Locale.ROOT)}))
            val first=focusId ?: portraits[minOf(3, portraits.size/2)].id
            deck=PortraitDeck(owner,portraits,first,::pendingCaption,{focusId=it}) { id ->
                if (!owner.photoAccess()) requestAccess()
                else { detailTop=0;friendId=id;resetPicking();notice=null;render() }
            }
            content.addView(deck)
        } else {
            if (canBrowse) content.addView(owner.button("Show carousel",false) {
                listMode=false;listTop=0;render()
            },block(owner))
            val addFriend=owner.button(owner.getString(R.string.inbox_connect), false, connect).apply {
                id = R.id.inbox_connect
                setPadding(owner.px(12), owner.px(8), owner.px(12), owner.px(8))
                background = owner.pressable(R.color.tint,ControlRadius)
            }
            if (inlineConnect) {
                heading.addView(addFriend,0,if(stackHeading) block(owner) else LinearLayout.LayoutParams(0,-2,1f))
                content.addView(heading,block(owner))
            } else if(connected==null) content.addView(addFriend,LinearLayout.LayoutParams(-2,-2).apply {topMargin=owner.px(9)})
        }
        if (!owner.photoAccess()) {
            message(owner.getString(R.string.inbox_access))
            action(R.string.access_action, R.id.photo_access, true, requestAccess)
        } else if (scanError != null) {
            message(requireNotNull(scanError))
            action(R.string.inbox_retry, R.id.inbox_retry, false, ::load)
        } else if (!settled) {
            listProgressLabel = owner.text(progressMessage(), 14f, color = R.color.secondary).apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            listProgressLabel?.gravity=Gravity.CENTER
            content.addView(listProgressLabel, block(owner, 12))
            listProgressBar = ProgressBar(owner, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(owner.getColor(R.color.accent))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            content.addView(listProgressBar, block(owner, 6).apply { height = owner.px(2) })
        }
        if(deck!=null) {
            if(settled) scanNotice?.let {
                content.addView(owner.text(it,14f,color=R.color.secondary).apply {
                    gravity=Gravity.CENTER
                    setPadding(owner.px(16),0,owner.px(16),0)
                },block(owner,12))
            }
            return
        }
        val ready = column(owner)
        ready.addView(groupTitle(R.string.people_ready_group))
        val uncertain = column(owner)
        uncertain.addView(groupTitle(R.string.people_uncertain_group))
        val rest = column(owner)
        rest.addView(groupTitle(R.string.people_your_friends))
        content.addView(ready, block(owner, 18))
        content.addView(uncertain, block(owner, 18))
        uncertainGroup = uncertain
        content.addView(rest, block(owner, 14))
        readyGroup = ready
        otherGroup = rest
        for (person in loaded.friends) {
            val open = {
                if (!owner.photoAccess()) requestAccess()
                else { focusId=person.id;detailTop=0;friendId = person.id; resetPicking(); notice = null; render() }
            }
            val row = LinearLayout(owner).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(owner.px(4), 0, owner.px(2), 0)
                background = owner.pressable(radius = 18)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setOnClickListener { open() }
            }
            if (owner.resources.configuration.fontScale < 1.5f) {
                val image=if(connected==null) owner.displayPrint(person.id,person.revision) else null
                row.addView(owner.identityPortrait(person.name,image,68))
            }
            val label = owner.button("", false, open).apply {
                text = friendLabel(person)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                minimumHeight = owner.px(98)
                minHeight = owner.px(98)
                textSize = 21f
                setPadding(owner.px(12), owner.px(10), owner.px(8), owner.px(10))
                setTextColor(owner.getColor(R.color.ink))
                background = owner.pressable(radius = 18)
            }
            friendButtons[person.id] = label
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(PhotoMark(owner, Mark.NEXT, R.color.secondary), LinearLayout.LayoutParams(owner.px(28), owner.px(32)))
            friendRows[person.id] = row
        }
        groupFriends(loaded, initial = true)
        notice?.let { message(it) }
        scanNotice?.let { message(it) }
    }

    private fun groupTitle(label: Int) = owner.albumHeading(owner.getString(label)).apply {
        isAccessibilityHeading = true
        setPadding(0, 0, 0, owner.px(5))
    }

    private fun groupFriends(loaded: Scope, initial: Boolean = false) {
        val ready = readyGroup ?: return
        val uncertain = uncertainGroup ?: return
        val rest = otherGroup ?: return
        val ordered = loaded.friends.sortedBy { it.name.lowercase(java.util.Locale.ROOT) }
        val priority = if (!settled) emptyList() else
            ordered.filter { rows[it.id].orEmpty().isNotEmpty() } +
                ordered.filter { rows[it.id].orEmpty().isEmpty() && reviewRows[it.id].orEmpty().isNotEmpty() }
        val readyIds = priority.map { it.id }
        if (!initial && groupedReady == readyIds) return
        groupedReady = readyIds
        ready.removeViews(1, ready.childCount - 1)
        uncertain.removeViews(1, uncertain.childCount - 1)
        rest.removeViews(1, rest.childCount - 1)
        // Reserve enough room for both counts before adding a photo stack.
        val roomForCover = owner.resources.configuration.run {
            val labelWidth = minOf(screenWidthDp - 48, 520) - 68 - 28 - 78 - 26
            fontScale < 1.3f && labelWidth >= 130 * fontScale
        }
        fun add(group: LinearLayout, people: List<PairedFriend>) {
            group.visibility = if (people.isEmpty()) View.GONE else View.VISIBLE
            people.forEach { friend ->
                friendRows[friend.id]?.let { row ->
                    if (group == ready && covers.size < 12 && roomForCover) {
                        val prints=rows[friend.id].orEmpty().take(2)
                        if(prints.isNotEmpty()) addCover(row,prints,loaded)
                    }
                    group.addView(row, block(owner, 5))
                }
            }
        }
        val (suggestions, undecided) = priority.partition { rows[it.id].orEmpty().isNotEmpty() }
        add(ready, suggestions)
        add(uncertain, undecided)
        val prioritized = readyIds.toSet()
        add(rest, ordered.filter { it.id !in prioritized })
        if(settled && listTop>0) listScroll?.let { scroll -> scroll.post { scroll.scrollTo(0,listTop) } }
    }

    // The cover is a pending suggestion, never a portrait or a reference.
    private fun addCover(row:LinearLayout,photos:List<MatchedGalleryPhoto>,loaded:Scope) {
        val ticket=generation
        val stamp=shareRevision
        val stack=android.widget.FrameLayout(owner)
        row.addView(stack, row.childCount-1, LinearLayout.LayoutParams(owner.px(78),owner.px(94)))
        photos.asReversed().forEachIndexed { index,item ->
            val tile=android.widget.ImageView(owner).apply {
                scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
                rotation=if(index==0) 7f else -6f
                background=owner.fill(R.color.outline,10)
                clipToOutline=true
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            covers.add(tile)
            stack.addView(tile,android.widget.FrameLayout.LayoutParams(owner.px(61),owner.px(74),Gravity.CENTER).apply {
                marginStart=if(index==0) owner.px(6) else 0
            })
            disk.execute {
                val image=runCatching {
                    if(!current(ticket) || stamp!=shareRevision || !owner.photoAccess() || connected?.photoAllowed(item.uri)==false ||
                        !matcher.revalidate(item,loaded.version){currentVersion(ticket,loaded)}) return@execute
                    owner.contentResolver.loadThumbnail(item.uri,android.util.Size(190,190),null)
                }.getOrNull() ?: return@execute
                main.post {
                    if(current(ticket) && stamp==shareRevision && tile in covers && owner.photoAccess() && connected?.photoAllowed(item.uri)!=false) {
                        tile.setImageBitmap(image)
                    } else image.recycle()
                }
            }
        }
    }

    private fun options(loaded: Scope) {
        val labels = mutableListOf(R.string.reference_screen)
        if (loaded.friends.isNotEmpty()) labels.add(0, R.string.inbox_manage)
        AlertDialog.Builder(owner).setTitle(R.string.inbox_options)
            .setItems(labels.map(owner::getString).toTypedArray()) { _, index ->
                when (labels[index]) {
                    R.string.inbox_manage -> manage(loaded)
                    R.string.reference_screen -> owner.startActivity(Intent(owner, LocalFaceReferenceActivity::class.java))
                }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun manage(loaded: Scope) {
        val friends = loaded.friends.sortedBy { it.name }
        AlertDialog.Builder(owner).setTitle(R.string.inbox_remove_title)
            .setItems(friends.map { it.name }.toTypedArray()) { _, index ->
                val friend = friends[index]
                AlertDialog.Builder(owner).setTitle(owner.getString(R.string.inbox_remove_confirm, friend.name))
                    .setMessage(R.string.inbox_remove_effect)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.inbox_remove) { _, _ ->
                        job?.cancel()
                        val ticket = ++generation
                        rows.clear(); reviewRows.clear(); scope = null; render()
                        disk.execute {
                            try {
                                loaded.store.remove(friend.id)
                                main.post { if (current(ticket)) load() }
                            } catch (_: Exception) { fail(ticket, R.string.inbox_load_failed) }
                        }
                    }.show()
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun detail(loaded: Scope, person: PairedFriend) {
        val ticket = generation
        val lookup = AtomicReference<Map<PhotoRevision, MatchedGalleryPhoto>>(emptyMap())
        detailPhotos = lookup
        fun resolve(photo: PhotoRevision): Uri? {
            val item = lookup.get()[photo] ?: return null
            if (!current(ticket) || connected?.photoAllowed(item.uri) == false) return null
            return item.uri.takeIf { matcher.revalidate(item, loaded.version) { currentVersion(ticket, loaded) } }
        }
        val view = FriendPhotoScreen(owner, person.name, ::resolve,
            { back() },
            { photo -> disk.execute {
                val uri = runCatching { resolve(photo) }.getOrNull()
                main.post {
                    if (!current(ticket) || friendId != person.id || processing) return@post
                    if (uri == null) { notice = owner.getString(R.string.library_failed); load() }
                    else owner.startActivity(Intent(owner, PhotoViewerActivity::class.java).setData(uri)
                        .putExtra(PhotoViewerActivity.FRIEND_ID, person.id)
                        .putExtra(PhotoViewerActivity.FRIEND_REVISION, person.revision)
                        .putExtra(PhotoViewerActivity.CONNECTED_OWNER, connected?.ownerId))
                }
            } },
            { selection -> send(ticket, loaded, person.id, selection, lookup.get()) },
            ::load,
            { undo(ticket, loaded, person.id) }, reviewMode,
            if(connected==null) owner.displayPrint(person.id,person.revision) else null)
        screen = view
        view.appear(8, 190)
        view.restoreIndex(detailTop)
        stage.addView(view, LinearLayout.LayoutParams(-1, -1))
        updateDetail(person, view)
    }

    private fun updateDetail(person: PairedFriend, view: FriendPhotoScreen) {
        if (processing) return
        val suggested = rows[person.id].orEmpty()
        val toReview = reviewRows[person.id].orEmpty()
        detailPhotos?.set((suggested + toReview).associateBy { it.photo })
        when {
            scanError != null -> view.showError(requireNotNull(scanError))
            !settled && suggested.isEmpty() && toReview.isEmpty() -> view.showLoading(progressMessage())
            else -> {
                val canUndo = operations.any { it.recipientId == person.id }
                val shareStatus = notice ?: if (canUndo) owner.getString(R.string.inbox_cancelled_share_help) else null
                val messages = listOfNotNull(person.walletAddress?.let { owner.getString(R.string.inbox_wallet, it) }, shareStatus, scanNotice)
                val suggestedPhotos = suggested.map { it.photo }
                val reviewPhotos = toReview.map { it.photo }
                val suggestedSelection = if (view.selectionEdited) view.selectedPhotos() - view.selectedForReview()
                    else suggestedPhotos.filterTo(linkedSetOf()) { photo ->
                        photo !in excluded.orEmpty() && (seenRevisions[photo.mediaId] ?: photo) == photo
                    }
                val reviewSelection = if (view.selectionEdited) view.selectedForReview() else selectedForReview
                // A refresh can find new bytes under an old URI. Keep them unchecked until chosen again.
                suggestedPhotos.forEach { seenRevisions.putIfAbsent(it.mediaId, it) }
                reviewPhotos.forEach { seenRevisions.putIfAbsent(it.mediaId, it) }
                view.showReady(suggestedPhotos, reviewPhotos, canUndo, messages.joinToString("\n").ifEmpty { null },
                    suggestedSelection, reviewSelection, if (scanRunning) progressMessage() else null)
            }
        }
    }

    private fun stopScan() {
        scanRunning = false
        job?.cancel()
        job = null
    }

    private fun send(ticket: Int, loaded: Scope, recipient: String, selected: List<PhotoRevision>,
                     reviewed: Map<PhotoRevision, MatchedGalleryPhoto>) {
        if (processing || selected.size !in 1..100 || selected.distinct().size != selected.size) return
        rememberPicking()
        processing = true
        stopScan()
        screen?.showOperationProgress(owner.getString(R.string.inbox_sending))
        val revisionAtSend = shareRevision
        val app = owner.applicationContext
        disk.execute {
            var batch: NativeShareSnapshots.Batch? = null
            var launched = false
            val result = try {
                val gateway = if (connected != null) FirebaseSignupGateway.get(app) else null
                val account = gateway?.let { requireNotNull(it.verifiedAccess()) }
                val media = MediaStorePhotoGuard(app)
                val photos = selected.map { reviewed.getValue(it) }
                fun checkActive() { check(current(ticket) && shareRevision == revisionAtSend) }
                check(currentVersion(ticket, loaded) == loaded.version)
                check(photos.all { connected?.photoAllowed(it.uri) != false })
                val snapshots = NativeShareSnapshots.stage(app, photos, account?.userId, ::checkActive)
                batch = snapshots
                val flow = ShareFlow(loaded.id, EncryptedLedgerStore(app))
                flow.send(recipient, selected, UUID.randomUUID().toString(), Instant.now()) { pending ->
                    checkActive()
                    check(currentVersion(ticket, loaded) == loaded.version)
                    val reference = loaded.friends.first { it.id == recipient }.revision
                    snapshots.retain(pending)
                    val accessCheck = GalleryMatchJob()
                    pending.forEach { revision ->
                        val photo = reviewed.getValue(revision)
                        check(connected?.photoAllowed(photo.uri) != false && media.stillReadable(photo, accessCheck))
                    }
                    checkActive()
                    check(connected == null || connected.preflight(recipient, reference))
                    val verifiedAt = android.os.SystemClock.elapsedRealtime()
                    // Return only after Android accepts the launch so ShareFlow can roll back failure.
                    val handoff = FutureTask {
                        checkActive()
                        check(owner.hasWindowFocus() && owner.photoAccess() && friendId == recipient)
                        val accessScope = media.accessScope()
                        check(photos.all { it.accessScope == accessScope })
                        check(account == null || gateway?.isVerifiedAccount(account) == true)
                        check(connected == null || (android.os.SystemClock.elapsedRealtime() - verifiedAt <= 5_000 &&
                            connected.revisions()[recipient] == reference))
                        AndroidShareHandoff(owner, snapshots::uri).launch(pending)
                        selectedForReview = selectedForReview - pending.toSet()
                    }
                    check(main.post(handoff))
                    handoff.get()
                    launched = true
                }
            } catch (_: Exception) { ShareResult.HandoffUnavailable }
            finally { if (!launched) batch?.discard() }
            main.post {
                if (!current(ticket)) return@post
                processing = false
                notice = owner.getString(when (result) {
                    is ShareResult.Opened -> R.string.inbox_shared
                    ShareResult.NothingPending -> R.string.inbox_already_shared
                    is ShareResult.RecoveryRequired -> R.string.inbox_undo_needed
                    else -> R.string.inbox_send_failed
                })
                reload(false)
            }
        }
    }

    private fun undo(ticket: Int, loaded: Scope, recipient: String) {
        val last = operations.lastOrNull { it.recipientId == recipient } ?: return
        if (processing) return
        rememberPicking()
        processing = true
        stopScan()
        screen?.showOperationProgress(owner.getString(R.string.inbox_restoring))
        disk.execute {
            val restored = runCatching {
                check(currentVersion(ticket, loaded) == loaded.version)
                ShareFlow(loaded.id, EncryptedLedgerStore(owner.applicationContext)).undo(last.id) > 0
            }.getOrDefault(false)
            main.post {
                if (!current(ticket)) return@post
                processing = false
                notice = owner.getString(if (restored) R.string.inbox_restored else R.string.inbox_load_failed)
                reload(false)
            }
        }
    }

    fun back(): Boolean {
        if (friendId == null) return false
        if (!processing) { friendId = null; resetPicking(); render() }
        return true
    }
    private fun fail(ticket: Int, text: Int) = main.post {
        if (current(ticket)) { scanRunning = false; job = null; rows.clear(); reviewRows.clear(); settled = false; scanError = owner.getString(text); render() }
    }

    private fun progressMessage(): String = if (scannedCount == 0) owner.getString(R.string.inbox_finding)
        else owner.resources.getQuantityString(R.plurals.inbox_scan_progress, scannedCount, scannedCount)

    private fun pendingCaption(id:String):String {
        val suggested = rows[id].orEmpty().size
        val uncertain = reviewRows[id].orEmpty().size
        return when {
            suggested > 0 && uncertain > 0 -> owner.getString(R.string.people_suggested_pending, suggested, uncertain)
            suggested > 0 -> owner.resources.getQuantityString(R.plurals.inbox_ready_count, suggested, suggested)
            uncertain > 0 -> owner.resources.getQuantityString(R.plurals.people_uncertain_count, uncertain, uncertain)
            !owner.photoAccess() -> owner.getString(R.string.inbox_on_this_phone)
            settled -> owner.getString(R.string.people_no_photos)
            else -> owner.getString(R.string.people_finding_photos)
        }
    }

    private fun friendLabel(person: PairedFriend): CharSequence {
        val suggested = rows[person.id].orEmpty().size
        val summary = pendingCaption(person.id)
        return SpannableString(person.name + "\n" + summary).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, person.name.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            val start = person.name.length + 1
            setSpan(RelativeSizeSpan(.73f), start, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(owner.getColor(if (suggested > 0) R.color.accent else R.color.secondary)), start, length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun updateScanViews(loaded: Scope, added: Set<String>? = null, uncertain: Set<String> = emptySet()) {
        deck?.refresh()
        listProgressLabel?.text = if (settled) scanNotice else progressMessage()
        if (settled) listProgressBar?.visibility = android.view.View.GONE
        // Batch results contain only additions. Settlement changes even zero-match rows.
        fun changed(id: String) = added == null || id in added || id in uncertain
        if (friendButtons.isNotEmpty()) {
            for (person in loaded.friends) {
                if (changed(person.id)) friendButtons[person.id]?.text = friendLabel(person)
            }
        }
        if (settled) groupFriends(loaded)
        val view = screen ?: return
        val person = loaded.friends.firstOrNull { it.id == friendId } ?: return
        if (!processing && !changed(person.id)) {
            view.updateScanProgress(progressMessage())
        } else updateDetail(person, view)
    }
    fun dispose() {
        clearCovers()
        disposed = true
        deck=null
        generation++
        main.removeCallbacks(refreshFromGallery)
        if (observingGallery) {
            owner.contentResolver.unregisterContentObserver(galleryChanges)
            observingGallery = false
        }
        friendSubscription.close()
        connectionMonitor?.close()
        stopScan()
        screen?.dispose()
        listProgressLabel = null
        listProgressBar = null
        stage.removeAllViews()
    }

    companion object {
        // Internal operating point. Real-world false matches and missed matches need calibration.
        private val MATCH_POLICY = FaceMatchingPolicy(.70, .08)
        // Serializes ledger read/commit/handoff/undo across Activity instances.
        private val disk = Executors.newSingleThreadExecutor()
        private fun version(revisions: Map<String, String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            revisions.toSortedMap().forEach { (id, revision) ->
                digest.update(id.toByteArray(Charsets.UTF_8)); digest.update(0)
                digest.update(revision.toByteArray(Charsets.UTF_8)); digest.update(0)
            }
            return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP)
        }
    }
}
