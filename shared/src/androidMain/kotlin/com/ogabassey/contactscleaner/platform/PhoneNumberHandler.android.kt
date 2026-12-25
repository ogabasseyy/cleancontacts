package com.ogabassey.contactscleaner.platform

import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.ogabassey.contactscleaner.util.hasDialPauseOrExtension
import java.util.Locale

/**
 * Android implementation using Google's libphonenumber.
 */
actual class PhoneNumberHandler actual constructor() {
    private val phoneUtil = PhoneNumberUtil.getInstance()

    actual fun normalizeToE164(number: String, defaultRegion: String): String {
        return try {
            val parsedNumber = phoneUtil.parse(number, defaultRegion)
            if (phoneUtil.isValidNumber(parsedNumber)) {
                phoneUtil.format(parsedNumber, PhoneNumberUtil.PhoneNumberFormat.E164)
            } else {
                fallbackNormalize(number)
            }
        } catch (e: Exception) {
            fallbackNormalize(number)
        }
    }

    // ⚡ Bolt Optimization: Single pass character loop for fallback normalization.
    // Replaces number.filter { it.isDigit() || it == '+' } while preserving
    // Unicode digit handling by normalizing accepted digits to ASCII.
    private fun fallbackNormalize(number: String): String {
        if (number.isEmpty()) return ""
        val sb = StringBuilder(number.length)
        for (c in number) {
            when {
                c == '+' -> sb.append(c)
                c.isDigit() -> sb.append(c.digitToInt().digitToChar())
            }
        }
        return sb.toString()
    }

    actual fun isValidNumber(number: String, region: String): Boolean {
        return try {
            val proto = phoneUtil.parse(number, region)
            phoneUtil.isValidNumber(proto)
        } catch (e: Exception) {
            false
        }
    }

    actual fun analyzeFormatIssue(rawNumber: String, defaultRegion: String): FormatAnalysis? {
        val trimmed = rawNumber.trim()
        if (trimmed.isEmpty()) return null

        // Reject already-international numbers, USSD/service codes, and dial-pause/extension numbers
        if (trimmed.startsWith("+") ||
            trimmed.startsWith("*") ||
            trimmed.startsWith("#") ||
            rawNumber.hasDialPauseOrExtension()
        ) {
            return null
        }

        // ⚡ Bolt Optimization: Single pass character loop with Unicode digit normalization
        var firstDigit: Char? = null
        val sb = StringBuilder(rawNumber.length)
        for (i in rawNumber.indices) {
            val c = rawNumber[i]
            if (c.isDigit()) {
                val asciiDigit = c.digitToInt().digitToChar()
                if (firstDigit == null) {
                    firstDigit = asciiDigit
                    if (asciiDigit == '0') return null // Local number or IDD 00/011 prefix
                }
                sb.append(asciiDigit)
            }
        }

        if (firstDigit == null) return null // No digits found
        val cleanedNumber = sb.toString()

        // Protect valid local national numbers in defaultRegion (e.g. CN "138 2555 0123",
        // IN "96071 23456", US "220-712-3456", IT "392 123 4567") from foreign calling-code hijacking.
        val normalizedRegion = defaultRegion.trim().uppercase(Locale.ROOT)
        if (normalizedRegion.isNotEmpty() && normalizedRegion != "ZZ") {
            try {
                val localProto = phoneUtil.parse(trimmed, normalizedRegion)
                val isValidLocal = phoneUtil.isValidNumberForRegion(localProto, normalizedRegion) ||
                    (CommonPhoneNumberEngine.isNanpRegion(normalizedRegion) &&
                        cleanedNumber.length == 10 &&
                        phoneUtil.isValidNumber(localProto) &&
                        localProto.countryCode == 1)
                if (isValidLocal) {
                    val localE164 = phoneUtil.format(localProto, PhoneNumberUtil.PhoneNumberFormat.E164)
                    if (localE164 != "+$cleanedNumber") {
                        return null
                    }
                }
            } catch (_: Exception) {
                // Fall through to international missing-plus check
            }
        }

        // Special case: Nigerian numbers starting with 234
        if (cleanedNumber.startsWith("234") && cleanedNumber.length == 13) {
            val normalized = "+$cleanedNumber"
            try {
                val proto = phoneUtil.parse(normalized, "ZZ")
                if (phoneUtil.isValidNumber(proto)) {
                    return FormatAnalysis(
                        normalizedNumber = normalized,
                        countryCode = 234,
                        regionCode = "NG",
                        displayCountry = "Nigeria"
                    )
                }
            } catch (e: Exception) {
                // Even if libphonenumber fails, trust our pattern
                return FormatAnalysis(
                    normalizedNumber = normalized,
                    countryCode = 234,
                    regionCode = "NG",
                    displayCountry = "Nigeria"
                )
            }
        }

        // For other numbers, use libphonenumber
        val plusNumber = "+$cleanedNumber"
        try {
            val proto = phoneUtil.parse(plusNumber, "ZZ")

            if (phoneUtil.isValidNumber(proto)) {
                val formatted = phoneUtil.format(proto, PhoneNumberUtil.PhoneNumberFormat.E164)

                // Only accept if E164 format matches "+originalNumber"
                if (formatted == plusNumber) {
                    val regionCode = phoneUtil.getRegionCodeForNumber(proto) ?: "Unknown"
                    val countryName = if (regionCode != "Unknown") {
                        Locale.Builder().setRegion(regionCode).build().displayCountry
                    } else {
                        ""
                    }
                    return FormatAnalysis(
                        normalizedNumber = formatted,
                        countryCode = proto.countryCode,
                        regionCode = regionCode,
                        displayCountry = countryName.ifBlank { "Region +${proto.countryCode}" }
                    )
                }
            }
        } catch (e: Exception) {
            // Ignored
        }

        return null
    }

    actual fun getCountryName(e164Number: String): String {
        return try {
            val numStr = if (e164Number.startsWith("+")) e164Number else "+$e164Number"
            val proto = phoneUtil.parse(numStr, "ZZ")
            val region = phoneUtil.getRegionCodeForNumber(proto)
            if (region != null && region != "Unknown") {
                val country = Locale.Builder().setRegion(region).build().displayCountry
                if (country.isNotBlank()) "$country (+${proto.countryCode})" else "Region +${proto.countryCode}"
            } else {
                "Unknown Region"
            }
        } catch (e: Exception) {
            "Unknown Region"
        }
    }

    actual fun getRegionCode(number: String, defaultRegion: String): String {
        val trimmed = number.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("*") || trimmed.startsWith("#")) {
            return "ZZ"
        }

        if (trimmed.startsWith("+")) {
            return try {
                val proto = phoneUtil.parse(trimmed, "ZZ")
                if (phoneUtil.isValidNumber(proto)) {
                    phoneUtil.getRegionCodeForNumber(proto) ?: "ZZ"
                } else {
                    "ZZ"
                }
            } catch (e: Exception) {
                "ZZ"
            }
        }

        val normalizedRegion = defaultRegion.trim().uppercase(Locale.ROOT)
        if (normalizedRegion.isNotEmpty() && normalizedRegion != "ZZ") {
            try {
                val localProto = phoneUtil.parse(trimmed, normalizedRegion)
                if (phoneUtil.isValidNumber(localProto)) {
                    return phoneUtil.getRegionCodeForNumber(localProto) ?: "ZZ"
                }
            } catch (_: Exception) {
                // Fall back to +cleaned in ZZ below
            }
        }

        val cleaned = fallbackNormalize(trimmed).removePrefix("+")
        if (cleaned.isEmpty() || cleaned.startsWith("0")) return "ZZ"
        return try {
            val intlProto = phoneUtil.parse("+$cleaned", "ZZ")
            if (phoneUtil.isValidNumber(intlProto)) {
                phoneUtil.getRegionCodeForNumber(intlProto) ?: "ZZ"
            } else {
                "ZZ"
            }
        } catch (e: Exception) {
            "ZZ"
        }
    }
}
