package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.platform.CommonPhoneNumberEngine
import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.stripPostDialOrExtension

object WhatsAppAccuracyMatcher {
    private data class CandidateLookupKey(
        val digits: String,
        val isE164: Boolean
    )

    private data class CheckedMatch(
        val digits: String,
        val hasWhatsApp: Boolean,
        val isE164: Boolean
    )
    fun extractUniquePhoneNumbers(
        contacts: List<LocalContact>,
        normalizer: ((String) -> String?)? = null
    ): List<String> {
        val numbers = LinkedHashSet<String>()
        for (contact in contacts) {
            collectNumbers(contact, numbers, normalizer)
        }
        return numbers.toList()
    }

    /**
     * Fast delta extraction (~5-6x faster on Android):
     * Only extracts checkable phone numbers for contacts that actually need cloud verification:
     * 1. Contacts currently marked Non-WhatsApp (!contact.isWhatsApp) -> rescues false negatives before Trash
     * 2. Contacts with formatting issues (contact.isFormatIssue) -> verifies missing-'+' local numbers
     * 3. Contacts with 2+ phone numbers -> verifies secondary numbers for Dead Secondary Number Cleanup
     * Skips non-dialable records (NO_NUMBER, SHORT_NUMBER, read-only synced rows) and numbers already
     * verified in [alreadyVerifiedDigits].
     */
    fun extractDeltaPhoneNumbersForFastCheck(
        contacts: List<LocalContact>,
        alreadyVerifiedDigits: Set<String> = emptySet(),
        normalizer: ((String) -> String?)? = null
    ): List<String> {
        val numbers = LinkedHashSet<String>()
        for (contact in contacts) {
            if (!shouldIncludeInFastDeltaCheck(contact)) continue
            for (number in extractPreferredCheckNumbers(contact, normalizer)) {
                if (number !in alreadyVerifiedDigits) {
                    numbers.add(number)
                }
            }
        }
        return numbers.toList()
    }

    private fun shouldIncludeInFastDeltaCheck(contact: LocalContact): Boolean {
        if (WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(contact.accountType)) return false
        if (contact.junkType == "NO_NUMBER" || contact.junkType == "SHORT_NUMBER") return false
        if (contact.rawNumbers.isBlank() && contact.normalizedNumber.isNullOrBlank()) return false

        val hasMultipleNumbers = WhatsAppNameSyncPlanner.splitRawNumbers(contact.rawNumbers).size > 1
        return !contact.isWhatsApp || contact.isFormatIssue || hasMultipleNumbers
    }

    fun applyResults(
        contacts: List<LocalContact>,
        results: Map<String, Boolean>,
        normalizer: ((String) -> String?)? = null,
        preserveExistingWhatsAppOnUnnormalizedLocal: Boolean = false
    ): List<LocalContact> {
        if (results.isEmpty()) return contacts

        return contacts.map { contact ->
            applyResults(
                contact = contact,
                results = results,
                normalizer = normalizer,
                preserveExistingWhatsAppOnUnnormalizedLocal = preserveExistingWhatsAppOnUnnormalizedLocal
            )
        }
    }

    fun applyResults(
        contact: LocalContact,
        results: Map<String, Boolean>,
        normalizer: ((String) -> String?)? = null,
        preserveExistingWhatsAppOnUnnormalizedLocal: Boolean = false
    ): LocalContact {
        if (results.isEmpty()) return contact

        val checkedMatches = ArrayList<CheckedMatch>()
        val candidateGroups = extractLookupCandidates(contact, normalizer)
        for (candidateGroup in candidateGroups) {
            val matchedEntry = candidateGroup.firstNotNullOfOrNull { candidate ->
                results[candidate.digits]?.let { hasWa ->
                    CheckedMatch(
                        digits = candidate.digits,
                        hasWhatsApp = hasWa,
                        isE164 = candidate.isE164
                    )
                }
            }
            if (matchedEntry != null) {
                checkedMatches.add(matchedEntry)
            }
        }

        if (checkedMatches.isEmpty()) {
            return contact
        }

        if (checkedMatches.any { it.hasWhatsApp }) {
            return contact.copy(isWhatsApp = true)
        }

        // Multi-number safety invariant: if a contact is already marked WhatsApp (e.g. from local
        // ContactsContract or a previously verified sibling number) and a delta/checkpoint slice
        // only checked a subset of its phone numbers, never flip isWhatsApp to false.
        if (contact.isWhatsApp && checkedMatches.size < candidateGroups.size) {
            return contact
        }

        // Never downgrade contact.isWhatsApp == true when only unnormalized non-'+' local digits
        // (such as trunk-0, trunk-8, or bare national digits without country code) were checked.
        if ((preserveExistingWhatsAppOnUnnormalizedLocal || normalizer != null) &&
            contact.isWhatsApp &&
            checkedMatches.any { !it.isE164 }
        ) {
            return contact
        }

        return contact.copy(isWhatsApp = false)
    }

    fun normalizeResults(results: Map<String, Boolean>): Map<String, Boolean> {
        if (results.isEmpty()) return emptyMap()

        val normalized = LinkedHashMap<String, Boolean>()
        for ((number, hasWhatsApp) in results) {
            val stripped = number.stripPostDialOrExtension().trim()
            val digits = if (stripped.startsWith('+')) {
                extractValidE164Digits(stripped) ?: stripped.extractDigits()
            } else {
                stripped.extractDigits()
            }
            if (digits.length in 8..15) {
                normalized[digits] = hasWhatsApp
            }
        }
        return normalized
    }

    private fun collectNumbers(
        contact: LocalContact,
        target: MutableSet<String>,
        normalizer: ((String) -> String?)?
    ) {
        for (number in extractPreferredCheckNumbers(contact, normalizer)) {
            target.add(number)
        }
    }

    /**
     * Extracts preferred checkable numbers (E.164 digits when available, falling back to raw digits).
     */
    private fun extractPreferredCheckNumbers(
        contact: LocalContact,
        normalizer: ((String) -> String?)?
    ): List<String> {
        val contactNormDigits = extractValidE164Digits(contact.normalizedNumber)

        val parts = WhatsAppNameSyncPlanner.splitRawNumbers(contact.rawNumbers)
        if (parts.isEmpty()) {
            return listOfNotNull(contactNormDigits)
        }

        val numbers = ArrayList<String>(parts.size)
        for (index in parts.indices) {
            val trimmed = parts[index].stripPostDialOrExtension().trim()
            if (trimmed.isEmpty() || trimmed[0] == '*' || trimmed[0] == '#') continue

            // Fast path 1: Explicit international '+' number -> normalize through CommonPhoneNumberEngine
            // so "+1 (202) 555-0146 ext. 102" and "+44 (0) 7700 900123" send clean E.164 digits to /check.
            if (trimmed[0] == '+') {
                val intlDigits = extractValidE164Digits(trimmed)
                if (intlDigits != null) {
                    numbers.add(intlDigits)
                    continue
                }
            }

            // Fast path 2: Single number whose +E.164 is already known on contact.normalizedNumber
            if (parts.size == 1 && contactNormDigits != null) {
                numbers.add(contactNormDigits)
                continue
            }

            // Require explicit '+' prefix from normalizer so failed non-'+' fallback strings
            // from FormatDetector.normalizeToE164 are never treated as valid E.164 numbers.
            val normalizedPartDigits = if (normalizer != null) {
                extractValidE164Digits(normalizer.invoke(trimmed))
                    ?: contact.detectedRegion
                        ?.takeIf { it.isNotBlank() && !it.equals("ZZ", ignoreCase = true) }
                        ?.let { region -> extractValidE164Digits(CommonPhoneNumberEngine.normalizeToE164(trimmed, region)) }
            } else {
                null
            }

            if (normalizedPartDigits != null) {
                numbers.add(normalizedPartDigits)
                continue
            }

            val rawDigits = trimmed.extractDigits()
            // Primary first number on multi-number contact: use contact.normalizedNumber when primary normalizes to it
            if (index == 0 &&
                contactNormDigits != null &&
                doesPartNormalizeToContactNorm(trimmed, rawDigits, contactNormDigits, contact.detectedRegion)
            ) {
                numbers.add(contactNormDigits)
                continue
            }

            if (rawDigits.length in 8..15) {
                numbers.add(rawDigits)
            }
        }

        if (numbers.isEmpty() && contactNormDigits != null) {
            numbers.add(contactNormDigits)
        }
        return numbers
    }

    /**
     * Builds ordered candidate lookup keys per phone number on the contact (preferring +E.164 digits,
     * then falling back to raw unnormalized digits tagged with isE164 = false).
     */
    private fun extractLookupCandidates(
        contact: LocalContact,
        normalizer: ((String) -> String?)?
    ): List<List<CandidateLookupKey>> {
        val contactNormDigits = extractValidE164Digits(contact.normalizedNumber)

        val groups = ArrayList<List<CandidateLookupKey>>()
        var usedContactNorm = false

        val parts = WhatsAppNameSyncPlanner.splitRawNumbers(contact.rawNumbers)
        for (index in parts.indices) {
            val trimmed = parts[index].stripPostDialOrExtension().trim()
            if (trimmed.isEmpty() || trimmed[0] == '*' || trimmed[0] == '#') continue

            val candidatesByDigits = LinkedHashMap<String, Boolean>(3)
            val rawDigits = trimmed.extractDigits()
            var resolvedPlusDigits: String? = null

            if (trimmed[0] == '+') {
                // Explicit international format: normalize through CommonPhoneNumberEngine to strip redundant trunk 0s
                resolvedPlusDigits = extractValidE164Digits(trimmed)
                if (resolvedPlusDigits != null) {
                    candidatesByDigits[resolvedPlusDigits] = true
                    if (resolvedPlusDigits == contactNormDigits) usedContactNorm = true
                }
            } else if (parts.size == 1 && contactNormDigits != null) {
                // Single-number contact with pre-computed +E.164 normalizedNumber
                candidatesByDigits[contactNormDigits] = true
                usedContactNorm = true
            } else {
                val normalizedPartDigits = if (normalizer != null) {
                    extractValidE164Digits(normalizer.invoke(trimmed))
                        ?: contact.detectedRegion
                            ?.takeIf { it.isNotBlank() && !it.equals("ZZ", ignoreCase = true) }
                            ?.let { region -> extractValidE164Digits(CommonPhoneNumberEngine.normalizeToE164(trimmed, region)) }
                } else {
                    null
                }

                if (normalizedPartDigits != null) {
                    candidatesByDigits[normalizedPartDigits] = true
                    if (normalizedPartDigits == contactNormDigits) usedContactNorm = true
                } else if (contactNormDigits != null &&
                    (index == 0 || !usedContactNorm) &&
                    doesPartNormalizeToContactNorm(trimmed, rawDigits, contactNormDigits, contact.detectedRegion)
                ) {
                    candidatesByDigits[contactNormDigits] = true
                    usedContactNorm = true
                }
            }

            if (rawDigits.length in 8..15 && !candidatesByDigits.containsKey(rawDigits)) {
                candidatesByDigits[rawDigits] = trimmed[0] == '+' && resolvedPlusDigits == null
            }

            if (candidatesByDigits.isNotEmpty()) {
                groups.add(
                    candidatesByDigits.map { (digits, isE164) ->
                        CandidateLookupKey(digits = digits, isE164 = isE164)
                    }
                )
            }
        }

        if (groups.isEmpty() && !usedContactNorm && contactNormDigits != null) {
            groups.add(listOf(CandidateLookupKey(digits = contactNormDigits, isE164 = true)))
        }

        return groups
    }

    private fun extractValidE164Digits(value: String?): String? {
        val trimmed = value?.stripPostDialOrExtension()?.trim() ?: return null
        if (!trimmed.startsWith('+')) return null
        val normalized = CommonPhoneNumberEngine.normalizeToE164(trimmed, "ZZ")
        if (!normalized.startsWith('+')) return null
        return normalized.extractDigits().takeIf { it.length in 8..15 && !it.startsWith('0') }
    }

    private fun doesPartNormalizeToContactNorm(
        dialable: String,
        rawDigits: String,
        contactNormDigits: String,
        detectedRegion: String?
    ): Boolean {
        if (dialable.startsWith('+')) {
            val intlDigits = extractValidE164Digits(dialable) ?: rawDigits
            return intlDigits == contactNormDigits
        }
        if (!detectedRegion.isNullOrBlank() && !detectedRegion.equals("ZZ", ignoreCase = true)) {
            val engineDigits = extractValidE164Digits(
                CommonPhoneNumberEngine.normalizeToE164(dialable, detectedRegion)
            )
            if (engineDigits != null) {
                return engineDigits == contactNormDigits
            }
        }
        if (rawDigits == contactNormDigits) return true
        if (dialable.startsWith("00") && rawDigits.length >= 9) {
            return rawDigits.drop(2) == contactNormDigits
        }
        val strippedSubscriber = when {
            rawDigits.startsWith('0') && rawDigits.length >= 8 -> rawDigits.trimStart('0')
            rawDigits.startsWith('8') && rawDigits.length == 11 && contactNormDigits.startsWith('7') -> rawDigits.drop(1)
            else -> rawDigits
        }
        val ccLen = contactNormDigits.length - strippedSubscriber.length
        return strippedSubscriber.length >= 7 && ccLen in 1..3 && contactNormDigits.endsWith(strippedSubscriber)
    }
}
