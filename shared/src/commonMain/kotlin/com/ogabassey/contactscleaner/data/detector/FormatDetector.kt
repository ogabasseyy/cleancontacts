package com.ogabassey.contactscleaner.data.detector

import com.ogabassey.contactscleaner.domain.model.FormatIssue
import com.ogabassey.contactscleaner.platform.FormatAnalysis
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import com.ogabassey.contactscleaner.platform.RegionProvider

/**
 * Detects format issues in phone numbers (e.g., missing international prefix).
 *
 * 2026 KMP Best Practice: Uses platform abstractions for phone number parsing.
 */
class FormatDetector(
    private val phoneNumberHandler: PhoneNumberHandler,
    private val regionProvider: RegionProvider
) {

    fun getDefaultRegionIso(): String {
        return regionProvider.getRegionIso()
    }

    /**
     * Checks if a number technically works as an international number but is missing the '+' prefix.
     * @param rawNumber The number from the contact (e.g. "23480...", "080...", "+234...")
     * @param defaultRegion The region to assume if ambiguous (e.g. "NG", "US").
     */
    fun analyze(rawNumber: String, defaultRegion: String? = null): FormatIssue? {
        val region = defaultRegion ?: regionProvider.getRegionIso()
        val analysis = phoneNumberHandler.analyzeFormatIssue(rawNumber, region) ?: return null

        return FormatIssue(
            normalizedNumber = analysis.normalizedNumber,
            countryCode = analysis.countryCode,
            regionCode = analysis.regionCode,
            displayCountry = analysis.displayCountry
        )
    }

    fun getCountryName(e164Number: String): String {
        return phoneNumberHandler.getCountryName(e164Number)
    }

    /**
     * Extracts the ISO region code (e.g. "US", "NG") from a number.
     */
    fun getRegionCode(number: String, defaultRegion: String? = null): String {
        val region = defaultRegion ?: regionProvider.getRegionIso()
        return phoneNumberHandler.getRegionCode(number, region)
    }

    /**
     * Normalizes a phone number to E.164 format (e.g. "0803 123 4567" -> "+2348031234567").
     * Falls back to Nigerian mobile parsing when a device with a non-NG locale (such as en_US)
     * encounters an 11-digit 070/071/080/081/090/091 local number that failed default-region parsing.
     */
    fun normalizeToE164(rawNumber: String, defaultRegion: String? = null): String {
        if (rawNumber.isBlank()) return ""
        val region = defaultRegion ?: regionProvider.getRegionIso()
        val normalized = phoneNumberHandler.normalizeToE164(rawNumber, region)
        if (normalized.startsWith("+")) return normalized

        if (region != "NG" && isLikelyNigerianLocalMobile(normalized)) {
            val ngNormalized = phoneNumberHandler.normalizeToE164(rawNumber, "NG")
            if (ngNormalized.startsWith("+")) return ngNormalized
        }
        return normalized
    }

    private fun isLikelyNigerianLocalMobile(digitsOnlyOrRaw: String): Boolean {
        return digitsOnlyOrRaw.length == 11 &&
            digitsOnlyOrRaw[0] == '0' &&
            (digitsOnlyOrRaw[1] == '7' || digitsOnlyOrRaw[1] == '8' || digitsOnlyOrRaw[1] == '9') &&
            (digitsOnlyOrRaw[2] == '0' || digitsOnlyOrRaw[2] == '1') &&
            digitsOnlyOrRaw.all { it in '0'..'9' }
    }
}
