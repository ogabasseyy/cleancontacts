package com.ogabassey.contactscleaner.platform

import platform.Foundation.NSLocale
import platform.Foundation.NSLocaleCountryCode
import platform.Foundation.currentLocale

/**
 * iOS implementation for phone number handling.
 *
 * Delegates ITU-T E.164 parsing, validation, and formatting across 240+ countries & territories
 * to the pure-Kotlin [CommonPhoneNumberEngine], using [NSLocale] for localized country names
 * with English fallback.
 */
actual class PhoneNumberHandler actual constructor() {

    private val countryNameProvider: (String) -> String = { region ->
        NSLocale.currentLocale.displayNameForKey(NSLocaleCountryCode, region)
            ?.takeIf { it.isNotBlank() }
            ?: CommonPhoneNumberEngine.getEnglishCountryName(region)
    }

    actual fun normalizeToE164(number: String, defaultRegion: String): String =
        CommonPhoneNumberEngine.normalizeToE164(number, defaultRegion)

    actual fun isValidNumber(number: String, region: String): Boolean =
        CommonPhoneNumberEngine.isValidNumber(number, region)

    actual fun analyzeFormatIssue(rawNumber: String, defaultRegion: String): FormatAnalysis? =
        CommonPhoneNumberEngine.analyzeFormatIssue(rawNumber, defaultRegion, countryNameProvider)

    actual fun getCountryName(e164Number: String): String =
        CommonPhoneNumberEngine.getCountryName(e164Number, countryNameProvider)

    actual fun getRegionCode(number: String, defaultRegion: String): String =
        CommonPhoneNumberEngine.getRegionCode(number, defaultRegion)
}
