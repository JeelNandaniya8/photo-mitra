package org.jeelunbound.photofriends.auth

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.FirebaseOptions
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.UserProfileChangeRequest
import com.google.android.gms.tasks.Task
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.jeelunbound.photofriends.clearContactDemoChoices
import org.jeelunbound.photofriends.BuildConfig
import org.jeelunbound.photofriends.LocalFaceReferenceActivity
import org.jeelunbound.photofriends.ethereum.EthereumIdentityStore
import org.jeelunbound.photofriends.storage.AccountAvatarStore
import org.jeelunbound.photofriends.storage.EncryptedEnrollmentStore
import org.jeelunbound.photofriends.sharing.NativeShareSnapshots
import org.jeelunbound.photofriends.core.SignupInputs

enum class SignupKind {
    NOT_CONFIGURED, EMAIL_VERIFICATION_SENT, EMAIL_UNVERIFIED, VERIFIED,
    CODE_SENT, CODE_EXPIRED, CODE_INVALID, CANCELLED, FAILED, NETWORK_UNAVAILABLE, RATE_LIMITED, BUSY, SIGNED_OUT,
    PASSWORD_RESET_REQUESTED, PROFILE_SAVED, DELETED, DELETION_REAUTH, DELETION_LOCAL_FAILED, DELETION_UNCONFIRMED, DELETION_PENDING,
}

/** SDK identity state only. A backend must independently verify its ID token and resource ownership. */
class SignupSession(val userId: String, val verified: Boolean, val displayName: String? = null) {
    override fun toString(): String = "SignupSession(redacted)"
}

class SignupOutcome(val kind: SignupKind, val session: SignupSession? = null) {
    override fun toString(): String = "SignupOutcome(kind=$kind, session=redacted)"
}

internal class VerifiedAccountAccess(val userId: String, val generation: Long) {
    override fun toString() = "VerifiedAccountAccess(redacted)"
}

/**
 * Native managed authentication. No custom passwords, tokens, OTPs or provider errors are persisted/logged.
 * Firebase itself owns its standard session persistence. It is excluded from this app's disabled backups.
 * Missing client configuration fails closed without initializing Firebase or performing a request.
 */
class FirebaseSignupGateway private constructor(
    private val application: Context,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val unixSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    internal val localConnectedFriends: Boolean get() = LocalAuth.friendEndpoint != null
    internal val connectedFriends: Boolean get() = localConnectedFriends || approvedMetadata
    private val approvedMetadata get() = liveConfigured && !emulated && BuildConfig.PHOTO_MITRA_CONNECTED_METADATA_ENABLED
    internal val accountDeletionConfigured get() = emulated ||
        (approvedMetadata && BuildConfig.PHOTO_MITRA_CONNECTED_DELETION_ENABLED)
    val emulated: Boolean get() = LocalAuth.enabled
    val configured: Boolean get() = emulated || liveConfigured
    private val liveConfigured: Boolean get() = !BuildConfig.DEBUG && BuildConfig.PHOTO_MITRA_LIVE_AUTH_ENABLED &&
        BuildConfig.PHOTO_MITRA_ENVIRONMENT in setOf("staging", "production") && listOf(
        BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID,
        BuildConfig.PHOTO_MITRA_FIREBASE_APPLICATION_ID,
        BuildConfig.PHOTO_MITRA_FIREBASE_API_KEY,
    ).all { it.isNotBlank() }
    val phoneConfigured: Boolean get() = emulated || liveConfigured && BuildConfig.PHOTO_MITRA_PHONE_AUTH_ENABLED

    private val auth: FirebaseAuth? by lazy {
        if (!configured) null else {
            val options = if (emulated) LocalAuth.options() else FirebaseOptions.Builder()
                .setProjectId(BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID)
                .setApplicationId(BuildConfig.PHOTO_MITRA_FIREBASE_APPLICATION_ID)
                .setApiKey(BuildConfig.PHOTO_MITRA_FIREBASE_API_KEY)
                .build()
            val appName = if (emulated) LOCAL_APP_NAME else APP_NAME
            synchronized(FirebaseSignupGateway::class.java) {
                val existing = FirebaseApp.getApps(application).firstOrNull { it.name == appName }
                val app = existing ?: FirebaseApp.initializeApp(application, options, appName)
                app.setDataCollectionDefaultEnabled(false)
                if (approvedMetadata) {
                    check(app.options == options)
                    ApprovedFriendAccess.install(app)
                }
                FirebaseAuth.getInstance(app).also { if (emulated && existing == null) LocalAuth.connect(it) }
            }
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val gate = Any()
    private var busy = false
    private var deleting = false
    private val deletionWorker = lazy { Executors.newSingleThreadExecutor() }
    private var authEpoch = 0L
    private var phoneEpoch = 0L
    private var verificationId: String? = null
    private var codeReceivedAt = 0L
    private var lastPhoneRequestAt = -1L

    /** Cached SDK state. refreshSession performs the server reload before reporting a newly verified email. */
    fun currentSession(): SignupSession? = try { session(auth?.currentUser) } catch (_: Exception) { null }
    /** Invalidate offline-only work even if sign-in and sign-out both happened while suspended. */
    internal fun offlineGeneration(): Long? = synchronized(gate) {
        try {
            val client = auth
            if (!deleting && (!configured || client != null) && client?.currentUser == null) authEpoch else null
        }
        catch (_: Exception) { null }
    }
    internal fun verifiedAccess(expectedUserId: String? = null): VerifiedAccountAccess? = synchronized(gate) {
        currentSession()?.takeIf { !deleting && it.verified && (expectedUserId == null || expectedUserId == it.userId) }
            ?.let { VerifiedAccountAccess(it.userId, authEpoch) }
    }

    internal fun <T> withVerifiedAccount(access: VerifiedAccountAccess, operation: () -> T): T? = synchronized(gate) {
        if (access.generation != authEpoch || verifiedAccess(access.userId) == null) null else operation()
    }

    internal fun isVerifiedAccount(access: VerifiedAccountAccess): Boolean =
        withVerifiedAccount(access) { true } == true

    internal fun getFriendToken(access: VerifiedAccountAccess, callback: (String?) -> Unit) {
        if (!localConnectedFriends) { callback(null); return }
        getVerifiedToken(access, callback)
    }

    internal fun getApprovedFriendToken(access: VerifiedAccountAccess, callback: (String?) -> Unit) {
        if (!approvedMetadata) { callback(null); return }
        getVerifiedToken(access, callback, BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID)
    }

    internal fun getFriendEndpoint(access: VerifiedAccountAccess, callback: (FriendEndpoint?) -> Unit) {
        if (localConnectedFriends) {
            getFriendToken(access) { callback(it?.let(::LocalFriendEndpoint)) }
        } else if (approvedMetadata) {
            val session = ApprovedFriendAccess.session(this, access, ::getAppCheckToken)
            if (session == null) callback(null) else session.endpoint(callback)
        } else callback(null)
    }

    private fun getAppCheckToken(callback: (String?) -> Unit) {
        val app = runCatching { FirebaseApp.getInstance(APP_NAME) }.getOrNull()
        if (!approvedMetadata || app == null) { callback(null); return }
        try { ApprovedFriendAccess.token(app, application.mainExecutor, callback) }
        catch (_: Exception) { callback(null) }
    }

    private fun getVerifiedToken(access: VerifiedAccountAccess, callback: (String?) -> Unit, audience: String? = null) {
        val user = withVerifiedAccount(access) { auth?.currentUser }
        if (user == null) { callback(null); return }
        user.getIdToken(false).addOnCompleteListener(application.mainExecutor) { result ->
            val token = if (result.isSuccessful && isVerifiedAccount(access)) result.result else null
            callback(token?.takeIf { audience == null || it.claims["aud"] == audience }?.token)
        }
    }

    internal fun watchSession(onChange: () -> Unit): AutoCloseable {
        val client = runCatching { auth }.getOrNull() ?: return AutoCloseable { }
        val listener = FirebaseAuth.AuthStateListener { onChange() }
        client.addAuthStateListener(listener)
        return AutoCloseable { client.removeAuthStateListener(listener) }
    }

    val phoneCodeAvailable: Boolean get() = synchronized(gate) {
        val available = verificationId != null && elapsedRealtime() - codeReceivedAt in 0..CODE_LIFETIME_MS
        if (!available && verificationId != null) clearPhone()
        available
    }
    val phoneResendWaitSeconds: Int get() = synchronized(gate) {
        if (lastPhoneRequestAt < 0) 0 else {
            val remaining = PHONE_RESEND_COOLDOWN_MS - (elapsedRealtime() - lastPhoneRequestAt)
            ((remaining.coerceAtLeast(0) + 999) / 1000).toInt()
        }
    }

    /** A mode change/back action may abandon auto-verification without sending another SMS. */
    fun cancelPhoneVerification() = synchronized(gate) { clearPhone() }

    fun createEmail(activity: Activity, name: String, email: String, password: String, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        if (!validEmail(email) || password.length !in 12..128 || name.isBlank() || name.length > 100 || name.any(Char::isISOControl)) {
            deliver(callback, SignupOutcome(SignupKind.FAILED)); return
        }
        val epoch = begin(callback, signedOutOnly = true) ?: return
        try {
            client.createUserWithEmailAndPassword(email.trim(), password).addOnCompleteListener(application.mainExecutor) { result ->
                if (!result.isSuccessful) { finish(epoch, callback, failure(result.exception)); return@addOnCompleteListener }
                val user = result.result.user
                if (user == null) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)); return@addOnCompleteListener }
                // Finish the name write before verification so the first profile has a consistent name.
                user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName(name.trim()).build())
                    .addOnCompleteListener(application.mainExecutor) {
                        if (!stillCurrent(epoch)) {
                            finish(epoch, callback, SignupOutcome(SignupKind.CANCELLED))
                        } else {
                            user.sendEmailVerification().addOnCompleteListener(application.mainExecutor) { sent ->
                                finish(epoch, callback, SignupOutcome(
                                    if (sent.isSuccessful) SignupKind.EMAIL_VERIFICATION_SENT else SignupKind.EMAIL_UNVERIFIED,
                                    session(client.currentUser),
                                ))
                            }
                        }
                    }
            }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    fun signInEmail(activity: Activity, email: String, password: String, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        if (!validEmail(email) || password.length !in 1..4096) { deliver(callback, SignupOutcome(SignupKind.FAILED)); return }
        val epoch = begin(callback, signedOutOnly = true) ?: return
        try { completeAuth(client.signInWithEmailAndPassword(email.trim(), password), epoch, callback) }
        catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    fun resendEmailVerification(activity: Activity, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        val user = client.currentUser
        if (user == null || user.isAnonymous) { deliver(callback, SignupOutcome(SignupKind.FAILED)); return }
        if (user.isEmailVerified) { deliver(callback, SignupOutcome(SignupKind.VERIFIED, session(user))); return }
        val epoch = begin(callback) ?: return
        try {
            user.sendEmailVerification().addOnCompleteListener(application.mainExecutor) { sent ->
                finish(epoch, callback, SignupOutcome(
                    if (sent.isSuccessful) SignupKind.EMAIL_VERIFICATION_SENT else SignupKind.EMAIL_UNVERIFIED,
                    session(client.currentUser),
                ))
            }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    fun refreshSession(activity: Activity, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        val user = client.currentUser
        if (user == null || user.isAnonymous) { deliver(callback, SignupOutcome(SignupKind.SIGNED_OUT)); return }
        val epoch = begin(callback, invalidatePhone = false) ?: return
        try {
            user.reload().addOnCompleteListener(application.mainExecutor) { reloaded ->
                if (!reloaded.isSuccessful) finish(epoch, callback, failure(reloaded.exception))
                else {
                    val current = session(client.currentUser)
                    finish(epoch, callback, SignupOutcome(
                        if (current?.verified == true) SignupKind.VERIFIED else SignupKind.EMAIL_UNVERIFIED, current,
                    ))
                }
            }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    /** This method can send a billable SMS only after deployment explicitly enables phone authentication. */
    fun requestPhoneCode(activity: Activity, e164: String, callback: (SignupOutcome) -> Unit) {
        if (!phoneConfigured) { deliver(callback, SignupOutcome(SignupKind.NOT_CONFIGURED)); return }
        val client = client(callback) ?: return
        if (!Regex("\\+[1-9][0-9]{7,14}").matches(e164) || emulated && !e164.matches(Regex("\\+120255501[0-9]{2}"))) {
            deliver(callback, SignupOutcome(SignupKind.FAILED)); return
        }
        val attempt = synchronized(gate) {
            if (busy) { deliver(callback, SignupOutcome(SignupKind.BUSY)); return }
            if (client.currentUser != null) { deliver(callback, SignupOutcome(SignupKind.CANCELLED)); return }
            if (phoneResendWaitSeconds > 0) { deliver(callback, SignupOutcome(SignupKind.RATE_LIMITED)); return }
            lastPhoneRequestAt = elapsedRealtime()
            clearPhone(); phoneEpoch
        }
        try {
            val options = PhoneAuthOptions.newBuilder(client).setPhoneNumber(e164).setTimeout(60L, TimeUnit.SECONDS)
                .setActivity(activity).setCallbacks(object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
                    override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) {
                        synchronized(gate) {
                            if (phoneEpoch != attempt) return
                            verificationId = id; codeReceivedAt = elapsedRealtime()
                        }
                        main.post {
                            if (synchronized(gate) { phoneEpoch == attempt }) callback(SignupOutcome(SignupKind.CODE_SENT))
                        }
                    }
                    override fun onVerificationCompleted(credential: PhoneAuthCredential) {
                        val epoch = synchronized(gate) {
                            if (phoneEpoch != attempt) return
                            val accepted = begin(callback, signedOutOnly = true) ?: return
                            accepted
                        }
                        try { completeAuth(client.signInWithCredential(credential), epoch, callback) }
                        catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
                    }
                    override fun onVerificationFailed(error: FirebaseException) {
                        synchronized(gate) { if (phoneEpoch != attempt) return; clearPhone() }
                        deliver(callback, failure(error))
                    }
                }).build()
            PhoneAuthProvider.verifyPhoneNumber(options)
        } catch (_: Exception) {
            synchronized(gate) { if (phoneEpoch == attempt) clearPhone() }
            deliver(callback, SignupOutcome(SignupKind.FAILED))
        }
    }

    fun confirmPhoneCode(activity: Activity, code: String, callback: (SignupOutcome) -> Unit) {
        if (!phoneConfigured) { deliver(callback, SignupOutcome(SignupKind.NOT_CONFIGURED)); return }
        val client = client(callback) ?: return
        if (!Regex("[0-9]{6}").matches(code)) { deliver(callback, SignupOutcome(SignupKind.FAILED)); return }
        val (id, epoch) = synchronized(gate) {
            if (!phoneCodeAvailable) { deliver(callback, SignupOutcome(SignupKind.CODE_EXPIRED)); return }
            val accepted = begin(callback, invalidatePhone = false, signedOutOnly = true) ?: return
            phoneEpoch++ // Ignore late auto-verification; keep the challenge for a typo retry.
            requireNotNull(verificationId) to accepted
        }
        try { completeAuth(client.signInWithCredential(PhoneAuthProvider.getCredential(id, code)), epoch, callback) }
        catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    fun resetEmailPassword(email: String, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        val address = runCatching { SignupInputs.email(email) }.getOrNull()?.takeIf(::validEmail)
        if (address == null) { deliver(callback, SignupOutcome(SignupKind.FAILED)); return }
        val epoch = begin(callback) ?: return
        try {
            client.sendPasswordResetEmail(address).addOnCompleteListener(application.mainExecutor) { result ->
                val outcome = if (result.isSuccessful || result.exception is FirebaseAuthInvalidUserException) {
                    SignupOutcome(SignupKind.PASSWORD_RESET_REQUESTED)
                } else failure(result.exception)
                finish(epoch, callback, outcome)
            }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    internal fun updateName(access: VerifiedAccountAccess, name: String, callback: (SignupOutcome) -> Unit) {
        val client = client(callback) ?: return
        val clean = runCatching { SignupInputs.name(name) }.getOrNull()
        if (clean == null) { deliver(callback, SignupOutcome(SignupKind.FAILED)); return }
        val epoch = begin(callback) ?: return
        try {
            val user = withVerifiedAccount(access) { client.currentUser }
            if (user == null) { finish(epoch, callback, SignupOutcome(SignupKind.CANCELLED)); return }
            user.updateProfile(UserProfileChangeRequest.Builder().setDisplayName(clean).build())
                .addOnCompleteListener(application.mainExecutor) { result ->
                    finish(epoch, callback, if (result.isSuccessful) {
                        SignupOutcome(SignupKind.PROFILE_SAVED, currentSession())
                    } else failure(result.exception))
                }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    /** Reauthenticate and clean this device before requesting coordinated account deletion. */
    internal fun deleteLocalAccount(access: VerifiedAccountAccess, callback: (SignupOutcome) -> Unit) {
        if (!accountDeletionConfigured) { deliver(callback, SignupOutcome(SignupKind.NOT_CONFIGURED)); return }
        val client = client(callback) ?: return
        val operation = synchronized(gate) {
            val user = withVerifiedAccount(access) { client.currentUser }
            if (user == null) { deliver(callback, SignupOutcome(SignupKind.CANCELLED)); return }
            val epoch = begin(callback) ?: return
            deleting = true
            user to epoch
        }
        val (user, epoch) = operation
        try {
            user.getIdToken(true).addOnCompleteListener(application.mainExecutor) { token ->
                if (!token.isSuccessful) {
                    finish(epoch, callback, failure(token.exception))
                    return@addOnCompleteListener
                }
                val authTime = token.result.authTimestamp
                if (authTime <= 0 || unixSeconds() - authTime !in 0..RECENT_AUTH_SECONDS) {
                    finish(epoch, callback, SignupOutcome(SignupKind.DELETION_REAUTH))
                    return@addOnCompleteListener
                }
                if (approvedMetadata) {
                    val idToken = token.result.token?.takeIf {
                        token.result.claims["aud"] == BuildConfig.PHOTO_MITRA_FIREBASE_PROJECT_ID
                    }
                    if (idToken == null) finish(epoch, callback, SignupOutcome(SignupKind.FAILED))
                    else deleteApproved(user.uid, idToken, client, epoch, callback)
                    return@addOnCompleteListener
                }
                if (localConnectedFriends) {
                    val idToken = token.result.token
                    if (idToken == null) finish(epoch, callback, SignupOutcome(SignupKind.FAILED))
                    else deleteConnected(user.uid, idToken, client, epoch, callback)
                    return@addOnCompleteListener
                }
                deletionWorker.value.execute {
                    val cleaned = clearAccountMedia(user.uid)
                    main.post {
                        if (!cleaned) {
                            finish(epoch, callback, SignupOutcome(SignupKind.DELETION_LOCAL_FAILED))
                        } else {
                            try {
                                user.delete().addOnCompleteListener(application.mainExecutor) { result ->
                                    val kind = if (result.isSuccessful) SignupKind.DELETED else SignupKind.DELETION_UNCONFIRMED
                                    finish(epoch, callback, SignupOutcome(kind))
                                }
                            } catch (_: Exception) {
                                finish(epoch, callback, SignupOutcome(SignupKind.DELETION_UNCONFIRMED))
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) { finish(epoch, callback, SignupOutcome(SignupKind.FAILED)) }
    }

    private fun clearAccountMedia(uid: String): Boolean = runCatching {
        NativeShareSnapshots.sweepLater(application, uid)
        EncryptedEnrollmentStore(application).delete(LocalFaceReferenceActivity.accountOwner(uid))
        AccountAvatarStore(application).replace(uid, null)
        EthereumIdentityStore.clearAccount(application, uid)
        if (localConnectedFriends) {
            RelayJobs.endSession(application)
            check(clearContactDemoChoices(application, uid))
            ReferenceKeyVault(application, uid, 1).clear()
            ConnectedDeviceKeys.clear(uid)
        }
    }.isSuccess

    private fun deleteApproved(
        uid: String,
        idToken: String,
        client: FirebaseAuth,
        epoch: Long,
        callback: (SignupOutcome) -> Unit,
    ) {
        fun current(): Boolean = synchronized(gate) {
            deleting && epoch == authEpoch && client.currentUser?.uid == uid
        }
        getAppCheckToken { check ->
            val endpoint = check?.let { ApprovedFriendAccess.deletionEndpoint(idToken, it, ::current) }
            if (endpoint == null || !current()) {
                finish(epoch, callback, SignupOutcome(SignupKind.FAILED))
                return@getAppCheckToken
            }
            deletionWorker.value.execute {
                val outcome = try {
                    if (!current()) SignupKind.CANCELLED
                    else if (!clearAccountMedia(uid)) SignupKind.DELETION_LOCAL_FAILED
                    else if (endpoint.call("deleteBegin").getString("phase") == "complete") SignupKind.DELETED
                    else SignupKind.DELETION_PENDING
                } catch (_: Exception) { SignupKind.DELETION_UNCONFIRMED }
                main.post {
                    if (current() && outcome in setOf(SignupKind.DELETED, SignupKind.DELETION_PENDING)) client.signOut()
                    finish(epoch, callback, SignupOutcome(outcome))
                }
            }
        }
    }

    private fun deleteConnected(
        uid: String,
        idToken: String,
        client: FirebaseAuth,
        epoch: Long,
        callback: (SignupOutcome) -> Unit,
    ) {
        deletionWorker.value.execute {
            var remoteStarted = false
            val outcome = try {
                if (!clearAccountMedia(uid)) SignupKind.DELETION_LOCAL_FAILED
                else {
                    val endpoint = LocalFriendEndpoint(idToken)
                    endpoint.call("deleteBegin")
                    remoteStarted = true
                    var complete = false
                    repeat(4) {
                        if (!complete) complete = endpoint.call("deleteStep").getString("phase") == "complete"
                    }
                    if (complete) SignupKind.DELETED else SignupKind.DELETION_PENDING
                }
            } catch (_: Exception) {
                if (remoteStarted) SignupKind.DELETION_PENDING else SignupKind.DELETION_UNCONFIRMED
            }
            main.post {
                if (outcome == SignupKind.DELETED) client.signOut()
                finish(epoch, callback, SignupOutcome(outcome))
            }
        }
    }

    fun signOut(activity: Activity, callback: (SignupOutcome) -> Unit) {
        try {
            synchronized(gate) {
                if (deleting) { deliver(callback, SignupOutcome(SignupKind.BUSY)); return }
                auth?.currentUser?.uid?.let { NativeShareSnapshots.sweepLater(application, it) }
                RelayJobs.endSession(application)
                authEpoch++; clearPhone(); auth?.signOut()
            }
            deliver(callback, SignupOutcome(SignupKind.SIGNED_OUT))
        } catch (_: Exception) { deliver(callback, SignupOutcome(SignupKind.FAILED)) }
    }

    private fun client(callback: (SignupOutcome) -> Unit): FirebaseAuth? {
        if (!configured) { deliver(callback, SignupOutcome(SignupKind.NOT_CONFIGURED)); return null }
        return try { requireNotNull(auth) } catch (_: Exception) { deliver(callback, SignupOutcome(SignupKind.FAILED)); null }
    }
    private fun begin(
        callback: (SignupOutcome) -> Unit,
        invalidatePhone: Boolean = true,
        signedOutOnly: Boolean = false,
    ): Long? = synchronized(gate) {
        if (busy) { deliver(callback, SignupOutcome(SignupKind.BUSY)); return@synchronized null }
        if (signedOutOnly && auth?.currentUser != null) {
            deliver(callback, SignupOutcome(SignupKind.CANCELLED)); return@synchronized null
        }
        busy = true
        if (invalidatePhone) clearPhone()
        authEpoch
    }
    private fun stillCurrent(epoch: Long) = synchronized(gate) { epoch == authEpoch }
    private fun finish(epoch: Long, callback: (SignupOutcome) -> Unit, outcome: SignupOutcome) {
        val (result, completedEpoch) = synchronized(gate) {
            val cancelled = epoch != authEpoch
            // New authentication stays blocked until the older task completes, so late sign-in
            // cannot overwrite a later session or restore the session after sign-out.
            var cleanupFailed = false
            try { if (cancelled) auth?.signOut() }
            catch (_: Exception) { cleanupFailed = true }
            finally { busy = false; deleting = false }
            if (outcome.kind == SignupKind.DELETED) authEpoch++
            if (outcome.kind in setOf(SignupKind.VERIFIED, SignupKind.CODE_EXPIRED)) clearPhone()
            val finalOutcome = when {
                cleanupFailed -> SignupOutcome(SignupKind.FAILED)
                cancelled -> SignupOutcome(SignupKind.CANCELLED)
                else -> outcome
            }
            finalOutcome to authEpoch
        }
        main.post {
            callback(if (stillCurrent(completedEpoch)) result else SignupOutcome(SignupKind.CANCELLED))
        }
    }
    private fun clearPhone() { phoneEpoch++; verificationId = null; codeReceivedAt = 0 }
    private fun completeAuth(task: Task<AuthResult>, epoch: Long, callback: (SignupOutcome) -> Unit) {
        task.addOnCompleteListener(application.mainExecutor) { result ->
            if (!result.isSuccessful) finish(epoch, callback, failure(result.exception))
            else {
                val current = session(auth?.currentUser)
                finish(epoch, callback, SignupOutcome(if (current?.verified == true) SignupKind.VERIFIED else SignupKind.EMAIL_UNVERIFIED, current))
            }
        }
    }
    private fun failure(error: Exception?) = SignupOutcome(
        when (error) {
            is FirebaseTooManyRequestsException -> SignupKind.RATE_LIMITED
            is FirebaseNetworkException -> SignupKind.NETWORK_UNAVAILABLE
            is FirebaseAuthException -> when (error.errorCode) {
                "ERROR_INVALID_VERIFICATION_CODE" -> SignupKind.CODE_INVALID
                "ERROR_SESSION_EXPIRED", "ERROR_INVALID_VERIFICATION_ID" -> SignupKind.CODE_EXPIRED
                else -> SignupKind.FAILED
            }
            else -> SignupKind.FAILED
        },
        currentSession(),
    )
    private fun session(user: FirebaseUser?): SignupSession? {
        if (user == null || user.isAnonymous) return null
        val verifiedPhone = !user.phoneNumber.isNullOrBlank() && user.providerData.any { it.providerId == "phone" }
        return SignupSession(user.uid, user.isEmailVerified || verifiedPhone, user.displayName)
    }
    private fun validEmail(email: String) =
        email.trim().length in 3..254 && email.trim().none { it.isWhitespace() || it.isISOControl() } &&
            email.count { it == '@' } == 1 && (!emulated || email.trim().endsWith(".invalid", ignoreCase = true))
    private fun deliver(callback: (SignupOutcome) -> Unit, outcome: SignupOutcome) {
        main.post { callback(outcome) }
    }

    companion object {
        private const val RECENT_AUTH_SECONDS = 300L
        private const val LOCAL_APP_NAME = "photo-mitra-auth-local"
        private const val APP_NAME = "photo-mitra-auth"
        private const val CODE_LIFETIME_MS = 5L * 60 * 1000
        private const val PHONE_RESEND_COOLDOWN_MS = 60_000L
        private var shared: FirebaseSignupGateway? = null
        internal fun withEmulatorClocks(
            context: Context,
            elapsedRealtime: () -> Long,
            unixSeconds: () -> Long,
        ): FirebaseSignupGateway {
            check(LocalAuth.enabled)
            return FirebaseSignupGateway(context.applicationContext, elapsedRealtime, unixSeconds)
        }
        @Synchronized fun get(context: Context): FirebaseSignupGateway = shared
            ?: FirebaseSignupGateway(context.applicationContext).also { shared = it }
    }
}
