package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.util.extractDigits

object WhatsAppCacheMatcher {
    // ⚡ Bolt Optimization: Single-pass segment scan for raw digit matching, with optional
    // E.164 normalization so local/national numbers (e.g. "0803 123 4567") match E.164
    // cached WhatsApp numbers ("2348031234567").
    fun hasCachedWhatsAppNumber(
        rawNumbers: String,
        cachedNumbers: Set<String>,
        normalizedNumber: String? = null,
        normalizer: ((String) -> String?)? = null
    ): Boolean {
        if (cachedNumbers.isEmpty()) return false

        if (!normalizedNumber.isNullOrBlank()) {
            val normDigits = normalizedNumber.extractDigits()
            if (normDigits.isNotEmpty() && cachedNumbers.contains(normDigits)) {
                return true
            }
        }

        if (rawNumbers.isBlank()) return false

        val digitsBuilder = StringBuilder()
        var segmentStart = 0
        for (i in rawNumbers.indices) {
            val c = rawNumbers[i]
            if (c == ',') {
                if (matchesSegment(rawNumbers, segmentStart, i, digitsBuilder, cachedNumbers, normalizer)) {
                    return true
                }
                digitsBuilder.clear()
                segmentStart = i + 1
            } else if (c.isDigit()) {
                digitsBuilder.append(c.digitToInt().digitToChar())
            }
        }
        return matchesSegment(
            rawNumbers = rawNumbers,
            start = segmentStart,
            endExclusive = rawNumbers.length,
            digitsBuilder = digitsBuilder,
            cachedNumbers = cachedNumbers,
            normalizer = normalizer
        )
    }

    private fun matchesSegment(
        rawNumbers: String,
        start: Int,
        endExclusive: Int,
        digitsBuilder: StringBuilder,
        cachedNumbers: Set<String>,
        normalizer: ((String) -> String?)?
    ): Boolean {
        if (digitsBuilder.isEmpty()) return false
        val rawDigits = digitsBuilder.toString()
        if (cachedNumbers.contains(rawDigits)) return true

        if (normalizer != null && start < endExclusive) {
            val rawSegment = rawNumbers.substring(start, endExclusive).trim()
            if (rawSegment.isNotEmpty()) {
                val normalizedDigits = normalizer(rawSegment)?.extractDigits().orEmpty()
                if (normalizedDigits.isNotEmpty() && cachedNumbers.contains(normalizedDigits)) {
                    return true
                }
            }
        }
        return false
    }
}
