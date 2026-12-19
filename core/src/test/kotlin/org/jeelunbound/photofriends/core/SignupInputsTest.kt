package org.jeelunbound.photofriends.core

import org.junit.Assert.*
import org.junit.Test

class SignupInputsTest {
    @Test fun emailPreservesLocalPartAndPlusAddressing() {
        assertEquals("Jeel+photos@example.com", SignupInputs.email(" Jeel+photos@EXAMPLE.COM "))
    }
    @Test fun malformedOrOversizedEmailsAreRejected() {
        for (value in listOf("a@@example.com", ".a@example.com", "a..b@example.com", "a@-example.com", "a@example..com", "a\n@example.com", "a".repeat(65) + "@example.com"))
            assertThrows(IllegalArgumentException::class.java) { SignupInputs.email(value) }
    }
    @Test fun internationalPhoneFormattingHasOneCanonicalValue() {
        assertEquals("+16505550123", SignupInputs.phone("+1 (650) 555-0123"))
    }
    @Test fun countryCodeAndE164BoundsAreRequired() {
        for (value in listOf("9876543210", "+01234567", "+1" + "2".repeat(15), "+1ABC5550123", "+1\n6505550123"))
            assertThrows(IllegalArgumentException::class.java) { SignupInputs.phone(value) }
    }
    @Test fun passwordIsNeverSilentlyTrimmed() {
        assertEquals("  private phrase  ", SignupInputs.password("  private phrase  "))
        for (value in listOf("short", " ".repeat(12), "a".repeat(129), "long-password\n"))
            assertThrows(IllegalArgumentException::class.java) { SignupInputs.password(value) }
    }
    @Test fun codeRejectsUnicodeDigitsAndAdditionalCharacters() {
        assertEquals("123456", SignupInputs.code("123456"))
        for (value in listOf("12345", "1234567", "１２３４５６", "123 456", "123456\n"))
            assertThrows(IllegalArgumentException::class.java) { SignupInputs.code(value) }
    }
    @Test fun namesKeepTheirLanguageAndRejectControlCharacters() {
        assertEquals("જીલ", SignupInputs.name(" જીલ "))
        for (value in listOf("", "a".repeat(81), "name\nname", "\uD800"))
            assertThrows(IllegalArgumentException::class.java) { SignupInputs.name(value) }
    }
}
