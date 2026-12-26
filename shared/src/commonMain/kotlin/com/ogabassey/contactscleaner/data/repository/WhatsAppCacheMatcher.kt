package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.util.decodeRawContactList
import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.stripPostDialOrExtension

object WhatsAppCacheMatcher {
    // ⚡ Bolt Optimization: Decodes multi-number contact lists (both '\n'-delimited and legacy comma
    // lists with dial pauses), strips post-dial extensions, and matches raw or E.164-normalized digits.
    fun hasCachedWhatsAppNumber(
        rawNumbers: String,
        cachedNumbers: Set<String>,
        normalizedNumber: String? = null,
        normalizer: ((String) -> String?)? = null
    ): Boolean {
        if (cachedNumbers.isEmpty()) return false

        if (!normalizedNumber.isNullOrBlank()) {
            val normDigits = normalizedNumber.stripPostDialOrExtension().extractDigits()
            if (normDigits.isNotEmpty() && cachedNumbers.contains(normDigits)) {
                return true
            }
        }

        if (rawNumbers.isBlank()) return false

        val parts = rawNumbers.decodeRawContactList()
        for (i in parts.indices) {
            val cleanPart = parts[i].stripPostDialOrExtension().trim()
            if (cleanPart.isEmpty()) continue

            val rawDigits = cleanPart.extractDigits()
            if (rawDigits.isNotEmpty() && cachedNumbers.contains(rawDigits)) {
                return true
            }

            if (normalizer != null) {
                val normalizedDigits = normalizer(cleanPart)
                    ?.trim()
                    ?.takeIf { candidate ->
                        candidate.isNotEmpty() &&
                            (candidate.startsWith("+") || candidate.all { it.isDigit() })
                    }
                    ?.extractDigits()
                    .orEmpty()
                if (normalizedDigits.isNotEmpty() && cachedNumbers.contains(normalizedDigits)) {
                    return true
                }
            }
        }
        return false
    }
}
