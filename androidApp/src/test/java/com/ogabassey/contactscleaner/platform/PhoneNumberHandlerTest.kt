package com.ogabassey.contactscleaner.platform

import com.google.i18n.phonenumbers.PhoneNumberUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneNumberHandlerTest {

    private val phoneNumberHandler = PhoneNumberHandler()

    @Test
    fun analyzeFormatIssue_localNumberStartingWithZero_returnsNull() {
        // Local number: 08012345678 (starts with 0)
        // Optimization should return null immediately
        val result = phoneNumberHandler.analyzeFormatIssue("08012345678", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_localNumberStartingWithZeroWithParenthesis_returnsNull() {
        // Local number: (080) 1234 5678 (starts with 0)
        // Optimization should return null immediately
        val result = phoneNumberHandler.analyzeFormatIssue("(080) 1234 5678", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_validMissingPlus_returnsAnalysis() {
        // Valid international number missing plus: 2348012345678 (starts with 2)
        // Should return analysis
        val result = phoneNumberHandler.analyzeFormatIssue("2348012345678", "NG")
        assertNotNull(result)
        assertEquals("+2348012345678", result?.normalizedNumber)
        assertEquals("Nigeria", result?.displayCountry)
    }

    @Test
    fun analyzeFormatIssue_validMissingPlusWithSpaces_returnsAnalysis() {
        // Valid international number missing plus: 234 80 1234 5678 (starts with 2)
        // Should return analysis
        val result = phoneNumberHandler.analyzeFormatIssue("234 80 1234 5678", "NG")
        assertNotNull(result)
        assertEquals("+2348012345678", result?.normalizedNumber)
    }

    @Test
    fun analyzeFormatIssue_alreadyPlus_returnsNull() {
        // Already has plus: +2348012345678
        // Should return null (not an issue)
        val result = phoneNumberHandler.analyzeFormatIssue("+2348012345678", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_shortNumber_returnsNull() {
        // Too short: 123
        // Should return null
        val result = phoneNumberHandler.analyzeFormatIssue("123", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_empty_returnsNull() {
        val result = phoneNumberHandler.analyzeFormatIssue("", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_noDigits_returnsNull() {
        val result = phoneNumberHandler.analyzeFormatIssue("abc", "NG")
        assertNull(result)
    }

    @Test
    fun analyzeFormatIssue_iddPrefix_returnsNull() {
        // IDD prefix: 004477... (starts with 0)
        // Should return null as +0044... is invalid
        val result = phoneNumberHandler.analyzeFormatIssue("00447700900000", "GB")
        assertNull(result)
    }

    @Test
    fun normalizeToE164_unicodeDigitsFallback_normalizesToAsciiDigits() {
        val result = phoneNumberHandler.normalizeToE164("٠٨٠١٢٣٤٥٦٧٨", "ZZ")
        assertEquals("08012345678", result)
    }

    @Test
    fun libphonenumber_isAlphaNumberLongNumericInput_returnsFalseWithoutStackOverflow() {
        val numericInput = "+" + "1".repeat(1_684)

        assertFalse(PhoneNumberUtil.getInstance().isAlphaNumber(numericInput))
    }

    @Test
    fun analyzeFormatIssue_ussdAndExtensions_returnsNull() {
        assertNull(phoneNumberHandler.analyzeFormatIssue("*737#", "NG"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("#31#2348012345678", "NG"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("202-555-0146,102#", "US"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("2348012345678;102", "NG"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("202-555-0146 ext. 102", "US"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("202-555-0146 x102", "US"))
    }

    @Test
    fun analyzeFormatIssue_unicodeMissingPlus_normalizesToAsciiE164() {
        val result = phoneNumberHandler.analyzeFormatIssue("٢٣٤٨٠٣١٢٣٤٥٦٧", "NG")
        assertNotNull(result)
        assertEquals("+2348031234567", result?.normalizedNumber)
        assertEquals("NG", result?.regionCode)
    }

    @Test
    fun analyzeFormatIssue_validLocalNationalNumbers_areNotHijackedByForeignCallingCodes() {
        assertNull(phoneNumberHandler.analyzeFormatIssue("138 2555 0123", "CN"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("96071 23456", "IN"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("220-712-3456", "US"))
        assertNull(phoneNumberHandler.analyzeFormatIssue("392 123 4567", "IT"))

        // Same-country bare international numbers still detect missing '+'
        assertEquals("+8613825550123", phoneNumberHandler.analyzeFormatIssue("86 138 2555 0123", "CN")?.normalizedNumber)
        assertEquals("+919607123456", phoneNumberHandler.analyzeFormatIssue("91 96071 23456", "IN")?.normalizedNumber)
        assertEquals("+12024561111", phoneNumberHandler.analyzeFormatIssue("1-202-456-1111", "US")?.normalizedNumber)
    }

    @Test
    fun getRegionCode_prefersLocalDefaultRegionBeforeForeignFallbackAndTrimsInput() {
        assertEquals("US", phoneNumberHandler.getRegionCode("  +1 202 456 1111  ", "NG"))
        assertEquals("US", phoneNumberHandler.getRegionCode("220-712-3456", "US"))
        assertEquals("CN", phoneNumberHandler.getRegionCode("138 2555 0123", "CN"))
        assertEquals("IN", phoneNumberHandler.getRegionCode("96071 23456", "IN"))
        assertEquals("NG", phoneNumberHandler.getRegionCode("2348031234567", "US"))
    }

    @Test
    fun normalizeAnalyzeAndRegion_handlesBareInternationalOnGermanLocaleAndSharedPlus7WithoutHijacking() {
        // Bare international numbers on trunkPrefix == "0" countries (DE) must not double-prefix +49
        assertEquals("+491701234567", phoneNumberHandler.normalizeToE164("491701234567", "DE"))
        assertEquals("+33612345678", phoneNumberHandler.normalizeToE164("33612345678", "DE"))
        assertEquals("+447400123456", phoneNumberHandler.normalizeToE164("447400123456", "DE"))

        assertEquals("+491701234567", phoneNumberHandler.analyzeFormatIssue("491701234567", "DE")?.normalizedNumber)
        assertEquals("+33612345678", phoneNumberHandler.analyzeFormatIssue("33612345678", "DE")?.normalizedNumber)
        assertEquals("+447400123456", phoneNumberHandler.analyzeFormatIssue("447400123456", "DE")?.normalizedNumber)

        assertEquals("DE", phoneNumberHandler.getRegionCode("491701234567", "DE"))
        assertEquals("FR", phoneNumberHandler.getRegionCode("33612345678", "DE"))
        assertEquals("GB", phoneNumberHandler.getRegionCode("447400123456", "DE"))

        // Shared +7 calling code: RU number dialed with domestic trunk '8' on KZ must not become Taiwan +886
        assertNull(phoneNumberHandler.analyzeFormatIssue("8 (862) 234-56-78", "KZ"))
        assertEquals("+78622345678", phoneNumberHandler.normalizeToE164("8 (862) 234-56-78", "KZ"))
        assertEquals("RU", phoneNumberHandler.getRegionCode("8 (862) 234-56-78", "KZ"))

        // USSD/CLIR codes and post-dial extensions in normalizeToE164
        assertEquals("3108031234567", phoneNumberHandler.normalizeToE164(" #31#08031234567", "NG"))
        assertEquals("+12025550146", phoneNumberHandler.normalizeToE164("+1 (202) 555-0146,102#", "US"))
        assertEquals("+491701234567", phoneNumberHandler.normalizeToE164("0170-1234567-x99", "DE"))
    }
}
