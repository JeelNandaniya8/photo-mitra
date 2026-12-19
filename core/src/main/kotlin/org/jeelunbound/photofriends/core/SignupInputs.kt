package org.jeelunbound.photofriends.core

import java.util.Locale

/** Syntax only. Provider verification, never this validation, establishes account control. */
object SignupInputs {
    fun name(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl)) { "Enter your name (up to 80 characters)." }
        require(it.toByteArray(Charsets.UTF_8).toString(Charsets.UTF_8) == it) { "Enter a valid name." }
    }
    fun email(value: String): String {
        val clean = value.trim()
        require(clean.length <= 254 && clean.count { it == '@' } == 1) { "Enter a valid email address." }
        val (local, domain) = clean.split('@')
        require(local.length in 1..64 && !local.startsWith('.') && !local.endsWith('.') && !local.contains("..") &&
            Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+").matches(local) &&
            domain.length in 3..253 && domain.split('.').size >= 2 && domain.split('.').all {
                it.length in 1..63 && Regex("[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?").matches(it)
            }) { "Enter a valid email address." }
        return local + "@" + domain.lowercase(Locale.ROOT)
    }
    fun password(value: String): String = value.also {
        require(it.length in 12..128 && !it.all(Char::isWhitespace) && it.none(Char::isISOControl)) {
            "Use a password with 12–128 characters."
        }
    }
    fun phone(value: String): String {
        require(value.length <= 40 && value.all { it in '0'..'9' || it in "+ -()" }) { "Include your country code, for example +91." }
        return value.filterNot { it in " -()" }.also {
            require(Regex("\\+[1-9][0-9]{5,14}").matches(it)) { "Include your country code, for example +91." }
        }
    }
    fun code(value: String): String = value.also {
        require(Regex("[0-9]{6}").matches(it)) { "Enter the six-digit code." }
    }
}
