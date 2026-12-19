package org.jeelunbound.photofriends.auth

import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth

internal object LocalAuth {
    val enabled = false
    val friendEndpoint: String? = null

    fun options(): FirebaseOptions = error("Local authentication is unavailable")
    fun connect(auth: FirebaseAuth): Unit = error("Local authentication is unavailable")
}
