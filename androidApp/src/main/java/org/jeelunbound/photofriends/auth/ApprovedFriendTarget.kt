package org.jeelunbound.photofriends.auth

import java.net.URL

internal object ApprovedFriendTarget {
    fun url(project: String, environment: String): URL? {
        if (environment !in setOf("staging", "production") || project.startsWith("demo-") ||
            !Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]").matches(project)) return null
        return URL("https://us-central1-$project.cloudfunctions.net/friendNetworkHttps")
    }

    fun allows(operation: String) = operation in setOf("profileSave", "find", "list", "change", "deleteBegin")

    fun token(value: String) = value.length in 1..8192 && Regex("[A-Za-z0-9_.-]+").matches(value)
}
