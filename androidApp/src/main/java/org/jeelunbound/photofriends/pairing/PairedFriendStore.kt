package org.jeelunbound.photofriends.pairing

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.concurrent.CopyOnWriteArraySet
import org.jeelunbound.photofriends.core.FaceEmbedding
import org.jeelunbound.photofriends.core.FriendExchange
import org.jeelunbound.photofriends.core.FriendReference
import org.jeelunbound.photofriends.core.EthereumDeviceProof
import org.jeelunbound.photofriends.vision.OpenCvFaceAnalyzer

class PairedFriend(val id: String, val name: String, val reference: FriendReference, val revision: String, val walletAddress: String? = null) {
    override fun toString() = "PairedFriend(redacted)"
}

/** Blocking device-scoped pairing operations; private keys stay in Android Keystore. */
class PairedFriendStore internal constructor(context: Context, private val namespace: String = "local") {
    init { require(namespace.matches(Regex("[a-zA-Z0-9]{1,64}"))) }
    private val file = File(context.noBackupFilesDir, "pairing-$namespace.db")
    private val aliasPrefix = "photo-mitra.pairing.$namespace."
    private val keys get() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun ownerId(): String = synchronized(LOCK) { FriendExchange.id(keyPair(false).public) }

    /** Only the most recent invitation can be accepted; a crash cannot consume it without adding its friend. */
    fun createInvitation(): ByteArray = synchronized(LOCK) {
        val invitation = FriendExchange.invite(keyPair(true).public)
        database { db ->
            db.execSQL("INSERT OR REPLACE INTO pending (slot, hash, created) VALUES (1, ?, ?)",
                arrayOf(FriendExchange.digest(invitation), System.currentTimeMillis()))
        }
        invitation
    }

    fun makeReply(invitation: ByteArray, name: String, embedding: FaceEmbedding, walletProof: EthereumDeviceProof? = null): ByteArray = synchronized(LOCK) {
        require(embedding.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION)
        val recipient = FriendExchange.recipient(invitation)
        require(!MessageDigest.isEqual(recipient.encoded, keyPair(true).public.encoded))
        FriendExchange.reply(invitation, keyPair(false), name, embedding, Instant.now(), walletProof)
    }

    fun inspect(reply: ByteArray): PairedFriend = synchronized(LOCK) {
        database { db -> checkedReply(db, reply) }
    }

    /** confirmedCode must be the code the recipient compared with the sender outside the file channel. */
    fun accept(reply: ByteArray, confirmedCode: String, confirmedPreviousWallet: String? = null): PairedFriend = synchronized(LOCK) {
        require(FriendExchange.compareCode(reply) == confirmedCode)
        database { db ->
            db.beginTransaction()
            try {
                val friend = checkedReply(db, reply)
                db.rawQuery("SELECT envelope FROM friends WHERE id = ?", arrayOf(friend.id)).use { old ->
                    if (old.moveToFirst()) {
                        val previous = FriendExchange.open(old.getBlob(0), keyPair(true, create = false))
                        require(previous.walletAddress == null || friend.walletAddress != null) { "Wallet proof required for this friend" }
                        if (previous.walletAddress != null && previous.walletAddress != friend.walletAddress) {
                            require(confirmedPreviousWallet == previous.walletAddress) { "Confirm the wallet change" }
                        }
                    }
                }
                val count = db.rawQuery("SELECT count(*) FROM friends WHERE id <> ?", arrayOf(friend.id)).use {
                    check(it.moveToFirst()); it.getInt(0)
                }
                require(count < MAX_FRIENDS) { "Local friend list is full" }
                db.execSQL("INSERT OR REPLACE INTO friends (id, revision, envelope) VALUES (?, ?, ?)",
                    arrayOf(friend.id, friend.revision, reply))
                db.execSQL("DELETE FROM pending")
                db.setTransactionSuccessful()
                friend
            } finally { db.endTransaction() }
        }
    }.also { notifyLocalChange(it.id) }

    fun friends(): List<PairedFriend> = synchronized(LOCK) {
        database { db ->
            db.rawQuery("SELECT id, revision, envelope FROM friends ORDER BY id", null).use { rows ->
                buildList {
                    while (rows.moveToNext()) {
                        require(size < MAX_FRIENDS)
                        val file = rows.getBlob(2)
                        val received = FriendExchange.open(file, keyPair(true, create = false))
                        val friend = toFriend(received, file)
                        check(friend.id == rows.getString(0) && friend.revision == rows.getString(1))
                        add(friend)
                    }
                }
            }
        }
    }

    fun revisions(): Map<String, String> = synchronized(LOCK) {
        database { db ->
            db.rawQuery("SELECT id, revision FROM friends ORDER BY id", null).use { rows ->
                buildMap { while (rows.moveToNext()) { require(size < MAX_FRIENDS); put(rows.getString(0), rows.getString(1)) } }
            }
        }
    }

    fun remove(id: String) {
        require(id.matches(Regex("[a-f0-9]{64}")))
        val removed = synchronized(LOCK) {
            database { db -> db.delete("friends", "id = ?", arrayOf(id)) > 0 }
        }
        if (removed) notifyLocalChange(id)
    }

    internal fun observeLocalChanges(observer: (String) -> Unit): AutoCloseable {
        check(namespace == "local")
        localObservers.add(observer)
        return AutoCloseable { localObservers.remove(observer) }
    }

    private fun notifyLocalChange(id: String) {
        if (namespace == "local") {
            localEpoch.incrementAndGet()
            localObservers.forEach { it(id) }
        }
    }

    private fun checkedReply(db: SQLiteDatabase, file: ByteArray): PairedFriend {
        require(file.size in 1..FriendExchange.MAX_FILE_BYTES)
        val pending = db.rawQuery("SELECT hash, created FROM pending WHERE slot = 1", null).use { row ->
            require(row.moveToFirst()) { "Create a fresh invitation" }
            require(System.currentTimeMillis() - row.getLong(1) in 0..INVITATION_LIFETIME_MS) { "Invitation expired" }
            row.getBlob(0)
        }
        val received = FriendExchange.open(file, keyPair(true, create = false))
        received.requireFreshWalletProof(Instant.now())
        require(MessageDigest.isEqual(received.invitationDigest, pending)) { "Invitation changed" }
        require(received.id != ownerId())
        return toFriend(received, file)
    }

    private fun toFriend(received: FriendExchange.Received, file: ByteArray): PairedFriend {
        require(received.reference.embedding.modelVersion == OpenCvFaceAnalyzer.MODEL_VERSION)
        val revision = FriendExchange.digest(file).joinToString("") { "%02x".format(it) }
        return PairedFriend(received.id, received.name, received.reference, revision, received.walletAddress)
    }

    private fun <T> database(action: (SQLiteDatabase) -> T): T = SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
        db.rawQuery("PRAGMA secure_delete = ON", null).use { row -> check(row.moveToFirst() && row.getInt(0) == 1) }
        db.execSQL("CREATE TABLE IF NOT EXISTS pending (slot INTEGER PRIMARY KEY, hash BLOB NOT NULL, created INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS friends (id TEXT PRIMARY KEY, revision TEXT NOT NULL, envelope BLOB NOT NULL)")
        action(db)
    }

    private fun keyPair(encrypt: Boolean, create: Boolean = true): KeyPair {
        val alias = aliasPrefix + if (encrypt) "recipient" else "signer"
        val store = keys
        if (store.containsAlias(alias)) {
            return KeyPair(requireNotNull(store.getCertificate(alias)).publicKey, requireNotNull(store.getKey(alias, null) as? PrivateKey))
        }
        check(create) { "Device key unavailable" }
        if (encrypt) {
            val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(3072).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1).build()
            return KeyPairGenerator.getInstance("RSA", "AndroidKeyStore").run { initialize(spec); generateKeyPair() }
        }
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build()
        return KeyPairGenerator.getInstance("EC", "AndroidKeyStore").run { initialize(spec); generateKeyPair() }
    }

    companion object {
        private val LOCK = Any()
        private val localEpoch = java.util.concurrent.atomic.AtomicLong()
        internal val generation get() = localEpoch.get()
        private val localObservers = CopyOnWriteArraySet<(String) -> Unit>()
        private const val MAX_FRIENDS = 128
        private const val INVITATION_LIFETIME_MS = 24L * 60 * 60 * 1000
    }
}
