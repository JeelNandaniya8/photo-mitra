package org.jeelunbound.photofriends

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.jeelunbound.photofriends.auth.FirebaseSignupGateway
import org.jeelunbound.photofriends.auth.SignupKind
import org.jeelunbound.photofriends.auth.SignupOutcome
import java.util.concurrent.Executors
import org.jeelunbound.photofriends.auth.VerifiedAccountAccess
import org.jeelunbound.photofriends.core.SignupInputs
import org.jeelunbound.photofriends.storage.AccountAvatarStore
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer

/** Provider-backed signup only; this screen never invents a user or a verified session. */
class SignupActivity : PhotoScreen() {
    private enum class Page { METHODS, EMAIL, PHONE, CODE, VERIFY_EMAIL, SIGNED_IN }
    private lateinit var gateway: FirebaseSignupGateway
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var page = Page.METHODS
    private var signIn = false
    private var busy = false
    private var callbackGeneration = 0
    private var status: String? = null
    private val fields = mutableListOf<EditText>()
    private var avatarPickerAccess: VerifiedAccountAccess? = null
    private var profileGeneration = 0
    private var profileAccess: VerifiedAccountAccess? = null
    private var sessionWatch: AutoCloseable? = null
    private val avatarStore by lazy { AccountAvatarStore(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gateway = FirebaseSignupGateway.get(applicationContext)
        page = savedInstanceState?.getString("signup_page")?.let { runCatching { Page.valueOf(it) }.getOrNull() } ?: Page.METHODS
        signIn = savedInstanceState?.getBoolean("sign_in", false) ?: false
        if (page == Page.CODE && !gateway.phoneCodeAvailable) page = Page.PHONE
        val existing = gateway.currentSession()
        if (existing != null) page = if (existing.verified) Page.SIGNED_IN else Page.VERIFY_EMAIL
        else if (page == Page.SIGNED_IN || page == Page.VERIFY_EMAIL) page = Page.METHODS
        else if (page == Page.PHONE && gateway.phoneCodeAvailable) page = Page.CODE
        val root = FrameLayout(this)
        val layout = column(this)
        val bar = screenBar(getString(R.string.account_settings), getString(R.string.signup_back), ::goBack)
        bar.addView(icon(Mark.PRIVACY, getString(R.string.signup_privacy_title)) {
            AlertDialog.Builder(this).setTitle(R.string.signup_privacy_title).setMessage(R.string.signup_privacy_body).setPositiveButton(R.string.done, null).show()
        }.apply { id = R.id.signup_privacy })
        layout.addView(bar)
        content = formColumn()
        scroll = ScrollView(this).apply { id = R.id.signup_scroll; isFillViewport = true; addView(content) }
        layout.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        install(root)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::goBack)
        }
        render()
    }

    // API 33+ registers the platform predictive back callback above.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Compatibility with the system Back button on Android 10–12.")
    override fun onBackPressed() = goBack()

    private fun goBack() {
        if (busy && page != Page.PHONE) return
        callbackGeneration++
        busy = false
        gateway.cancelPhoneVerification()
        if (page == Page.METHODS || page == Page.SIGNED_IN || page == Page.VERIFY_EMAIL) finish()
        else {
            clearInputs()
            page = Page.METHODS
            signIn = false
            status = null
            render()
        }
    }

    private fun render() {
        profileGeneration++
        profileAccess = null
        content.removeAllViews(); fields.clear()
        if (gateway.configured && page in listOf(Page.EMAIL, Page.PHONE, Page.CODE)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        val title = when (page) {
            Page.METHODS -> R.string.signup_title
            Page.EMAIL -> if (signIn) R.string.signup_email_signin else R.string.signup_email_title
            Page.PHONE -> R.string.signup_phone_title
            Page.CODE -> R.string.signup_code_title
            Page.VERIFY_EMAIL -> R.string.signup_verify_title
            Page.SIGNED_IN -> R.string.account_profile
        }
        if(page==Page.METHODS) content.addView(emblem(Mark.ACCOUNT))
        else if(page!=Page.SIGNED_IN) content.addView(emblem(when(page) {
            Page.EMAIL,Page.VERIFY_EMAIL -> Mark.EMAIL
            else -> Mark.PHONE
        }))
        content.addView(pageTitle(getString(title), 32f), block(this,if(page==Page.METHODS) 20 else 0))
        content.appear(8,180)
        val body = when (page) {
            Page.METHODS -> R.string.signup_intro
            Page.EMAIL -> R.string.signup_email_body
            Page.PHONE -> R.string.signup_phone_body
            Page.CODE -> R.string.signup_code_body
            Page.VERIFY_EMAIL -> if (gateway.emulated) R.string.account_local_verify else R.string.signup_verify_body
            Page.SIGNED_IN -> R.string.signup_success_body
        }
        if (page != Page.SIGNED_IN) {
            val description = if (page == Page.METHODS && !gateway.configured) R.string.account_service_unavailable else body
            content.addView(text(getString(description), 16f, color = R.color.secondary), block(this, 10))
        }
        if (busy || status != null) content.addView(text(if (busy) getString(R.string.signup_connecting) else status.orEmpty(), 15f, color = R.color.ink)
            .apply { id = R.id.signup_status; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }, block(this, 16))
        if (gateway.emulated) {
            content.addView(text(getString(R.string.account_local_demo), 14f, color = R.color.secondary), block(this, 12))
        }
        when (page) {
            Page.METHODS -> {
                if (gateway.configured) {
                    method(R.string.signup_with_email, R.id.signup_email, Mark.EMAIL, Page.EMAIL)
                    if (gateway.phoneConfigured) method(R.string.signup_with_phone, R.id.signup_phone, Mark.PHONE, Page.PHONE)
                    else content.addView(text(getString(R.string.account_phone_unavailable), 14f, color = R.color.secondary), block(this, 12))
                }
                content.addView(text(getString(R.string.account_use_without_signin), 16f, color = R.color.secondary), block(this, 12))
                if(!gateway.configured) {
                    section(content,R.string.account_privacy_section)
                    setting(R.string.signup_privacy_title,View.generateViewId()) { findViewById<View>(R.id.signup_privacy).performClick() }
                    content.addView(button(getString(R.string.done)) { finish() },block(this,24))
                }
            }
            Page.EMAIL -> emailForm()
            Page.PHONE -> phoneForm()
            Page.CODE -> codeForm()
            Page.VERIFY_EMAIL -> {
                action(getString(R.string.signup_check_verification), R.id.signup_refresh, enabled = gateway.configured) { connect { gateway.refreshSession(this, it) } }
                action(getString(R.string.signup_resend), R.id.signup_resend, primary = false, enabled = gateway.configured) { connect { gateway.resendEmailVerification(this, it) } }
                signOut()
            }
            Page.SIGNED_IN -> {
                profileForm()
                action(getString(R.string.done), R.id.signup_done) { finish() }
            }
        }
        fields.lastOrNull()?.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        scroll.post { scroll.scrollTo(0, 0) }
    }

    private fun method(label: Int, identity: Int, mark: Mark, next: Page) {
        val row = FrameLayout(this)
        val choose = button(getString(label), false) { page = next; status = null; render() }.apply {
            id = identity
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPaddingRelative(px(56), px(16), px(16), px(16))
            background = pressable(R.color.surface,18)
            setTextColor(getColor(R.color.ink))
        }
        row.addView(choose, FrameLayout.LayoutParams(-1, -2))
        row.addView(PhotoMark(this, mark, R.color.accent), FrameLayout.LayoutParams(px(32), px(32), Gravity.START or Gravity.CENTER_VERTICAL).apply { marginStart = px(14) })
        content.addView(row, block(this, if (next == Page.EMAIL) 24 else 8))
    }

    private fun emailForm() {
        val available = gateway.configured
        val name = if (!signIn) field(R.string.signup_name_label, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, R.id.signup_name, available, View.AUTOFILL_HINT_NAME) else null
        val email = field(R.string.signup_email_label, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, R.id.signup_email_input, available, View.AUTOFILL_HINT_EMAIL_ADDRESS)
        val password = field(R.string.signup_password_label, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, R.id.signup_password, available, if (signIn) View.AUTOFILL_HINT_PASSWORD else "newPassword")
        if (!signIn) content.addView(text(getString(R.string.signup_password_hint), 13f, color = R.color.secondary), block(this, 8))
        action(getString(if (signIn) R.string.signup_signin else R.string.signup_create), R.id.signup_submit, enabled = available) {
            val checkedEmail = checked(email, SignupInputs::email) ?: return@action
            // Existing passwords may predate our current creation policy; do not rewrite them.
            val checkedPassword = if (signIn) password.text.toString().takeIf { it.isNotEmpty() && it.length <= 4096 }
                ?: run { password.error = getString(R.string.signup_password_required); return@action }
                else checked(password, SignupInputs::password) ?: return@action
            val checkedName = name?.let { checked(it, SignupInputs::name) ?: return@action }
            clearInputs()
            connect { callback ->
                if (signIn) gateway.signInEmail(this, checkedEmail, checkedPassword, callback)
                else gateway.createEmail(this, requireNotNull(checkedName), checkedEmail, checkedPassword, callback)
            }
        }
        if (signIn) action(getString(R.string.account_reset_password), View.generateViewId(), primary = false, enabled = available) {
            val address = checked(email, SignupInputs::email) ?: return@action
            clearInputs()
            connect { gateway.resetEmailPassword(address, it) }
        }
        action(getString(if (signIn) R.string.signup_need_account else R.string.signup_have_account), R.id.signup_switch, primary = false) {
            clearInputs(); signIn = !signIn; status = null; render()
        }
    }

    private fun phoneForm() {
        val phone = field(R.string.signup_phone_label, InputType.TYPE_CLASS_PHONE, R.id.signup_phone_input, gateway.phoneConfigured, View.AUTOFILL_HINT_PHONE)
        if (!gateway.phoneConfigured && gateway.configured) content.addView(text(getString(R.string.signup_phone_not_connected), 15f, color = R.color.secondary), block(this, 12))
        content.addView(text(getString(if (gateway.emulated) R.string.account_local_phone else R.string.signup_phone_consent), 13f, color = R.color.secondary), block(this, 16))
        action(getString(R.string.signup_send_code), R.id.signup_submit, enabled = gateway.phoneConfigured) {
            val number = checked(phone, SignupInputs::phone) ?: return@action
            clearInputs()
            connect { gateway.requestPhoneCode(this, number, it) }
        }
    }

    private fun codeForm() {
        val code = field(R.string.signup_code_label, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD,
            R.id.signup_code_input, gateway.phoneConfigured, "smsOTPCode")
        action(getString(R.string.signup_verify_code), R.id.signup_submit, enabled = gateway.phoneConfigured) {
            val value = checked(code, SignupInputs::code) ?: return@action
            clearInputs()
            connect { gateway.confirmPhoneCode(this, value, it) }
        }
        action(getString(R.string.signup_another_number), R.id.signup_switch, primary = false) {
            gateway.cancelPhoneVerification(); page = Page.PHONE; status = null; render()
        }
    }

    private fun profileForm() {
        val access = gateway.verifiedAccess() ?: return
        profileAccess = access
        val displayName = gateway.currentSession()?.displayName?.takeIf(String::isNotBlank).orEmpty()
        val portrait = FrameLayout(this)
        portrait.addView(friendInitial(displayName.ifBlank { "?" }, 64), FrameLayout.LayoutParams(-1, -1))
        val identity = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(portrait, LinearLayout.LayoutParams(px(64), px(64)))
            if (displayName.isNotBlank()) addView(text(displayName, 21f, true), LinearLayout.LayoutParams(0, -2, 1f)
                .apply { marginStart = px(14) })
        }
        content.addView(identity, block(this, 16))
        section(content, R.string.account_identity_section, 20)
        if (displayName.isBlank()) content.addView(text(getString(R.string.account_name_needed), 15f, color = R.color.secondary), block(this, 8))
        setting(R.string.account_edit_name, View.generateViewId()) { editProfileName(access, displayName) }
        setting(R.string.account_pick_avatar, R.id.account_pick_avatar) { chooseAvatar(access) }
        val remove = setting(R.string.account_remove_avatar, R.id.account_remove_avatar) { saveAvatar(access, null) }
        remove.visibility = View.GONE
        section(content, R.string.account_match_section)
        content.addView(text(getString(R.string.account_face_intro), 15f, color = R.color.secondary), block(this, 8))
        val eligibility = text(getString(R.string.reference_loading), 14f, color = R.color.secondary)
        content.addView(eligibility, block(this, 8))
        setting(R.string.account_face, R.id.account_face) {
            if (gateway.isVerifiedAccount(access)) {
                startActivity(Intent(this, LocalFaceReferenceActivity::class.java)
                    .putExtra(LocalFaceReferenceActivity.EXTRA_ACCOUNT, access.userId))
            }
        }
        section(content, R.string.account_privacy_section)
        setting(R.string.eth_account_title, R.id.eth_account_open) {
            if (gateway.isVerifiedAccount(access)) startActivity(EthereumIdentityActivity.accountIntent(this, access))
        }
        setting(R.string.signup_signout, R.id.signup_signout) { connect { gateway.signOut(this, it) } }
        setting(R.string.account_deleted_info, R.id.account_delete) {
            val dialog = AlertDialog.Builder(this).setTitle(R.string.account_deleted_info)
            if (gateway.accountDeletionConfigured) {
                dialog.setMessage(if (gateway.emulated) R.string.account_local_delete_confirm else R.string.account_cloud_delete_confirm)
                    .setNegativeButton(R.string.not_now, null)
                    .setPositiveButton(if (gateway.emulated) R.string.account_local_delete else R.string.account_cloud_delete) { _, _ ->
                        connect { gateway.deleteLocalAccount(access, it) }
                    }
            } else dialog.setMessage(R.string.account_deletion_unavailable).setPositiveButton(R.string.done, null)
            dialog.show()
        }
        loadProfileMedia(access, portrait, remove, eligibility)
    }

    private fun setting(label: Int, id: Int, click: () -> Unit): Button =
        button(getString(label), false, click).apply {
            this.id = id
            isEnabled = !busy
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPaddingRelative(px(14),px(12),px(12),px(12))
            background=pressable(R.color.surface,14)
            setTextColor(getColor(if(id==R.id.account_delete) R.color.accent else R.color.ink))
            content.addView(this, block(this@SignupActivity, 2))
        }

    private fun editProfileName(access: VerifiedAccountAccess, displayName: String) {
        val form = formColumn().apply { setPadding(px(24), px(8), px(24), px(12)) }
        val name = EditText(this).apply {
            id = R.id.signup_name
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSingleLine = true
            isSaveEnabled = false
            setText(displayName)
        }
        form.addView(text(getString(R.string.signup_name_label), 14f, true).apply { labelFor = name.id })
        form.addView(name, block(this, 4))
        val dialog = AlertDialog.Builder(this).setTitle(R.string.account_edit_name).setView(form)
            .setNegativeButton(R.string.not_now, null)
            .setPositiveButton(R.string.account_save_name, null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = checked(name, SignupInputs::name) ?: return@setOnClickListener
                dialog.dismiss()
                connect { gateway.updateName(access, value, it) }
            }
        }
        dialog.show()
    }

    private fun loadProfileMedia(access: VerifiedAccountAccess, portrait: FrameLayout, remove: Button, eligibility: TextView) {
        val generation = profileGeneration
        PROFILE_WORKER.execute {
            if (!gateway.isVerifiedAccount(access)) return@execute
            val uri = avatarStore.load(access.userId)
            val thumbnail = uri?.let { runCatching { avatarStore.thumbnail(it) }.getOrNull() }
            val enrollmentStatus = runCatching {
                val record = EncryptedEnrollmentStore(applicationContext).load(LocalFaceReferenceActivity.accountOwner(access.userId))
                if (record?.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION && record.consent.version == LocalFaceReferenceActivity.CONSENT_VERSION)
                    R.string.account_face_saved else R.string.account_face_needed
            }.getOrDefault(R.string.account_face_unavailable)
            runOnUiThread {
                if (isDestroyed || generation != profileGeneration || !gateway.isVerifiedAccount(access)) {
                    thumbnail?.recycle()
                    return@runOnUiThread
                }
                eligibility.setText(enrollmentStatus)
                if (uri != null) remove.visibility = View.VISIBLE
                if (thumbnail != null) {
                    portrait.removeAllViews()
                    portrait.addView(ImageView(this).apply {
                        setImageBitmap(thumbnail); scaleType = ImageView.ScaleType.CENTER_CROP
                        background = fill(R.color.tint, 32); clipToOutline = true
                        contentDescription = getString(R.string.account_avatar)
                    }, FrameLayout.LayoutParams(-1, -1))
                }
            }
        }
    }

    private fun chooseAvatar(access: VerifiedAccountAccess) {
        if (!gateway.isVerifiedAccount(access)) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        try {
            avatarPickerAccess = access
            @Suppress("DEPRECATION")
            startActivityForResult(pick, PICK_AVATAR)
        } catch (_: Exception) {
            avatarPickerAccess = null; status = getString(R.string.account_avatar_failed); render()
        }
    }

    @Deprecated("Returns the Android document read grant to the originating screen.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK_AVATAR) return
        val access = avatarPickerAccess
        avatarPickerAccess = null
        if (access != null && resultCode == RESULT_OK && gateway.isVerifiedAccount(access)) {
            val uri = data?.data?.takeIf { it.scheme == "content" }
            if (uri == null) { status = getString(R.string.account_avatar_failed); render() }
            else saveAvatar(access, uri)
        }
    }

    private fun saveAvatar(access: VerifiedAccountAccess, uri: Uri?) {
        if (busy) return
        busy = true
        status = null
        render()
        PROFILE_WORKER.execute {
            val saved = runCatching {
                gateway.withVerifiedAccount(access) { avatarStore.replace(access.userId, uri); true } == true
            }.getOrDefault(false)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                if (!gateway.isVerifiedAccount(access)) page = Page.METHODS
                else status = getString(if (saved) R.string.account_profile_saved else R.string.account_avatar_failed)
                render()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        sessionWatch = gateway.watchSession {
            if (page == Page.SIGNED_IN && !busy && profileAccess?.let(gateway::isVerifiedAccount) != true) {
                avatarPickerAccess = null
                page = Page.METHODS
                render()
            }
        }
    }

    override fun onStop() {
        sessionWatch?.close()
        sessionWatch = null
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (page == Page.SIGNED_IN && !busy) {
            if (gateway.verifiedAccess() == null) page = Page.METHODS
            render()
        }
    }

    private fun signOut() = action(getString(R.string.signup_signout), R.id.signup_signout, primary = false) {
        connect { gateway.signOut(this, it) }
    }

    private fun field(label: Int, type: Int, identity: Int, available: Boolean, autofill: String): EditText {
        val caption = text(getString(label), 14f, true)
        val input = EditText(this).apply {
            id = identity; inputType = type; textSize = 17f; isSingleLine = true
            isSaveEnabled = false; isEnabled = available && !busy
            setAutofillHints(autofill)
            setTextColor(getColor(R.color.ink)); setHintTextColor(getColor(R.color.secondary))

            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_NEXT
            albumInput()
        }
        caption.labelFor = identity
        fields.lastOrNull()?.nextFocusForwardId = identity
        content.addView(caption, block(this, 18)); content.addView(input, block(this, 3)); fields.add(input)
        return input
    }
    private fun action(label: String, identity: Int, primary: Boolean = true, enabled: Boolean = true, action: () -> Unit): Button =
        button(label, primary, action).apply {
            id = identity; isEnabled = enabled && !busy
            if (!isEnabled) {
                setTextColor(getColor(R.color.secondary))
                background = fill(R.color.tint, 14)
            }
            content.addView(this, block(this@SignupActivity, 12))
        }

    private fun checked(field: EditText, validate: (String) -> String): String? = try { validate(field.text.toString()) }
        catch (failure: IllegalArgumentException) { field.error = failure.message; field.requestFocus(); null }

    private fun clearInputs() { fields.forEach { it.text?.clear() } }

    private fun connect(operation: ((SignupOutcome) -> Unit) -> Unit) {
        if (busy) return
        val ticket = ++callbackGeneration
        currentFocus?.let { focus ->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                .hideSoftInputFromWindow(focus.windowToken, 0)
        }
        busy = true; status = null; render()
        try {
            operation { outcome ->
                runOnUiThread {
                    if (isDestroyed || ticket != callbackGeneration) return@runOnUiThread
                    busy = false
                    when (outcome.kind) {
                        SignupKind.EMAIL_VERIFICATION_SENT -> { page = Page.VERIFY_EMAIL; status = getString(if (gateway.emulated) R.string.account_local_link_ready else R.string.signup_verification_sent) }
                        SignupKind.EMAIL_UNVERIFIED -> { page = Page.VERIFY_EMAIL; status = getString(R.string.signup_not_verified) }
                        SignupKind.VERIFIED -> {
                            if (outcome.session?.verified == true) { page = Page.SIGNED_IN; status = null }
                            else { page = Page.METHODS; status = getString(R.string.signup_failed) }
                        }
                        SignupKind.PASSWORD_RESET_REQUESTED -> status = getString(if (gateway.emulated) R.string.account_local_reset else R.string.account_reset_requested)
                        SignupKind.PROFILE_SAVED -> status = getString(R.string.account_profile_saved)
                        SignupKind.CODE_INVALID -> status = getString(R.string.account_code_invalid)
                        SignupKind.CODE_EXPIRED -> { page = Page.PHONE; status = getString(R.string.account_code_expired) }
                        SignupKind.NETWORK_UNAVAILABLE -> status = getString(R.string.account_network_unavailable)
                        SignupKind.DELETED -> { page = Page.METHODS; status = getString(R.string.account_local_deleted) }
                        SignupKind.DELETION_REAUTH -> status = getString(R.string.account_deletion_reauth)
                        SignupKind.DELETION_LOCAL_FAILED -> status = getString(R.string.account_deletion_local_failed)
                        SignupKind.DELETION_PENDING -> {
                            if (gateway.emulated) status = getString(R.string.account_deletion_pending)
                            else { page = Page.METHODS; status = getString(R.string.account_cloud_delete_pending) }
                        }
                        SignupKind.DELETION_UNCONFIRMED -> status = getString(if (gateway.connectedFriends) R.string.connected_deletion_unconfirmed else R.string.account_deletion_unconfirmed)
                        SignupKind.CODE_SENT -> { page = Page.CODE; status = null }
                        SignupKind.NOT_CONFIGURED -> status = getString(R.string.signup_not_connected)
                        SignupKind.CANCELLED -> { page = Page.METHODS; status = null }
                        SignupKind.RATE_LIMITED -> status = getString(R.string.signup_rate_limited)
                        SignupKind.SIGNED_OUT -> { page = Page.METHODS; status = null }
                        SignupKind.BUSY -> status = getString(R.string.signup_busy)
                        SignupKind.FAILED -> status = getString(R.string.signup_failed)
                    }
                    if (gateway.currentSession() == null && page == Page.SIGNED_IN) page = Page.METHODS
                    render()
                }
            }
        } catch (_: Exception) { busy = false; status = getString(R.string.signup_failed); render() }
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("signup_page", page.name); outState.putBoolean("sign_in", signIn)
        super.onSaveInstanceState(outState)
    }
    private companion object {
        const val PICK_AVATAR = 72
        val PROFILE_WORKER = Executors.newSingleThreadExecutor()
    }

    override fun onDestroy() {
        callbackGeneration++
        if (isFinishing) gateway.cancelPhoneVerification()
        clearInputs(); super.onDestroy()
    }
}
