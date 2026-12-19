package org.jeelunbound.photofriends.auth

import android.os.Build
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyStore
import java.security.NoSuchAlgorithmException
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.KeyAgreement
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.core.*
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.storage.VersionedEnrollment
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ReferenceFoundationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun base64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun denied(block: () -> Unit) { try { block(); fail("Expected rejection") } catch (_: Exception) { } }

    @Test fun swiftExchange() {
        require(context.packageName.endsWith(".authlocal"))
        // Public RFC fixture scalar, only in the instrumentation test package.
        val sk = "f3ce7fdae57e1a310d87f1ebbde6f328be0a99cdbcadf4d6589cf29de4b8ffd2".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val info = "photo-mitra.interop.synthetic".toByteArray()
        val aad = "fixture-aad".toByteArray()
        val plain = "synthetic-reference-v1".toByteArray()
        val input = Base64.decode(requireNotNull(InstrumentationRegistry.getArguments().getString("swiftPacket")), Base64.NO_WRAP)
        assertArrayEquals(plain, ReferenceHpke.open(sk, info, aad, input))
        denied { ReferenceHpke.open(ReferenceHpke.generate(), info, aad, input) }
        denied { ReferenceHpke.open(sk, info, aad + 0.toByte(), input) }
        denied { ReferenceHpke.open(sk, info, aad, input.clone().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }) }
        File(context.cacheDir, "synthetic-interop.bin").writeBytes(ReferenceHpke.seal(ReferenceHpke.publicKey(sk), info, aad, plain))
    }

    @Test fun pinnedReceiverAndVaultIsolation() {
        val uid = "fixture-" + UUID.randomUUID(); val peer = "fixture-" + UUID.randomUUID()
        val vault = ReferenceKeyVault(context, uid, 1); val other = ReferenceKeyVault(context, peer, 1)
        try {
            val own = ConnectedDeviceKeys.create(uid, 1); val sender = ConnectedDeviceKeys.create(peer, 1)
            val pk = vault.prepare(); val peerPk = other.prepare()
            if (Build.VERSION.SDK_INT in 29..30) {
                assertThrows(NoSuchAlgorithmException::class.java) { KeyAgreement.getInstance("ECDH", "AndroidKeyStore") }
                InstrumentationRegistry.getInstrumentation().sendStatus(2, fixtureKeyProtection(uid, 1, own))
            }
            val h = ReferenceHeader(
                ReferenceDevice(peer, 1, ReferenceHpke.fingerprint(sender.public.encoded), ReferenceHpke.fingerprint(peerPk)),
                ReferenceDevice(uid, 1, ReferenceHpke.fingerprint(own.public.encoded), ReferenceHpke.fingerprint(pk)),
                UUID.randomUUID(), 1, UUID.randomUUID(), 1, UUID.randomUUID(), "fixture-model", UUID.randomUUID(), 100, 200)
            if (Build.VERSION.SDK_INT in 29..30) {
                val key = ReferenceKeyProtection.HARDWARE_NON_EXPORTABLE
                // Even an optimistic classification cannot override the platform minimum.
                for (agreement in listOf(key, ReferenceKeyProtection.KEYSTORE_WRAPPED_SOFTWARE)) {
                    assertFalse(ReferenceDeviceEligibility.permits(h.recipient, h.recipient,
                        ReferenceDeviceEvidence(h.recipient, Build.VERSION.SDK_INT, key, agreement)))
                }
            }
            val packet = ReferenceEnvelope.seal(h, sender.private, pk, byteArrayOf(42))
            denied { vault.openPinned(packet, h, 105) }
            val pin = JSONArray().put(h.relationship.toString()).put(1).put(1).put(1).put(base64(sender.public.encoded))
            vault.pin(peer, JSONArray(pin.toString()).put(base64(pk)).toString())
            denied { vault.openPinned(packet, h, 105) }
            vault.pin(peer, pin.put(base64(peerPk)).toString())
            denied { other.openPinned(packet, h, 105) }
            assertArrayEquals(byteArrayOf(42), vault.openPinned(packet, h, 105))
            denied { ReferenceKeyVault(context, uid, 1).openPinned(packet, h, 106) }
            val next = ReferenceKeyVault(context, uid, 2)
            next.prepare(); assertNull(next.pinned(peer)); next.clear(2)
            denied { vault.withSecret { } }
            assertArrayEquals(peerPk, other.prepare())
            // A missing wrapping key must fail closed without silently generating a replacement.
            val alias = "pm.ref.v1." + ReferenceHpke.fingerprint(uid.toByteArray()) + ".2"
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias) }
            denied { next.prepare() }
            assertFalse("Missing wrapping key is not silently recreated", keyStore.containsAlias(alias))
        } finally {
            vault.clear(); other.clear(); ConnectedDeviceKeys.clear(uid); ConnectedDeviceKeys.clear(peer)
        }
    }

    @Test fun encryptedVaultSurvivesDependencyUpgrade() {
        val args = InstrumentationRegistry.getArguments()
        val phase = args.getString("bcUpgradePhase")
        org.junit.Assume.assumeTrue(phase == "seed" || phase == "verify")
        require(context.packageName.endsWith(".authlocal"))
        val run = UUID.fromString(requireNotNull(args.getString("bcUpgradeRun"))).toString()
        val uid = "bc-upgrade-$run"
        val peer = "$uid-peer"
        val vault = ReferenceKeyVault(context, uid, 1)
        val other = ReferenceKeyVault(context, peer, 1)
        val payload = "fictional-upgrade-record".toByteArray()
        fun cleanUp() {
            vault.clear()
            other.clear()
            ConnectedDeviceKeys.clear(uid)
            ConnectedDeviceKeys.clear(peer)
        }
        var seeded = false
        try {
            val preparing = phase == "seed"
            val ours = requireNotNull(if (preparing) ConnectedDeviceKeys.create(uid, 1) else ConnectedDeviceKeys.read(uid, 1))
            val theirs = requireNotNull(if (preparing) ConnectedDeviceKeys.create(peer, 1) else ConnectedDeviceKeys.read(peer, 1))
            val public = if (preparing) vault.prepare() else vault.withSecret(ReferenceHpke::publicKey)
            val peerPublic = if (preparing) other.prepare() else other.withSecret(ReferenceHpke::publicKey)
            val header = ReferenceHeader(
                ReferenceDevice(peer, 1, ReferenceHpke.fingerprint(theirs.public.encoded), ReferenceHpke.fingerprint(peerPublic)),
                ReferenceDevice(uid, 1, ReferenceHpke.fingerprint(ours.public.encoded), ReferenceHpke.fingerprint(public)),
                UUID.fromString(run), 1, UUID(0, 1), 1, UUID(0, 2), "fictional-upgrade", UUID(0, 3), 100, 200,
            )
            if (preparing) {
                require(vault.relayRecord(peer, staged = false) == null)
                val pin = JSONArray().put(run).put(1).put(1).put(1)
                    .put(base64(theirs.public.encoded)).put(base64(peerPublic))
                vault.pin(peer, pin.toString())
                val packet = ReferenceEnvelope.seal(header, theirs.private, public, payload)
                vault.saveRelay(peer, staged = false, JSONObject().put("packet", base64(packet)))
                seeded = true
            } else {
                val record = requireNotNull(vault.relayRecord(peer, staged = false))
                val packet = Base64.decode(record.getString("packet"), Base64.NO_WRAP)
                denied { other.openPinned(packet, header, 105) }
                assertArrayEquals(payload, vault.openPinned(packet, header, 105))
                denied { vault.openPinned(packet, header, 106) }
            }
        } finally {
            if (!seeded) cleanUp()
        }
    }

    @Test fun bothDevicesIndependentlyComputeTheSameSafetyNumber() {
        val a = "fixture-" + UUID.randomUUID(); val b = "fixture-" + UUID.randomUUID()
        val va = ReferenceKeyVault(context, a, 1); val vb = ReferenceKeyVault(context, b, 2)
        fun device(keys: java.security.KeyPair, pk: ByteArray, epoch: Int): JSONObject {
            val domain = "photo-mitra.bundle.v2".toByteArray() + byteArrayOf(0)
            return JSONObject().put("epoch", epoch).put("key", base64(keys.public.encoded)).put("enc", base64(pk))
                .put("fingerprint", ReferenceHpke.fingerprint(domain + keys.public.encoded + pk))
        }
        fun snapshot(my: JSONObject, their: JSONObject) = JSONObject().put("self", my).put("peer", their)
            .put("scope", JSONObject().put("sender", my.getLong("epoch")).put("recipient", their.getLong("epoch")))
        try {
            val ka = ConnectedDeviceKeys.create(a, 1); val kb = ConnectedDeviceKeys.create(b, 2)
            val local = device(ka, va.prepare(), 1); val remote = device(kb, vb.prepare(), 2)
            val first = ConnectedDeviceKeys.safetyNumber(context, a, ka, b, snapshot(local, remote))
            assertEquals(first, ConnectedDeviceKeys.safetyNumber(context, b, kb, a, snapshot(remote, local)))
            val substituted = device(kb, va.prepare(), 2)
            assertNotEquals(first, ConnectedDeviceKeys.safetyNumber(context, a, ka, b, snapshot(local, substituted)))
            denied { ConnectedDeviceKeys.safetyNumber(context, b, kb, a, snapshot(substituted, local)) }
        } finally { va.clear(); vb.clear(); ConnectedDeviceKeys.clear(a); ConnectedDeviceKeys.clear(b) }
    }

    @Test fun opaqueAgreementCapabilityOnThisRuntime() {
        org.junit.Assume.assumeTrue(Build.VERSION.SDK_INT >= 31)
        val scope = "pm.probe." + UUID.randomUUID()
        val aliases = listOf("$scope.sender.1", "$scope.receiver.1", "$scope.receiver.2")
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        fun create(alias: String) = KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_AGREE_KEY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).build())
            generateKeyPair().also { assertNull(it.private.encoded) }
        }
        val remote = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        fun agree(local: KeyPair, provider: String?, peer: KeyPair): ByteArray {
            val agreement = if (provider == null) KeyAgreement.getInstance("ECDH") else KeyAgreement.getInstance("ECDH", provider)
            return agreement.run { init(local.private); doPhase(peer.public, true); generateSecret() }
        }
        fun checkAgreement(local: KeyPair, checkSecret: (ByteArray) -> Unit) {
            val opaque = agree(local, "AndroidKeyStore", remote)
            try {
                val expected = agree(remote, null, local)
                try {
                    assertArrayEquals(expected, opaque)
                    checkSecret(opaque)
                } finally {
                    expected.fill(0)
                }
            } finally {
                opaque.fill(0)
            }
        }
        try {
            val sender = create(aliases[0])
            val receiver = create(aliases[1])
            val rotated = create(aliases[2])
            checkAgreement(receiver) { original ->
                checkAgreement(sender) { wrong -> assertFalse(original.contentEquals(wrong)) }
                checkAgreement(rotated) { replacement -> assertFalse(original.contentEquals(replacement)) }
            }
            store.deleteEntry(aliases[1])
            assertFalse(store.containsAlias(aliases[1]))
            denied { agree(receiver, "AndroidKeyStore", remote).fill(0) }
            checkAgreement(rotated) {}
            checkAgreement(sender) {}
        } finally {
            aliases.forEach(store::deleteEntry)
        }
    }

    @Test fun versionedSourceRejectsObsoleteWithdrawnAndWrongOwnerEnrollment() {
        val uid = "fictional-reference-owner"
        var active = true
        val session = object : ConnectedSession {
            override val uid = "fictional-reference-owner"
            override fun active() = active
            override fun <T : Any> withCurrent(action: () -> T): T? = if (active) action() else null
            override fun watch(onChange: () -> Unit) = AutoCloseable {}
            override fun endpoint(callback: (FriendEndpoint?) -> Unit) = callback(null)
        }
        fun enrollment(owner: String) = VersionedEnrollment(UUID.randomUUID(), EnrollmentRecord(
            LocalFaceReferenceActivity.accountOwner(owner),
            FaceEmbedding(ConnectedReferenceV1.EMBEDDING_MODEL, FloatArray(128).apply { this[0] = 1f }),
            EnrollmentConsent("fictional-v1", java.time.Instant.EPOCH),
        ))
        var current: VersionedEnrollment? = enrollment(uid)
        val profile = VersionedEnrollmentReference(session) { current }
        val first = requireNotNull(profile.localVersion())
        val payload = requireNotNull(profile.outbound(first))
        try {
            assertEquals(ConnectedReferenceV1.EMBEDDING_MODEL, profile.decode(uid, first, payload).modelVersion)
            current = enrollment(uid)
            assertNotEquals(first, profile.localVersion())
            assertNull(profile.outbound(first))
            current = enrollment("different-fictional-owner")
            assertNull(profile.localVersion())
            assertNull(profile.outbound(requireNotNull(current).revision.toString()))
            current = null
            assertNull(profile.localVersion())
            current = enrollment(uid)
            val next = requireNotNull(profile.localVersion())
            active = false
            assertNull(profile.localVersion())
            assertNull(profile.outbound(next))
        } finally { payload.fill(0) }
    }

    @Test fun storedEnrollmentRevisionSurvivesReloadAndChangesOnReplacement() {
        val uid = "fixture-" + UUID.randomUUID()
        val owner = LocalFaceReferenceActivity.accountOwner(uid)
        val store = EncryptedEnrollmentStore(context)
        val enrollment = EnrollmentRecord(owner,
            FaceEmbedding(ConnectedReferenceV1.EMBEDDING_MODEL, FloatArray(128).apply { this[0] = 1f }),
            EnrollmentConsent("fictional-v1", java.time.Instant.EPOCH))
        try {
            assertNull(store.loadVersioned(owner))
            store.replace(owner, enrollment)
            val first = requireNotNull(store.loadVersioned(owner)).revision
            assertEquals(first, EncryptedEnrollmentStore(context).loadVersioned(owner)?.revision)
            assertEquals(enrollment.consent.version, store.load(owner)?.consent?.version)
            store.replace(owner, enrollment)
            val next = requireNotNull(store.loadVersioned(owner)).revision
            assertNotEquals(first, next)
            store.delete(owner)
            assertNull(store.loadVersioned(owner))
            assertNull(store.load(owner))
        } finally { store.delete(owner) }
    }
}

/** Reports only local provider properties of the fixture's keys. It supplies no attestation. */
@Suppress("DEPRECATION")
internal fun fixtureKeyProtection(uid: String, epoch: Long, signing: KeyPair): Bundle {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val alias = "pm.ref.v1." + ReferenceHpke.fingerprint(uid.toByteArray()) + ".$epoch"
    val wrapper = requireNotNull(store.getKey(alias, null) as? SecretKey)
    assertNull(signing.private.encoded)
    assertNull(wrapper.encoded)
    val signingInfo = KeyFactory.getInstance("EC", "AndroidKeyStore")
        .getKeySpec(signing.private, KeyInfo::class.java)
    val wrapperInfo = SecretKeyFactory.getInstance("AES", "AndroidKeyStore")
        .getKeySpec(wrapper, KeyInfo::class.java) as KeyInfo
    assertEquals(KeyProperties.PURPOSE_SIGN, signingInfo.purposes)
    assertEquals(KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT, wrapperInfo.purposes)
    fun protection(info: KeyInfo): String =
        if (Build.VERSION.SDK_INT >= 31) when (val level = info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "software"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "trusted-environment"
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "strongbox"
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> "unknown-secure"
            KeyProperties.SECURITY_LEVEL_UNKNOWN -> "unknown"
            else -> "unrecognized-$level"
        } else if (info.isInsideSecureHardware) "secure-hardware" else "secure-hardware-not-reported"

    return Bundle().apply {
        putInt("keystore_api", Build.VERSION.SDK_INT)
        putString("signing_key_protection", protection(signingInfo))
        putString("wrapping_key_protection", protection(wrapperInfo))
        if (Build.VERSION.SDK_INT < 31) {
            putBoolean("signing_provider_reports_secure_hardware", signingInfo.isInsideSecureHardware)
            putBoolean("wrapper_provider_reports_secure_hardware", wrapperInfo.isInsideSecureHardware)
        }
    }
}
