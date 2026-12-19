package org.jeelunbound.photofriends.auth

import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import org.jeelunbound.photofriends.BuildConfig

internal object LocalAuth {
    val enabled = BuildConfig.PHOTO_MITRA_AUTH_EMULATOR

    val friendEndpoint: String? = if (enabled && BuildConfig.PHOTO_MITRA_FRIEND_EMULATOR)
        "http://127.0.0.1:5001/demo-photo-mitra-auth/us-central1/friendNetwork" else null

    fun options(): FirebaseOptions = FirebaseOptions.Builder()
        .setProjectId("demo-photo-mitra-auth")
        .setApplicationId("1:1234567890:android:0123456789abcdef")
        .setApiKey("synthetic-local-api-key")
        .build()

    fun connect(auth: FirebaseAuth) = auth.useEmulator("127.0.0.1", 9099)
}
