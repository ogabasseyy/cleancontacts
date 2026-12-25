package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import kotlin.test.Test
import kotlin.test.assertEquals

class WhatsAppAccuracyMatcherTest {
    @Test
    fun extractsUniqueCheckablePhoneNumbersInStableOrder() {
        val contacts = listOf(
            contact(id = 1, rawNumbers = "+234 801 111 1111, 0802-222-2222"),
            contact(id = 2, rawNumbers = "0802 222 2222, 12345"),
            contact(id = 3, rawNumbers = "+1 (555) 123-4567")
        )

        assertEquals(
            listOf("2348011111111", "08022222222", "15551234567"),
            WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(contacts)
        )
    }

    @Test
    fun appliesCheckedResultsAndLeavesUncheckedContactsUnchanged() {
        val contacts = listOf(
            contact(id = 1, rawNumbers = "+234 801 111 1111", isWhatsApp = false),
            contact(id = 2, rawNumbers = "+234 802 222 2222", isWhatsApp = true),
            contact(id = 3, rawNumbers = "+234 803 333 3333", isWhatsApp = true)
        )
        val results = mapOf(
            "2348011111111" to true,
            "2348022222222" to false
        )

        val updated = WhatsAppAccuracyMatcher.applyResults(contacts, results)

        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(false, updated[1].isWhatsApp)
        assertEquals(true, updated[2].isWhatsApp)
    }

    @Test
    fun normalizesDetectorResultsBeforeApplyingThem() {
        val contacts = listOf(
            contact(id = 1, rawNumbers = "+234 801 111 1111", isWhatsApp = false),
            contact(id = 2, rawNumbers = "0802 222 2222", isWhatsApp = true)
        )
        val results = WhatsAppAccuracyMatcher.normalizeResults(
            mapOf(
                "+234 801 111 1111" to true,
                "0802-222-2222" to false,
                "12345" to true
            )
        )

        val updated = WhatsAppAccuracyMatcher.applyResults(contacts, results)

        assertEquals(mapOf("2348011111111" to true, "08022222222" to false), results)
        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(false, updated[1].isWhatsApp)
    }

    @Test
    fun normalizesLocalTrunkZeroNumbersBeforeCheckingAndApplyingResults() {
        val ngNormalizer: (String) -> String = { raw ->
            val digits = raw.filter { it.isDigit() }
            when {
                raw.trim().startsWith("+") -> "+$digits"
                digits.startsWith("0") && digits.length == 11 -> "+234${digits.drop(1)}"
                else -> digits
            }
        }
        val contacts = listOf(
            contact(id = 1, rawNumbers = "0802-222-2222", isWhatsApp = false),
            contact(id = 2, rawNumbers = "+234 802 222 2222", isWhatsApp = false)
        )

        val extracted = WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(contacts, ngNormalizer)
        assertEquals(listOf("2348022222222"), extracted)

        val updated = WhatsAppAccuracyMatcher.applyResults(
            contacts = contacts,
            results = mapOf("2348022222222" to true),
            normalizer = ngNormalizer,
            preserveExistingWhatsAppOnUnnormalizedLocal = true
        )
        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(true, updated[1].isWhatsApp)
    }

    @Test
    fun preservesNativeWhatsAppFlagWhenOnlyUnnormalizedLeadingZeroNumberWasChecked() {
        val nativeWhatsAppLocal = contact(
            id = 1,
            rawNumbers = "0803 123 4567",
            isWhatsApp = true
        )
        val nativeWhatsAppIntl = contact(
            id = 2,
            rawNumbers = "+234 803 999 8888",
            isWhatsApp = true
        )

        val results = mapOf(
            "08031234567" to false,
            "2348039998888" to false
        )

        val updated = WhatsAppAccuracyMatcher.applyResults(
            contacts = listOf(nativeWhatsAppLocal, nativeWhatsAppIntl),
            results = results,
            preserveExistingWhatsAppOnUnnormalizedLocal = true
        )

        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(false, updated[1].isWhatsApp)
    }

    private fun contact(
        id: Long,
        rawNumbers: String,
        isWhatsApp: Boolean = false
    ) = LocalContact(
        id = id,
        displayName = "Contact $id",
        normalizedNumber = null,
        rawNumbers = rawNumbers,
        rawEmails = "",
        isWhatsApp = isWhatsApp,
        isTelegram = false,
        accountType = "Local",
        accountName = null,
        isJunk = false,
        junkType = null,
        duplicateType = null,
        isFormatIssue = false,
        detectedRegion = null,
        isSensitive = false,
        sensitiveDescription = null,
        matchingKey = null,
        platformUid = null,
        lastSynced = 0L
    )
}
