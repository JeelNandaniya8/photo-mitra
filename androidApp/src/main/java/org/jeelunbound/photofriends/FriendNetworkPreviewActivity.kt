package org.jeelunbound.photofriends

import android.app.AlertDialog
import android.os.Bundle
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import org.jeelunbound.photofriends.core.AccountId
import org.jeelunbound.photofriends.core.ContactAccess
import org.jeelunbound.photofriends.core.NetworkPerson
import org.jeelunbound.photofriends.core.NetworkSession
import org.jeelunbound.photofriends.core.Relationship
import org.jeelunbound.photofriends.core.RelationshipAction
import org.jeelunbound.photofriends.core.SyntheticAccountNetwork

/** Internal-only fictional accounts, isolated from provider sessions and offline pairing. */
class FriendNetworkPreviewActivity : PhotoScreen() {
    private lateinit var content: LinearLayout
    private var session: NetworkSession? = null
    private var found: NetworkPerson? = null
    private var contactAccess: ContactAccess = ContactAccess.Denied
    private var search = ""
    private var message: Int? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) { finish(); return }
        val layout = column(this)
        layout.addView(icon(Mark.BACK, getString(R.string.signup_back)) { finish() })
        content = column(this).apply { setPadding(px(24), px(12), px(24), px(28)) }
        layout.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        install(FrameLayout(this).apply { addView(layout, FrameLayout.LayoutParams(-1, -1)) })
        render()
    }

    private fun render() {
        content.removeAllViews()
        heading(getString(R.string.network_preview), 28f)
        paragraph(R.string.network_preview_body)
        val active = session
        if (active == null) {
            SyntheticAccountNetwork.FIXTURES.forEach { (handle, name) ->
                action(name) { session = network.openSyntheticSession(handle); render() }
            }
            return
        }
        heading(network.profile(active)?.name.orEmpty(), 22f)
        action(getString(R.string.signup_signout)) { signOut(); render() }
        paragraph(if (network.isEnrolled(active)) R.string.network_enrolled else R.string.network_unenrolled)
        action(getString(if (network.isEnrolled(active)) R.string.network_withdraw else R.string.network_enroll)) {
            network.setSyntheticEnrollment(active, !network.isEnrolled(active)); render()
        }
        val input = EditText(this).apply {
            albumInput()
            id = R.id.network_username
            hint = getString(R.string.network_search_hint)
            isSingleLine = true
            isSaveEnabled = false
            setText(search)
        }
        content.addView(input, block(this, 20))
        action(getString(R.string.network_search)) {
            search = input.text.toString().trim().take(80)
            found = network.find(active, search)
            message = if (found == null) R.string.network_no_match else null
            render()
        }
        message?.let(::paragraph)
        val visible = network.people(active)
        found?.takeIf { result -> visible.none { it.profile.id == result.profile.id } }?.let { row(active, it) }
        if (visible.isNotEmpty()) heading(getString(R.string.network_relationships), 20f)
        visible.forEach { row(active, it) }
        action(getString(R.string.network_contacts), ::contactDialog)
        if (contactAccess == ContactAccess.Allowed) {
            val suggestions = network.discover(active, contactAccess).filter { it.relationship == Relationship.NONE }
            if (suggestions.isEmpty()) paragraph(R.string.network_contacts_empty)
            suggestions.filter { it.profile.id != found?.profile?.id }.forEach { row(active, it) }
        }
    }

    private fun contactDialog() {
        AlertDialog.Builder(this).setTitle(R.string.network_contacts)
            .setMessage(R.string.network_contacts_explainer)
            .setNegativeButton(R.string.network_contacts_deny) { _, _ -> contactAccess = ContactAccess.Denied; render() }
            .setPositiveButton(R.string.network_contacts_allow) { _, _ -> contactAccess = ContactAccess.Allowed; render() }
            .show()
    }

    private fun row(active: NetworkSession, person: NetworkPerson) {
        heading(person.profile.name, 18f)
        val id = person.profile.id
        when (person.relationship) {
            Relationship.NONE -> change(active, id, R.string.network_request, RelationshipAction.REQUEST)
            Relationship.INCOMING -> {
                paragraph(R.string.network_incoming)
                change(active, id, R.string.network_accept, RelationshipAction.ACCEPT)
                change(active, id, R.string.network_decline, RelationshipAction.DECLINE)
            }
            Relationship.OUTGOING -> {
                paragraph(R.string.network_outgoing)
                change(active, id, R.string.network_cancel, RelationshipAction.CANCEL)
            }
            Relationship.FRIEND -> {
                paragraph(if (network.canMatch(active, id)) R.string.network_match_eligible else R.string.network_match_ineligible)
                val granted = network.hasGranted(active, id)
                if (granted || network.isEnrolled(active)) {
                    action(getString(if (granted) R.string.network_revoke else R.string.network_authorize)) {
                        network.setReferencePermission(active, id, !granted); render()
                    }
                }
                change(active, id, R.string.network_remove, RelationshipAction.REMOVE)
            }
            Relationship.BLOCKED -> change(active, id, R.string.network_unblock, RelationshipAction.UNBLOCK)
            Relationship.UNAVAILABLE -> return
        }
        if (person.relationship != Relationship.BLOCKED) change(active, id, R.string.network_block, RelationshipAction.BLOCK)
    }

    private fun change(active: NetworkSession, id: AccountId, label: Int, action: RelationshipAction) =
        action(getString(label)) {
            message = if (network.change(active, id, action)) null else R.string.network_action_failed
            found = network.find(active, search)
            render()
        }

    private fun heading(value: String, size: Float) {
        content.addView(text(value, size, true).apply { isAccessibilityHeading = true }, block(this, 20))
    }

    private fun paragraph(label: Int) {
        content.addView(text(getString(label), 15f, color = R.color.secondary), block(this, 8))
    }

    private fun action(label: String, click: () -> Unit) {
        content.addView(button(label, false, click), block(this, 6))
    }

    private fun signOut() {
        session?.let(network::signOut)
        session = null; search = ""; found = null; contactAccess = ContactAccess.Denied; message = null
    }

    override fun onDestroy() { signOut(); super.onDestroy() }

    private companion object {
        val network = SyntheticAccountNetwork(SyntheticAccountNetwork.FIXTURES)
    }
}
