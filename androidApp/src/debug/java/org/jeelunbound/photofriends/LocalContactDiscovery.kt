package org.jeelunbound.photofriends

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Data
import android.telephony.PhoneNumberUtils
import java.util.Locale
import org.jeelunbound.photofriends.auth.LocalAuth
import org.json.JSONObject

internal data class FixtureContactAccount(
    val username: String,
    val optedIn: Boolean,
    val verifiedOwnership: Boolean,
)

internal object LocalContactDiscovery {
    private class Fixtures(
        val region: String,
        val allowlist: Map<String, FixtureContactAccount>,
        val fixturePhones: (() -> Iterable<String>)?,
        val rawContactIds: Set<Long>,
    )

    @Volatile private var fixtures: Fixtures? = null

    /** The demo reads only explicitly registered fixture rows or injected fixture values. */
    fun installFixtures(
        region: String,
        allowlist: Map<String, FixtureContactAccount>,
        fixturePhones: (() -> Iterable<String>)? = null,
        rawContactIds: Set<Long> = emptySet(),
    ) {
        require(allowlist.size <= 10 && rawContactIds.size <= 100 && rawContactIds.all { it > 0 })
        require(allowlist.keys.all { it.matches(Regex("\\+[1-9][0-9]{1,14}")) })
        require(allowlist.values.all { it.username.matches(Regex("[a-z][a-z0-9_]{2,23}")) })
        fixtures = Fixtures(region, allowlist.toMap(), fixturePhones, rawContactIds.toSet())
    }

    fun clearFixtures() { fixtures = null }

    fun create(context: Context): ContactDiscovery? {
        val demo = fixtures ?: return null
        if (LocalAuth.friendEndpoint == null || !context.packageName.endsWith(".authlocal")) return null
        fun canRead() = fixtures === demo &&
            context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

        return ContactDiscovery { endpoint, stillAllowed ->
            fun allowed() = canRead() && stillAllowed()
            if (!allowed()) return@ContactDiscovery emptyList()
            val names = linkedSetOf<String>()
            fun consider(value: String) {
                val entry = normalizeContactPhone(value, demo.region)?.let(demo.allowlist::get)
                if (entry?.optedIn == true && entry.verifiedOwnership) names.add(entry.username)
            }
            if (demo.fixturePhones != null) {
                for (number in demo.fixturePhones().asSequence().take(MAX_ROWS)) {
                    if (!allowed()) break
                    consider(number)
                }
            } else {
                readFixtureNumbers(context, demo.rawContactIds, ::allowed, ::consider)
            }

            // Exactly the allowlisted synthetic usernames can leave this adapter.
            val found = linkedMapOf<String, JSONObject>()
            for (username in names) {
                if (!allowed()) return@ContactDiscovery emptyList()
                val row = endpoint.call("find", JSONObject().put("username", username)).optJSONObject("person")
                if (row != null && row.optString("state") == "NONE") found[row.getString("uid")] = row
            }
            if (allowed()) found.values.toList() else emptyList()
        }
    }

    private fun readFixtureNumbers(context: Context, ids: Set<Long>, allowed: () -> Boolean, consume: (String) -> Unit) {
        if (ids.isEmpty() || !allowed()) return
        val placeholders = ids.joinToString(",") { "?" }
        context.contentResolver.query(
            Phone.CONTENT_URI, arrayOf(Phone.NUMBER),
            "${Data.RAW_CONTACT_ID} IN ($placeholders)", ids.map(Long::toString).toTypedArray(), null,
        )?.use { cursor ->
            var rows = 0
            while (rows++ < MAX_ROWS && allowed() && cursor.moveToNext()) cursor.getString(0)?.let(consume)
        }
    }

    private const val MAX_ROWS = 5_000
}

internal fun normalizeContactPhone(raw: String, region: String): String? {
    if (raw.length > 80) return null
    val phone = PhoneNumberUtils.replaceUnicodeDigits(raw).trim()
    if (!phone.matches(Regex("\\+?[0-9() .\\-\\u00a0\\u2007\\u202f]+"))) return null
    val country = region.uppercase(Locale.ROOT)
    if (!phone.startsWith('+') && (country !in isoCountries)) return null
    return PhoneNumberUtils.formatNumberToE164(phone, country)
}

private val isoCountries = Locale.getISOCountries().toSet()
