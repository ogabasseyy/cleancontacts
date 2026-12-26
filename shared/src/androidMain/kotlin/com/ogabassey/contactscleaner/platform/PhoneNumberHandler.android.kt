package com.ogabassey.contactscleaner.platform

import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber
import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.hasDialPauseOrExtension
import com.ogabassey.contactscleaner.util.stripPostDialOrExtension
import java.util.Locale

/**
 * Android implementation using Google's libphonenumber.
 */
actual class PhoneNumberHandler actual constructor() {
    private val phoneUtil = PhoneNumberUtil.getInstance()

    actual fun normalizeToE164(number: String, defaultRegion: String): String {
        val trimmedStart = number.trimStart()
        if (trimmedStart.isEmpty()) return ""
        if (trimmedStart.startsWith("*") || trimmedStart.startsWith("#")) {
            return number.extractDigits()
        }

        val baseNumber = number.stripPostDialOrExtension()
        val trimmedBase = baseNumber.trim()
        if (trimmedBase.isEmpty()) return ""

        val normalizedRegion = defaultRegion.trim().uppercase(Locale.ROOT)
        val cleanedDigits = trimmedBase.extractDigits()

        if (!trimmedBase.startsWith("+") &&
            !cleanedDigits.startsWith("0") &&
            shouldPreferBareInternationalOverTrunklessLocal(normalizedRegion)
        ) {
            if (parseValidBareInternational(cleanedDigits) != null) {
                return "+$cleanedDigits"
            }
        }

        return try {
            val parsedNumber = phoneUtil.parse(trimmedBase, normalizedRegion)
            if (phoneUtil.isValidNumber(parsedNumber)) {
                phoneUtil.format(parsedNumber, PhoneNumberUtil.PhoneNumberFormat.E164)
            } else {
                fallbackNormalize(trimmedBase)
            }
        } catch (e: Exception) {
            fallbackNormalize(trimmedBase)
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

    private fun shouldPreferBareInternationalOverTrunklessLocal(normalizedRegion: String): Boolean {
        if (normalizedRegion.isEmpty() || normalizedRegion == "ZZ") return false
        if (normalizedRegion == "CN" || normalizedRegion == "IN" || normalizedRegion == "BR") return false
        return CommonPhoneNumberEngine.getSpec(normalizedRegion)?.trunkPrefix == "0"
    }

    private fun parseValidBareInternational(cleanedDigits: String): Phonenumber.PhoneNumber? {
        if (cleanedDigits.isEmpty() || cleanedDigits.startsWith("0")) return null
        val plusNumber = "+$cleanedDigits"
        return try {
            val proto = phoneUtil.parse(plusNumber, "ZZ")
            if (phoneUtil.isValidNumber(proto) &&
                phoneUtil.format(proto, PhoneNumberUtil.PhoneNumberFormat.E164) == plusNumber
            ) {
                proto
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    actual fun isValidNumber(number: String, region: String): Boolean {
        val trimmedStart = number.trimStart()
        if (trimmedStart.isEmpty() || trimmedStart.startsWith("*") || trimmedStart.startsWith("#")) {
            return false
        }
        val baseNumber = number.stripPostDialOrExtension().trim()
        if (baseNumber.isEmpty()) return false
        val normalizedRegion = region.trim().uppercase(Locale.ROOT)

        if (!baseNumber.startsWith("+") &&
            normalizedRegion.isNotEmpty() &&
            normalizedRegion != "ZZ"
        ) {
            val cleanedDigits = baseNumber.extractDigits()
            if (!cleanedDigits.startsWith("0")) {
                val expectedCallingCode = phoneUtil.getCountryCodeForRegion(normalizedRegion)
                if (expectedCallingCode > 0 && cleanedDigits.startsWith(expectedCallingCode.toString())) {
                    val intlProto = parseValidBareInternational(cleanedDigits)
                    if (intlProto != null && intlProto.countryCode == expectedCallingCode) {
                        return true
                    }
                }
            }
        }

        return try {
            val proto = phoneUtil.parse(baseNumber, normalizedRegion)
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
        // IN "96071 23456", US "220-712-3456", IT "392 123 4567", RU "8 (862) 234-56-78" on KZ)
        // from foreign calling-code hijacking, except on trunkPrefix == "0" regions outside CN/IN/BR
        // where unprefixed bare international numbers (e.g. "491701234567", "33612345678" on DE) win.
        val normalizedRegion = defaultRegion.trim().uppercase(Locale.ROOT)
        if (normalizedRegion.isNotEmpty() &&
            normalizedRegion != "ZZ" &&
            !shouldPreferBareInternationalOverTrunklessLocal(normalizedRegion)
        ) {
            try {
                val localProto = phoneUtil.parse(trimmed, normalizedRegion)
                val expectedCallingCode = phoneUtil.getCountryCodeForRegion(normalizedRegion)
                val isValidLocal = phoneUtil.isValidNumberForRegion(localProto, normalizedRegion) ||
                    (expectedCallingCode > 0 &&
                        phoneUtil.isValidNumber(localProto) &&
                        localProto.countryCode == expectedCallingCode)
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
        val trimmedStart = number.trimStart()
        if (trimmedStart.isEmpty() || trimmedStart.startsWith("*") || trimmedStart.startsWith("#")) {
            return "ZZ"
        }
        val trimmed = number.stripPostDialOrExtension().trim()
        if (trimmed.isEmpty()) return "ZZ"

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
        val cleaned = trimmed.extractDigits()

        if (!cleaned.startsWith("0") && shouldPreferBareInternationalOverTrunklessLocal(normalizedRegion)) {
            parseValidBareInternational(cleaned)?.let { intlProto ->
                return phoneUtil.getRegionCodeForNumber(intlProto) ?: "ZZ"
            }
        }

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

        if (cleaned.isEmpty() || cleaned.startsWith("0")) return "ZZ"
        return parseValidBareInternational(cleaned)?.let { intlProto ->
            phoneUtil.getRegionCodeForNumber(intlProto) ?: "ZZ"
        } ?: "ZZ"
    }
}
