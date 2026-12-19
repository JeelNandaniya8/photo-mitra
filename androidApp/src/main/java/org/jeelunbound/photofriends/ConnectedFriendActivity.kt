package org.jeelunbound.photofriends

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.auth.RelayJobs
import org.jeelunbound.photofriends.auth.ReferenceKeyVault
import org.jeelunbound.photofriends.auth.ConnectedDeviceKeys
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.LocalFriendEndpoint
import org.jeelunbound.photofriends.auth.FriendEndpoint
import org.jeelunbound.photofriends.auth.FriendRequestFailure
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import org.json.JSONObject

/** Isolated Firebase emulator UI. It never supplies references to gallery matching. */
class ConnectedFriendActivity : PhotoScreen() {
    private val gateway by lazy { FirebaseSignupGateway.get(applicationContext) }
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var content: LinearLayout
    private var session: VerifiedAccountAccess? = null
    private var watch: AutoCloseable? = null
    private var photoSource: ConnectedInboxSource? = null
    private var photoMonitor: AutoCloseable? = null
    private var busy = false
    private var result: JSONObject? = null
    private var people = emptyList<JSONObject>()
    private var found: JSONObject? = null
    private var lookup = ""
    private var unregistered = false
    private var message: Int? = null
    private val discovery by lazy { LocalContactDiscovery.create(applicationContext) }
    private val contactPreferences by lazy { contactDemoPreferences(this) }
    private var contactRows = emptyList<JSONObject>()
    private var contactMessage: Int? = null
    private var permissionFor: VerifiedAccountAccess? = null
    @Volatile private var contactTicket = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!gateway.connectedFriends) { finish(); return }
        val layout = column(this)
        layout.addView(screenBar(getString(R.string.people_tab), getString(R.string.signup_back)) { finish() })
        content = formColumn()
        layout.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        install(FrameLayout(this).apply { addView(layout, FrameLayout.LayoutParams(-1, -1)) })
        render()
    }

    override fun onStart() {
        super.onStart()
        if (!gateway.connectedFriends) return
        watch = gateway.watchSession(::sessionChanged)
        sessionChanged()
    }

    override fun onResume() {
        super.onResume()
        if (::content.isInitialized && result != null) refreshContacts()
    }

    private fun sessionChanged() {
        val source = LocalConnectedInbox.source(this)
        if (photoSource !== source) {
            photoMonitor?.close()
            photoSource = source
            photoMonitor = source?.monitor()
        }
        val previous = session
        if (previous != null && gateway.isVerifiedAccount(previous)) return
        result = null; people = emptyList(); found = null; unregistered = false; busy = false; message = null
        lookup = ""
        clearContactRows()
        permissionFor = null
        session = gateway.verifiedAccess()
        if (session == null) render() else load()
    }

    override fun onStop() {
        clearContactRows()
        photoMonitor?.close()
        photoMonitor = null
        photoSource = null
        watch?.close()
        watch = null
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun load(cursor: String? = null) = run({ api, _ ->
        api.call("list", JSONObject().apply { if (cursor != null) put("cursor", cursor) })
    }) { data ->
        result = data
        val items = data.getJSONArray("people")
        val rows = List(items.length(), items::getJSONObject)
        people = if (cursor == null) rows else (people + rows).distinctBy { it.getString("uid") }
        unregistered = false
        if (cursor == null) refreshContacts()
    }

    private fun render() {
        content.removeAllViews()
        content.addView(emblem(Mark.PEOPLE))
        content.addView(pageTitle(getString(R.string.connected_friends), 30f), block(this))
        if (gateway.localConnectedFriends) paragraph(R.string.connected_friends_demo)
        if (busy) {
            paragraph(R.string.signup_connecting)
            content.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
                importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, block(this, 12).apply { height = px(3) })
            return
        }
        message?.let(::paragraph)
        if (session == null) {
            action(R.string.signup_title) { startActivity(Intent(this, SignupActivity::class.java)) }
            return
        }
        if (unregistered) {
            editProfile()
            return
        }
        val data = result
        if (data == null) {
            action(R.string.connected_retry) { load() }
            return
        }
        if (LocalConnectedInbox.source(this) != null) {
            content.addView(button(getString(R.string.connected_photo_inbox)) {
                startActivity(Intent(this, MainActivity::class.java).putExtra("connected_photo_inbox", true))
            }, block(this, 16))
        }
        val displayed = session ?: return
        val epoch = data.getLong("deviceEpoch")
        val profile = data.getJSONObject("profile")
        content.addView(text(profile.getString("username"), 14f, color = R.color.secondary), block(this, 12))
        val registrationNeeded = gateway.localConnectedFriends && epoch == 0L && people.any { it.getString("state") == "FRIEND" }
        if (registrationNeeded) {
            paragraph(R.string.people_register_first)
            action(R.string.connected_register_device, primary = true) { register(epoch, displayed) }
        }
        section(content, R.string.people_search_heading)
        val input = EditText(this).apply {
            albumInput()
            id = R.id.network_username
            hint = getString(R.string.connected_search_hint)
            isSingleLine = true; isSaveEnabled = false
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            minimumHeight = px(52)
            setText(lookup)
        }
        val search = {
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(input.windowToken, 0)
            lookup = input.text.toString().trim().lowercase(Locale.ROOT)
            run({ api, _ -> api.call("find", JSONObject().put("username", lookup)) }) { response ->
                found = response.optJSONObject("person")
                if (found == null) message = R.string.network_no_match
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) false
            else { search(); true }
        }
        content.addView(input, block(this, 8))
        action(R.string.network_search, click = search)
        found?.takeIf { match -> people.none { it.getString("uid") == match.getString("uid") } }?.let {
            section(content, R.string.people_search_results)
            row(it)
        }
        val (requests, others) = people.partition { it.getString("state") in setOf("INCOMING", "OUTGOING") }
        if (requests.isNotEmpty()) {
            section(content, R.string.people_requests)
            requests.forEach { row(it) }
        }
        if (others.isNotEmpty()) {
            section(content, R.string.people_your_friends)
            others.forEach { row(it) }
        }
        if (!data.isNull("cursor")) action(R.string.connected_more) { load(data.getString("cursor")) }
        if (discovery != null) renderContacts(displayed, (people + listOfNotNull(found)).map { it.getString("uid") }.toSet())

        section(content, if (gateway.localConnectedFriends) R.string.people_device_settings else R.string.account_identity_section)
        action(R.string.account_profile) {
            val form = formColumn()
            val submit = profileFields(form, profile)
            AlertDialog.Builder(this).setTitle(R.string.account_profile).setView(form)
                .setNegativeButton(R.string.not_now, null)
                .setPositiveButton(R.string.connected_profile_save) { _, _ -> submit() }.show()
        }
        if (gateway.localConnectedFriends && !registrationNeeded) action(if (epoch == 0L) R.string.connected_register_device else R.string.connected_replace_device) {
            if (epoch == 0L) register(epoch, displayed) else AlertDialog.Builder(this)
                .setTitle(R.string.connected_replace_device).setMessage(R.string.connected_replace_warning)
                .setNegativeButton(R.string.not_now, null)
                .setPositiveButton(R.string.connected_replace_device) { _, _ -> register(epoch, displayed) }.show()
        }
        if (gateway.localConnectedFriends && epoch > 0) action(R.string.connected_revoke_device) {
            AlertDialog.Builder(this).setMessage(R.string.connected_replace_warning)
                .setNegativeButton(R.string.not_now, null).setPositiveButton(R.string.connected_revoke_device) { _, _ ->
                    run({ api, access ->
                        check(access === displayed)
                        api.call("deviceRevoke", JSONObject().put("epoch", epoch))
                        RelayJobs.cancel(this, access.userId, epoch)
                        ReferenceKeyVault(this, access.userId, epoch).clear()
                        ConnectedDeviceKeys.clear(access.userId)
                    }) { load() }
                }.show()
        }
        action(R.string.connected_retry) { load() }
    }

    private fun contactsGranted() = checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
    private fun contactEnabled(access: VerifiedAccountAccess) = contactPreferences.getBoolean("enabled/${access.userId}", false)
    private fun setContactEnabled(access: VerifiedAccountAccess, enabled: Boolean) {
        contactPreferences.edit().putBoolean("enabled/${access.userId}", enabled).apply()
    }

    private fun clearContactRows() {
        contactTicket++
        contactRows = emptyList()
        contactMessage = null
    }

    private fun renderContacts(access: VerifiedAccountAccess, alreadyListed: Set<String>) {
        content.addView(text(getString(R.string.contacts_discovery_title), 19f, true), block(this, 18))
        if (!contactsGranted() || !contactEnabled(access)) {
            if (!contactsGranted()) paragraph(R.string.contacts_discovery_denied)
            else contactMessage?.let(::paragraph)
            action(R.string.contacts_discovery_start) {
                AlertDialog.Builder(this).setTitle(R.string.contacts_discovery_title)
                    .setMessage(R.string.contacts_discovery_explanation)
                    .setNegativeButton(R.string.not_now, null)
                    .setPositiveButton(R.string.contacts_discovery_continue) { _, _ ->
                        if (session !== access || !gateway.isVerifiedAccount(access)) return@setPositiveButton
                        if (contactsGranted()) {
                            setContactEnabled(access, true)
                            refreshContacts()
                        } else {
                            permissionFor = access
                            requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS), CONTACT_PERMISSION)
                        }
                    }.show()
            }
            return
        }
        action(R.string.contacts_discovery_stop) {
            setContactEnabled(access, false)
            clearContactRows()
            render()
        }
        contactMessage?.let(::paragraph)
        val hiddenKey = "hidden/${access.userId}"
        val hidden = contactPreferences.getStringSet(hiddenKey, emptySet()).orEmpty()
        val suggestions = contactRows.filterNot { it.getString("uid") in alreadyListed || it.getString("uid") in hidden }
        if (suggestions.isEmpty() && contactMessage == null) paragraph(R.string.contacts_discovery_empty)
        suggestions.forEach { person ->
            row(person) {
                contactPreferences.edit().putStringSet(hiddenKey, (hidden + person.getString("uid")).toList().takeLast(100).toSet()).apply()
                render()
            }
        }
    }

    private fun refreshContacts() {
        val adapter = discovery ?: return
        val access = session ?: return
        clearContactRows()
        if (!contactsGranted()) {
            if (contactEnabled(access)) setContactEnabled(access, false)
            render()
            return
        }
        if (!contactEnabled(access)) return
        contactMessage = R.string.contacts_discovery_loading
        render()
        val ticket = contactTicket
        fun current() = ticket == contactTicket && contactsGranted() && gateway.isVerifiedAccount(access)
        gateway.getFriendToken(access) { token ->
            if (isDestroyed || !current()) return@getFriendToken
            if (token == null) {
                contactMessage = R.string.contacts_discovery_unavailable
                render()
                return@getFriendToken
            }
            worker.execute {
                val matches = runCatching {
                    if (current()) adapter.suggestions(LocalFriendEndpoint(token), ::current) else emptyList()
                }
                runOnUiThread {
                    if (isDestroyed || !current()) return@runOnUiThread
                    contactRows = matches.getOrDefault(emptyList())
                    contactMessage = if (matches.isFailure) R.string.contacts_discovery_unavailable else null
                    render()
                }
            }
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != CONTACT_PERMISSION) return
        val access = permissionFor ?: return
        permissionFor = null
        if (session !== access || !gateway.isVerifiedAccount(access)) return
        if (contactsGranted()) {
            setContactEnabled(access, true)
            refreshContacts()
        } else {
            clearContactRows()
            render()
        }
    }

    private fun editProfile() {
        val submit = profileFields(content, null)
        action(R.string.connected_profile_save, click = submit)
    }

    private fun profileFields(parent: LinearLayout, profile: JSONObject?): () -> Unit {
        val display = EditText(this).apply {
            albumInput()
            hint = getString(R.string.signup_name_label); isSingleLine = true; isSaveEnabled = false
            setText(profile?.optString("name") ?: gateway.currentSession()?.displayName.orEmpty())
        }
        val username = EditText(this).apply {
            albumInput()
            hint = getString(R.string.connected_profile_username); isSingleLine = true; isSaveEnabled = false
            setText(profile?.optString("username").orEmpty())
        }
        val discoverable = CheckBox(this).apply {
            text = getString(R.string.connected_profile_discoverable)
            isChecked = profile?.optBoolean("discoverable") ?: false
        }
        listOf(display, username, discoverable).forEach { parent.addView(it, block(this, 8)) }
        return {
            val body = JSONObject().put("name", display.text.toString().trim())
                .put("username", username.text.toString().trim().lowercase(Locale.ROOT))
                .put("discoverable", discoverable.isChecked)
            run({ api, _ -> api.call("profileSave", body) }) { load() }
        }
    }

    private fun row(person: JSONObject, hide: (() -> Unit)? = null) {
        val rowSession = session ?: return
        val rowTicket = contactTicket
        val name = person.getString("name")
        val handle = person.getString("username")
        val showInitial = resources.configuration.fontScale < 1.5f
        content.addView(LinearLayout(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            if (showInitial) addView(friendInitial(name, 42))
            addView(column(this@ConnectedFriendActivity).apply {
                addView(text(name, 18f, true))
                if (handle.isNotEmpty()) addView(text(handle, 14f, color = R.color.secondary),
                    block(this@ConnectedFriendActivity, 4))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = if (showInitial) px(10) else 0 })
        }, block(this, 16))
        fun change(operation: String) {
            val body = JSONObject().put("peer", person.getString("uid")).put("action", operation)
                .put("revision", person.getLong("revision")).put("requestId", UUID.randomUUID().toString())
            run({ api, access ->
                check(access === rowSession)
                if (hide != null) check(contactTicket == rowTicket && contactsGranted())
                api.call("change", body)
            }) { found = null; LocalConnectedInbox.refresh(this); load() }
        }
        val options = mutableListOf<Pair<Int, () -> Unit>>()
        when (person.getString("state")) {
            "NONE" -> action(R.string.network_request, primary = true) { change("request") }
            "INCOMING" -> {
                paragraph(R.string.network_incoming)
                action(R.string.network_accept, primary = true) { change("accept") }
                action(R.string.network_decline) { change("decline") }
            }
            "OUTGOING" -> {
                paragraph(R.string.network_outgoing)
                action(R.string.network_cancel) { change("cancel") }
            }
            "FRIEND" -> {
                val registered = (result?.optLong("deviceEpoch") ?: 0L) > 0L
                if (gateway.localConnectedFriends) action(R.string.connected_compare, enabled = registered) { compare(person.getString("uid")) }
                if (registered && LocalConnectedInbox.source(this) != null) action(R.string.connected_reference_permission) {
                    val displayed = session
                    fun changePermission(enabled: Boolean) = run({ api, access ->
                        check(access === displayed)
                        LocalConnectedInbox.setConsent(this, api, person.getString("uid"), enabled)
                    }) { load() }
                    AlertDialog.Builder(this).setTitle(R.string.connected_reference_permission)
                        .setMessage(R.string.connected_reference_permission_help)
                        .setPositiveButton(R.string.connected_reference_allow) { _, _ -> changePermission(true) }
                        .setNeutralButton(R.string.connected_reference_withdraw) { _, _ -> changePermission(false) }
                        .setNegativeButton(R.string.not_now, null).show()
                }
                options.add(R.string.network_remove to { change("remove") })
            }
            "BLOCKED" -> { action(R.string.network_unblock) { change("unblock") }; return }
            else -> return
        }
        options.add(R.string.network_block to { change("block") })
        if (hide != null) options.add(R.string.contacts_hide_suggestion to hide)
        action(R.string.people_member_options) {
            AlertDialog.Builder(this).setTitle(name)
                .setItems(options.map { getString(it.first) }.toTypedArray()) { _, index -> options[index].second() }
                .setNegativeButton(R.string.not_now, null).show()
        }
        content.addView(rule(), block(this, 6).apply { height = px(1) })
    }

    private fun register(epoch: Long, displayed: VerifiedAccountAccess) = run({ api, access ->
        check(access === displayed)
        val key = ConnectedDeviceKeys.create(access.userId, epoch + 1)
        val body = JSONObject().put("operation", "register").put("replace", epoch > 0)
            .put("key", Base64.encodeToString(key.public.encoded, Base64.NO_WRAP))
        ConnectedDeviceKeys.proof(this, api, access.userId, epoch, key, body)
        if (epoch > 0) RelayJobs.cancel(this, access.userId, epoch)
        ReferenceKeyVault(this, access.userId, epoch + 1).clear(epoch + 1)
        ConnectedDeviceKeys.clear(access.userId, epoch + 1)
    }) { load() }

    private fun compare(peer: String) = run({ api, access ->
        val trust = api.call("trust", JSONObject().put("peer", peer))
        val epoch = trust.getJSONObject("self").getLong("epoch")
        val key = requireNotNull(ConnectedDeviceKeys.read(access.userId, epoch))
        val localPin = ReferenceKeyVault(this, access.userId, epoch).pinned(peer)
        val matches = localPin == ConnectedDeviceKeys.pinRecord(trust)
        trust.put("approved", trust.getBoolean("approved") && matches)
        trust.put("keyChanged", trust.getBoolean("keyChanged") || (localPin != null && !matches))
        trust.put("localOwner", access.userId)
        trust to ConnectedDeviceKeys.safetyNumber(this, access.userId, key, peer, trust)
    }) { (trust, safety) ->
        val explanation = buildString {
            append(safety); append("\n\n")
            if (trust.optBoolean("keyChanged")) {
                append(getString(R.string.connected_device_changed)); append("\n\n")
            }
            append(getString(if (trust.getBoolean("approved")) R.string.connected_verified_key else R.string.connected_compare_help))
        }
        AlertDialog.Builder(this).setTitle(R.string.connected_compare)
            .setMessage(explanation)
            .setNegativeButton(R.string.done, null)
            .apply {
                if (!trust.getBoolean("approved")) setPositiveButton(R.string.connected_code_matched) { _, _ -> approve(peer, trust) }
            }.show()
    }

    private fun approve(peer: String, trust: JSONObject) = run({ api, access ->
        check(access.userId == trust.getString("localOwner"))
        val scope = trust.getJSONObject("scope")
        val epoch = scope.getLong("sender")
        val key = requireNotNull(ConnectedDeviceKeys.read(access.userId, epoch))
        val body = JSONObject(scope.toString()).put("peer", peer).put("operation", "approve")
            .put("fingerprint", trust.getJSONObject("peer").getString("fingerprint"))
        ConnectedDeviceKeys.proof(this, api, access.userId, epoch, key, body)
        if (epoch > 0) RelayJobs.cancel(this, access.userId, epoch)
        ReferenceKeyVault(this, access.userId, epoch).pin(peer, ConnectedDeviceKeys.pinRecord(trust))
    }) { message = R.string.connected_verified_key; LocalConnectedInbox.refresh(this) }

    private fun <T> run(operation: (FriendEndpoint, VerifiedAccountAccess) -> T, onSuccess: (T) -> Unit) {
        val access = session ?: return
        if (busy) return
        busy = true; message = null; render()
        gateway.getFriendEndpoint(access) { endpoint ->
            if (isDestroyed || session !== access) return@getFriendEndpoint
            if (endpoint == null) {
                busy = false; message = R.string.connected_error; render()
                return@getFriendEndpoint
            }
            worker.execute {
                val outcome = runCatching {
                    check(gateway.isVerifiedAccount(access))
                    operation(endpoint, access)
                }
                runOnUiThread {
                    if (isDestroyed || session !== access || !gateway.isVerifiedAccount(access)) return@runOnUiThread
                    busy = false
                    outcome.onSuccess(onSuccess).onFailure { failure ->
                        if (failure is FriendRequestFailure && failure.status == "NOT_FOUND") unregistered = true
                        else message = R.string.connected_error
                    }
                    render()
                }
            }
        }
    }

    private fun paragraph(label: Int) {
        content.addView(text(getString(label), 15f, color = R.color.secondary).apply {
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }, block(this, 8))
    }

    private fun action(label: Int, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
        content.addView(button(getString(label), primary, click).apply { isEnabled = enabled }, block(this, 6))
    }
    private companion object { const val CONTACT_PERMISSION = 42 }

}
