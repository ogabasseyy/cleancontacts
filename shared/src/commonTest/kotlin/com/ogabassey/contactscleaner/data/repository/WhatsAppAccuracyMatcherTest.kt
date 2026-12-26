package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.util.encodeRawContactList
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

    @Test
    fun fastDeltaExtractionSkipsSingleNumberConfirmedWhatsAppAndAlreadyCachedDigits() {
        val contacts = listOf(
            // 1. Single-number confirmed WhatsApp contact (no format issue) -> SKIPPED in Fast Verify!
            contact(id = 1, rawNumbers = "+234 801 111 1111", isWhatsApp = true),
            // 2. Non-WhatsApp contact -> INCLUDED to rescue false negatives!
            contact(id = 2, rawNumbers = "+234 802 222 2222", isWhatsApp = false),
            // 3. Confirmed WhatsApp contact WITH format issue -> INCLUDED!
            contact(id = 3, rawNumbers = "2348033333333", isWhatsApp = true, isFormatIssue = true),
            // 4. Multi-number WhatsApp contact -> INCLUDED (only unverified secondary number extracted)!
            contact(id = 4, rawNumbers = "+234 804 444 4444, +234 805 555 5555", isWhatsApp = true),
            // 5. Non-WhatsApp contact ALREADY verified in cache -> SKIPPED!
            contact(id = 5, rawNumbers = "+234 806 666 6666", isWhatsApp = false),
            // 6. Read-only com.whatsapp raw contact -> SKIPPED!
            contact(id = 6, rawNumbers = "+234 807 777 7777", isWhatsApp = false, accountType = "com.whatsapp")
        )

        val alreadyVerified = setOf("2348044444444", "2348066666666")

        val deltaNumbers = WhatsAppAccuracyMatcher.extractDeltaPhoneNumbersForFastCheck(
            contacts = contacts,
            alreadyVerifiedDigits = alreadyVerified
        )

        assertEquals(
            listOf("2348022222222", "2348033333333", "2348055555555"),
            deltaNumbers
        )
    }

    @Test
    fun rejectsNonPlusNormalizerFallbackAndNeverDowngradesExistingWhatsAppOnUnnormalizedLocalDigits() {
        val nonPlusFallbackNormalizer: (String) -> String = { raw ->
            // Simulates FormatDetector.normalizeToE164 returning bare digits without '+' when region fails
            raw.filter { it.isDigit() }
        }
        val russianTrunkEight = contact(
            id = 10,
            rawNumbers = "8 (916) 123-45-67",
            isWhatsApp = true
        )
        val brazilNational = contact(
            id = 11,
            rawNumbers = "11 98765-4321",
            isWhatsApp = true
        )

        val updated = WhatsAppAccuracyMatcher.applyResults(
            contacts = listOf(russianTrunkEight, brazilNational),
            results = mapOf(
                "89161234567" to false,
                "11987654321" to false
            ),
            normalizer = nonPlusFallbackNormalizer,
            preserveExistingWhatsAppOnUnnormalizedLocal = true
        )

        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(true, updated[1].isWhatsApp)
    }

    @Test
    fun supportsNewlineRawNumbersDialPauseSuffixesAndPrimaryNormalizedNumberOnMultiNumberContact() {
        val multiNumberWithPrimaryNormalized = contact(
            id = 20,
            rawNumbers = "07400 123456\n+1 (202) 555-0146,8887777",
            isWhatsApp = true
        ).copy(normalizedNumber = "+447400123456")

        val singleNumberWithDialPause = contact(
            id = 21,
            rawNumbers = encodeRawContactList(listOf("+1 (202) 555-0146,8887777")),
            isWhatsApp = true
        )
        val singleNumberWithLegacyHashExtension = contact(
            id = 22,
            rawNumbers = "+1 (202) 555-0146,102#",
            isWhatsApp = true
        )

        assertEquals(
            listOf("447400123456", "12025550146"),
            WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(listOf(multiNumberWithPrimaryNormalized))
        )

        // Single-number confirmed WhatsApp contacts with dial-pause PINs are NOT misclassified as multi-number
        assertEquals(
            emptyList(),
            WhatsAppAccuracyMatcher.extractDeltaPhoneNumbersForFastCheck(
                listOf(singleNumberWithDialPause, singleNumberWithLegacyHashExtension)
            )
        )
    }

    @Test
    fun stripsPostDialExtensionsAndRedundantInternationalTrunkZeroesForCheckAndApply() {
        val usWithExtension = contact(
            id = 30,
            rawNumbers = "+1 (202) 555-0146 ext. 102",
            isWhatsApp = false
        )
        val ukWithRedundantTrunkZero = contact(
            id = 31,
            rawNumbers = "+44 (0) 7700 900123",
            isWhatsApp = false
        )

        val checkNumbers = WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(
            listOf(usWithExtension, ukWithRedundantTrunkZero)
        )
        assertEquals(listOf("12025550146", "447700900123"), checkNumbers)

        val updated = WhatsAppAccuracyMatcher.applyResults(
            contacts = listOf(usWithExtension, ukWithRedundantTrunkZero),
            results = mapOf(
                "12025550146" to true,
                "447700900123" to true
            )
        )
        assertEquals(true, updated[0].isWhatsApp)
        assertEquals(true, updated[1].isWhatsApp)
    }

    private fun contact(
        id: Long,
        rawNumbers: String,
        isWhatsApp: Boolean = false,
        isFormatIssue: Boolean = false,
        accountType: String? = "Local"
    ) = LocalContact(
        id = id,
        displayName = "Contact $id",
        normalizedNumber = null,
        rawNumbers = rawNumbers,
        rawEmails = "",
        isWhatsApp = isWhatsApp,
        isTelegram = false,
        accountType = accountType,
        accountName = null,
        isJunk = false,
        junkType = null,
        duplicateType = null,
        isFormatIssue = isFormatIssue,
        detectedRegion = null,
        isSensitive = false,
        sensitiveDescription = null,
        matchingKey = null,
        platformUid = null,
        lastSynced = 0L
    )
}
