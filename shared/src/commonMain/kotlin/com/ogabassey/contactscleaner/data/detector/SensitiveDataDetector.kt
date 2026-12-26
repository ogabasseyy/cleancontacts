package com.ogabassey.contactscleaner.data.detector

import com.ogabassey.contactscleaner.domain.model.SensitiveMatch
import com.ogabassey.contactscleaner.domain.model.SensitiveType
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler

/**
 * Detects sensitive data (PII) in contact fields.
 *
 * 2026 KMP Best Practice: Pure Kotlin regex patterns for cross-platform detection.
 */
class SensitiveDataDetector(
    private val phoneNumberHandler: PhoneNumberHandler
) {

    companion object {
        private const val MAX_INPUT_LENGTH = 100

        // --- Global ID Patterns (Strict Regex to minimize False Positives) ---

        // USA SSN: XXX-XX-XXXX (Strict formatting, bounded away from adjacent digits/letters/hyphens/@)
        private val US_SSN_REGEX =
            Regex("(?<![0-9A-Za-z_@-])(?!000|666|9\\d{2})\\d{3}-(?!00)\\d{2}-(?!0000)\\d{4}(?![0-9A-Za-z_@-])")

        // UK National Insurance: 2 valid HMRC prefix letters, 6 digits, mandatory [A-D] suffix letter
        private val UK_NINO_REGEX =
            Regex(
                "\\b(?!BG|GB|NK|KN|TN|NT|ZZ)[A-CEGHJ-PR-TW-Z][A-CEGHJ-NPR-TW-Z]\\s?\\d{2}\\s?\\d{2}\\s?\\d{2}\\s?[A-D]\\b",
                RegexOption.IGNORE_CASE
            )

        // India Passport: 1 Letter + 7 Digits (e.g., A1234567)
        private val INDIA_PASSPORT_REGEX = Regex("\\b[A-Z]\\d{7}\\b")

        // China Resident ID (18 digits / trailing X)
        private val CHINA_ID_REGEX = Regex("\\b\\d{17}[0-9Xx]\\b")

        // Credit Card candidate run: 13-19 digits with optional single spaces/hyphens between digits
        private val CREDIT_CARD_CANDIDATE_REGEX = Regex("\\d(?:[ -]?\\d){12,18}")

        // Nigeria NIN/BVN (11 Digits) and universal BVN prefix (221..229 + 8 digits)
        private val NIGERIA_11_DIGIT_REGEX = Regex("^\\d{11}$")
        private val NIGERIA_BVN_REGEX = Regex("^22[1-9]\\d{8}$")

        /**
         * Standard Luhn (Mod-10) checksum validation for 13..19 digit card numbers.
         */
        internal fun isValidLuhn(digits: String): Boolean {
            if (digits.length !in 13..19) return false
            var sum = 0
            var alternate = false
            var hasNonZero = false
            for (i in digits.length - 1 downTo 0) {
                val c = digits[i]
                if (c !in '0'..'9') return false
                var n = c - '0'
                if (n != 0) hasNonZero = true
                if (alternate) {
                    n *= 2
                    if (n > 9) n -= 9
                }
                sum += n
                alternate = !alternate
            }
            return hasNonZero && (sum % 10 == 0)
        }
        /**
         * Validates real payment card network IIN/BIN prefix and length rules
         * (Visa, Mastercard, Amex, Diners Club, JCB, Discover, UnionPay).
         */
        internal fun isValidCardNetworkIinAndLength(digits: String): Boolean {
            val len = digits.length
            if (len !in 13..19) return false
            val p2 = digits.substring(0, 2).toIntOrNull() ?: return false
            val p3 = digits.substring(0, 3).toIntOrNull() ?: return false
            val p4 = digits.substring(0, 4).toIntOrNull() ?: return false
            val p6 = digits.substring(0, 6).toIntOrNull() ?: return false

            return when {
                digits[0] == '4' -> len == 13 || len == 16 || len == 19
                p2 in 51..55 || p4 in 2221..2720 -> len == 16
                p2 == 34 || p2 == 37 -> len == 15
                p3 in 300..305 || p3 == 309 || p2 == 36 || p2 == 38 || p2 == 39 -> len in 14..19
                p4 in 3528..3589 -> len in 16..19
                p4 == 6011 || p3 in 644..649 || p2 == 65 || p2 == 62 || p6 in 622126..622925 -> len in 16..19
                else -> false
            }
        }
    }

    fun analyze(value: String, defaultRegion: String? = "NG"): SensitiveMatch? {
        if (value.isBlank()) return null

        val cleanValue = value.trim()

        // 2026 Security Fix: Prevent ReDoS by limiting input length
        if (cleanValue.length > MAX_INPUT_LENGTH) {
            return null
        }

        // --- ⚡ Bolt Optimization: Single Pass Character Analysis ---
        var digitCount = 0
        var letterCount = 0
        var hasHyphen = false
        var hasAt = false
        var hasWhitespace = false
        var otherCount = 0 // Non-digit, non-letter, non-hyphen, non-whitespace

        for (i in 0 until cleanValue.length) {
            val c = cleanValue[i]
            when {
                c.isDigit() -> digitCount++
                c.isLetter() -> letterCount++
                c == '-' -> hasHyphen = true
                c.isWhitespace() -> hasWhitespace = true
                else -> {
                    if (c == '@') hasAt = true
                    otherCount++
                }
            }
        }

        // Fewer than 6 digits cannot match any supported PII pattern (UK NINO is min 6 digits).
        if (digitCount < 6) return null

        // Explicit '+' prefix or single-token email address is never an ID/SSN/PAN.
        if (cleanValue[0] == '+') return null
        if (hasAt && !hasWhitespace) return null

        val region = defaultRegion ?: "NG"

        // 1. Check strict formatted IDs BEFORE `otherCount`
        if (digitCount >= 9 && hasHyphen && containsNonEmailMatch(cleanValue, hasAt, US_SSN_REGEX)) {
            if (letterCount == 0 && !region.equals("US", ignoreCase = true) &&
                phoneNumberHandler.isValidNumber(cleanValue, region)
            ) {
                return null
            }
            return SensitiveMatch(cleanValue, SensitiveType.USA_SSN, 1.0f, "USA Social Security Number")
        }

        if (letterCount >= 3 && containsNonEmailMatch(cleanValue, hasAt, UK_NINO_REGEX)) {
            return SensitiveMatch(cleanValue, SensitiveType.UK_NINO, 1.0f, "UK National Insurance Number")
        }

        if (digitCount >= 7 && letterCount >= 1 && containsNonEmailMatch(cleanValue, hasAt, INDIA_PASSPORT_REGEX)) {
            return SensitiveMatch(cleanValue, SensitiveType.UNKNOWN_PII, 0.9f, "Potential Passport Number (India Format)")
        }

        // Fast exit: remaining detectors require 11 digits (NIN/BVN) or 13+ digits (Credit Card / China ID).
        // Skips expensive phone parsing for 6..10 and 12 digit strings (e.g. "(555) 123-4567").
        if (digitCount < 11 || digitCount == 12) return null
        if (digitCount == 11 && (letterCount > 0 || otherCount > 0)) return null

        // Phone Validation Guard for numeric-only inputs (prevents valid local phone numbers from false-matching)
        if (letterCount == 0 && phoneNumberHandler.isValidNumber(cleanValue, region)) {
            return null
        }

        // 4. China Resident ID (18 chars)
        if (digitCount >= 17 && CHINA_ID_REGEX.containsMatchIn(cleanValue)) {
            return SensitiveMatch(cleanValue, SensitiveType.UNKNOWN_PII, 0.9f, "Potential Resident ID (China Format)")
        }

        // 5. Credit Card (in-place 13..19 digit sequence bounded by non-digits + network IIN + Luhn checksum)
        if (digitCount >= 13 && containsLuhnValidCreditCard(cleanValue, letterCount)) {
            return SensitiveMatch(cleanValue, SensitiveType.CREDIT_CARD, 0.8f, "Possible Credit Card Number")
        }

        // 6. Nigeria NIN / BVN (11 digits, non-phone)
        // General 11-digit NINs are scoped to NG; 11-digit Nigerian BVN prefixes (22[1-9]xxxxxxxx)
        // are detected outside NG only when unhyphenated and not a valid international phone number.
        if (digitCount == 11 && letterCount == 0 && otherCount == 0) {
            val cleanedForNIN = buildString(11) {
                for (i in 0 until cleanValue.length) {
                    val c = cleanValue[i]
                    when {
                        c.isDigit() -> append(c.digitToInt().digitToChar())
                        c.isWhitespace() || c == '-' -> Unit
                        else -> append(c)
                    }
                }
            }

            val isNgRegion = region.equals("NG", ignoreCase = true)
            val isNgNin = isNgRegion && NIGERIA_11_DIGIT_REGEX.matches(cleanedForNIN)
            val isBvn = NIGERIA_BVN_REGEX.matches(cleanedForNIN) &&
                (isNgRegion ||
                    (!hasHyphen &&
                        !hasWhitespace &&
                        !phoneNumberHandler.isValidNumber("+$cleanedForNIN", "ZZ") &&
                        !com.ogabassey.contactscleaner.platform.CommonPhoneNumberEngine.isValidNumber("+$cleanedForNIN", "ZZ")))
            if (isNgNin || isBvn) {
                return SensitiveMatch(
                    cleanValue,
                    SensitiveType.NIGERIA_NIN_BVN,
                    0.9f,
                    "Potential Nigeria NIN/BVN (11-digit non-phone number)"
                )
            }
        }

        return null
    }

    private fun containsNonEmailMatch(input: String, hasAt: Boolean, regex: Regex): Boolean {
        if (!hasAt) return regex.containsMatchIn(input)
        for (match in regex.findAll(input)) {
            if (!isInsideEmailToken(input, match.range)) {
                return true
            }
        }
        return false
    }

    private fun isInsideEmailToken(input: String, range: IntRange): Boolean {
        var left = range.first
        while (left > 0 && !input[left - 1].isWhitespace()) {
            left--
        }
        var right = range.last
        while (right < input.lastIndex && !input[right + 1].isWhitespace()) {
            right++
        }
        for (i in left..right) {
            if (input[i] == '@') return true
        }
        return false
    }

    private fun containsLuhnValidCreditCard(input: String, letterCount: Int): Boolean {
        for (match in CREDIT_CARD_CANDIDATE_REGEX.findAll(input)) {
            val first = match.range.first
            val last = match.range.last

            // Must be bounded by non-digits (and not preceded by '+' or followed by '[ -]\d' of a 20+ digit run)
            if (first > 0) {
                val prev = input[first - 1]
                if (prev.isDigit() || prev == '+') continue
                if ((prev == ' ' || prev == '-') && first >= 2 && input[first - 2].isDigit()) continue
            }
            if (last < input.lastIndex) {
                val next = input[last + 1]
                if (next.isDigit()) continue
                if ((next == ' ' || next == '-') && last + 2 <= input.lastIndex && input[last + 2].isDigit()) continue
            }

            val sb = StringBuilder(19)
            for (i in first..last) {
                val c = input[i]
                if (c.isDigit()) {
                    sb.append(c.digitToInt().digitToChar())
                }
            }
            val digits = sb.toString()
            if (isValidCardNetworkIinAndLength(digits) && isValidLuhn(digits)) {
                if (letterCount == 0 &&
                    digits.length <= 15 &&
                    phoneNumberHandler.isValidNumber("+$digits", "ZZ")
                ) {
                    continue
                }
                return true
            }
        }
        return false
    }
}
