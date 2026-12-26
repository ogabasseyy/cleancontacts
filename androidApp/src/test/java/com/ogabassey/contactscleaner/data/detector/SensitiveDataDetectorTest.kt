package com.ogabassey.contactscleaner.data.detector

import com.ogabassey.contactscleaner.domain.model.SensitiveType
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4

@RunWith(JUnit4::class)
class SensitiveDataDetectorTest {

    private lateinit var detector: SensitiveDataDetector

    @Before
    fun setup() {
        // Use the actual Android PhoneNumberHandler implementation
        detector = SensitiveDataDetector(PhoneNumberHandler())
    }

    @Test
    fun `detects USA SSN correctly`() {
        val ssn = "123-45-6789"
        val match = detector.analyze(ssn)

        assertNotNull(match)
        assertEquals(SensitiveType.USA_SSN, match?.type)
    }

    @Test
    fun `detects Nigeria NIN or BVN when not a phone number`() {
        // 11 digits, but random start (e.g., 999...) which is invalid for NG Phone (080/090/etc)
        val dummyNin = "99912345678"
        val match = detector.analyze(dummyNin, "NG")

        // Should be flagged because it's 11 digits but starts with 999 (invalid phone prefix)
        assertNotNull("Should detect as sensitive data", match)
        assertEquals(SensitiveType.NIGERIA_NIN_BVN, match?.type)
    }

    @Test
    fun `ignores valid Nigeria phone numbers (False Positive Check)`() {
        // Valid NG Phone: 080 1234 5678
        val validPhone = "08012345678"
        val match = detector.analyze(validPhone, "NG")

        // Should returned null because it IS a phone number, so we want to process it as a contact
        assertNull("Valid phone number should NOT be flagged as sensitive PII", match)
    }

    @Test
    fun `detects UK National Insurance Number`() {
        val nino = "Pb123456C"
        val match = detector.analyze(nino)

        assertNotNull(match)
        assertEquals(SensitiveType.UK_NINO, match?.type)
    }

    @Test
    fun `ignores formatted phone numbers with parentheses`() {
        val formatted = "(555) 123-4567"
        val match = detector.analyze(formatted, "US")
        assertNull("Formatted phone with parens should not be flagged", match)
    }

    @Test
    fun `ignores dot-formatted phone numbers`() {
        val dotFormatted = "555.123.4567"
        val match = detector.analyze(dotFormatted, "US")
        assertNull("Dot-formatted phone should not be flagged", match)
    }

    @Test
    fun `still detects SSN despite optimization`() {
        // SSN uses only digits + hyphens (otherCount == 0), must not be filtered
        val ssn = "123-45-6789"
        val match = detector.analyze(ssn)
        assertNotNull("SSN must still be detected", match)
        assertEquals(SensitiveType.USA_SSN, match?.type)
    }

    @Test
    fun `still detects NINO despite optimization`() {
        // NINO uses only letters + digits (otherCount == 0), must not be filtered
        val nino = "AB123456C"
        val match = detector.analyze(nino)
        assertNotNull("NINO must still be detected", match)
        assertEquals(SensitiveType.UK_NINO, match?.type)
    }

    @Test
    fun `ignores input exceeding max length`() {
        // Create a string longer than 100 characters
        val longString = "A".repeat(101)
        val match = detector.analyze(longString)

        assertNull("Should ignore input exceeding max length", match)
    }

    @Test
    fun `processes input at exactly max length`() {
        // 100 characters: 88 chars + 1 space (word boundary) + 11 char SSN pattern
        // Use "X" padding with a space before SSN to ensure \b word boundary matches correctly
        // trim() won't affect this since padding is on the left, SSN on the right
        val paddedSSN = "X".repeat(88) + " 123-45-6789"
        val match = detector.analyze(paddedSSN)

        assertNotNull("Should process input at exactly max length", match)
        assertEquals(SensitiveType.USA_SSN, match?.type)
    }

    @Test
    fun `returns null for empty string`() {
        assertNull(detector.analyze(""))
    }

    @Test
    fun `returns null for whitespace-only string`() {
        assertNull(detector.analyze("   "))
    }

    @Test
    fun `ignores academic and work email addresses resembling NINO, passport, or SSN`() {
        assertNull(detector.analyze("ab123456@ucl.ac.uk", "GB"))
        assertNull(detector.analyze("ab123456c@ucl.ac.uk", "GB"))
        assertNull(detector.analyze("A1234567@nyu.edu", "US"))
        assertNull(detector.analyze("Contact A1234567@nyu.edu", "US"))
        assertNull(detector.analyze("123-45-6789@example.com", "US"))
    }

    @Test
    fun `enforces UK NINO mandatory suffix letter and HMRC disallowed prefixes`() {
        assertNull(detector.analyze("AB123456", "GB"))
        assertNull(detector.analyze("GB123456A", "GB"))
        assertNull(detector.analyze("BG123456B", "GB"))
        assertNull(detector.analyze("NK123456C", "GB"))
        assertNull(detector.analyze("TN123456D", "GB"))
        assertNull(detector.analyze("ZZ123456A", "GB"))
        assertEquals(SensitiveType.UK_NINO, detector.analyze("AB 12 34 56 C", "GB")?.type)
    }

    @Test
    fun `does not flag valid 9-digit European phone numbers as USA SSNs`() {
        assertNull(detector.analyze("501-23-4567", "PL"))
        assertNull(detector.analyze("612-34-5678", "ES"))
        // Explicitly labeled SSN is still caught even on non-US locale
        assertEquals(SensitiveType.USA_SSN, detector.analyze("SSN 501-23-4567", "PL")?.type)
    }

    @Test
    fun `enforces card IIN length rules and excludes bare international phone numbers from credit cards`() {
        assertNull(detector.analyze("234 803 123 4561", "US"))
        assertNull(detector.analyze("49 151 2345 6786", "DE"))
        assertNull(detector.analyze("49 151 2345 6786", "US"))
        assertEquals(SensitiveType.CREDIT_CARD, detector.analyze("4532 0151 1283 0366", "US")?.type)
        assertEquals(SensitiveType.CREDIT_CARD, detector.analyze("3782 822463 10005", "US")?.type)
    }

    @Test
    fun `excludes West African bare international numbers and hyphenated phones from BVN outside NG`() {
        assertNull(detector.analyze("22 98765-4321", "BR"))
        assertNull(detector.analyze("22 98765-4321", "US"))
        assertNull(detector.analyze("223 70 12 34 56", "US"))
        assertNull(detector.analyze("229 97 12 34 56", "US"))
        // Unhyphenated non-phone 221..229 11-digit BVN is still detected
        assertEquals(SensitiveType.NIGERIA_NIN_BVN, detector.analyze("22151801930", "US")?.type)
    }
}
