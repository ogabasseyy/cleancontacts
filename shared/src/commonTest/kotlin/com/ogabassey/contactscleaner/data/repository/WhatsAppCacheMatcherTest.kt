package com.ogabassey.contactscleaner.data.repository

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WhatsAppCacheMatcherTest {
    @Test
    fun marksContactAsWhatsAppWhenAnyRawNumberMatchesCachedDigits() {
        val cachedNumbers = setOf("2348012345678", "15551234567")

        assertTrue(
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = "+1 (555) 123-4567, 0803 000 0000",
                cachedNumbers = cachedNumbers
            )
        )
    }

    @Test
    fun doesNotMarkContactAsWhatsAppWhenNoRawNumbersMatchCachedDigits() {
        val cachedNumbers = setOf("2348012345678")

        assertFalse(
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = "+1 (555) 123-4567, 0803 000 0000",
                cachedNumbers = cachedNumbers
            )
        )
    }

    @Test
    fun matchesLocalNationalNumberWhenNormalizerExpandsToE164() {
        val cachedNumbers = setOf("2348031234567")

        assertTrue(
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = "0803 123 4567",
                cachedNumbers = cachedNumbers,
                normalizer = { raw ->
                    val digits = raw.filter { it.isDigit() }
                    if (digits.startsWith("0") && digits.length == 11) "+234${digits.drop(1)}" else digits
                }
            )
        )
    }

    @Test
    fun matchesContactNormalizedNumberDirectlyAgainstE164Cache() {
        val cachedNumbers = setOf("2348031234567")

        assertTrue(
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = "0803-123-4567",
                cachedNumbers = cachedNumbers,
                normalizedNumber = "+2348031234567"
            )
        )
    }
}
