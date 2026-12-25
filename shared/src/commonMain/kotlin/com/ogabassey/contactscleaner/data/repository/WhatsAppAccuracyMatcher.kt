package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.util.extractDigits

object WhatsAppAccuracyMatcher {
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

        val hasMultipleNumbers = contact.rawNumbers.indexOf(',') >= 0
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

        val checkedMatches = ArrayList<Pair<String, Boolean>>()
        val candidateKeys = extractLookupCandidates(contact, normalizer)
        for (candidateGroup in candidateKeys) {
            val matchedEntry = candidateGroup.firstNotNullOfOrNull { key ->
                results[key]?.let { key to it }
            }
            if (matchedEntry != null) {
                checkedMatches.add(matchedEntry)
            }
        }

        if (checkedMatches.isEmpty()) {
            return contact
        }

        if (checkedMatches.any { it.second }) {
            return contact.copy(isWhatsApp = true)
        }

        // Multi-number safety invariant: if a contact is already marked WhatsApp (e.g. from local
        // ContactsContract or a previously verified sibling number) and a delta/checkpoint slice
        // only checked a subset of its phone numbers, never flip isWhatsApp to false.
        if (contact.isWhatsApp && checkedMatches.size < candidateKeys.size) {
            return contact
        }

        // If Android native ContactsContract already verified a WhatsApp raw contact, do not
        // clobber isWhatsApp=true when every checked number remained in unnormalized local '0...' format.
        if (preserveExistingWhatsAppOnUnnormalizedLocal &&
            contact.isWhatsApp &&
            checkedMatches.all { it.first.startsWith('0') }
        ) {
            return contact
        }

        return contact.copy(isWhatsApp = false)
    }

    fun normalizeResults(results: Map<String, Boolean>): Map<String, Boolean> {
        if (results.isEmpty()) return emptyMap()

        val normalized = LinkedHashMap<String, Boolean>()
        for ((number, hasWhatsApp) in results) {
            val digits = number.extractDigits()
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
        val contactNormDigits = contact.normalizedNumber
            ?.extractDigits()
            ?.takeIf { it.length in 8..15 && !it.startsWith('0') }

        if (contact.rawNumbers.isBlank()) {
            return listOfNotNull(contactNormDigits)
        }

        val numbers = ArrayList<String>()
        val parts = contact.rawNumbers.split(',')
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue

            // Fast path 1: Already explicit international E.164 (+...) -> skip libphonenumber parse
            if (trimmed[0] == '+') {
                val intlDigits = trimmed.extractDigits()
                if (intlDigits.length in 8..15 && !intlDigits.startsWith('0')) {
                    numbers.add(intlDigits)
                    continue
                }
            }

            // Fast path 2: Single number whose E.164 is already known on contact.normalizedNumber
            if (parts.size == 1 && contactNormDigits != null) {
                numbers.add(contactNormDigits)
                continue
            }

            val normalizedPartDigits = normalizer
                ?.invoke(trimmed)
                ?.extractDigits()
                ?.takeIf { it.length in 8..15 && !it.startsWith('0') }

            if (normalizedPartDigits != null) {
                numbers.add(normalizedPartDigits)
                continue
            }

            val rawDigits = trimmed.extractDigits()
            if (rawDigits.length in 8..15) {
                if (rawDigits.startsWith('0') && contactNormDigits != null && parts.size == 1) {
                    numbers.add(contactNormDigits)
                } else {
                    numbers.add(rawDigits)
                }
            }
        }

        if (numbers.isEmpty() && contactNormDigits != null) {
            numbers.add(contactNormDigits)
        }
        return numbers
    }

    /**
     * Builds ordered candidate lookup keys per phone number on the contact (preferring E.164 digits,
     * then falling back to contact.normalizedNumber digits and raw digits).
     */
    private fun extractLookupCandidates(
        contact: LocalContact,
        normalizer: ((String) -> String?)?
    ): List<List<String>> {
        val contactNormDigits = contact.normalizedNumber
            ?.extractDigits()
            ?.takeIf { it.length in 8..15 && !it.startsWith('0') }

        val groups = ArrayList<List<String>>()
        var usedContactNorm = false

        if (contact.rawNumbers.isNotBlank()) {
            val parts = contact.rawNumbers.split(',')
            for (part in parts) {
                val trimmed = part.trim()
                if (trimmed.isEmpty()) continue

                val candidates = LinkedHashSet<String>(3)
                val rawDigits = trimmed.extractDigits()

                if (trimmed[0] == '+') {
                    // Explicit international format: rawDigits is already E.164 digits
                    if (rawDigits.length in 8..15 && !rawDigits.startsWith('0')) {
                        candidates.add(rawDigits)
                        if (rawDigits == contactNormDigits) usedContactNorm = true
                    }
                } else if (parts.size == 1 && contactNormDigits != null) {
                    // Single-number contact with pre-computed E.164 normalizedNumber
                    candidates.add(contactNormDigits)
                    usedContactNorm = true
                } else {
                    val normalizedPartDigits = normalizer
                        ?.invoke(trimmed)
                        ?.extractDigits()
                        ?.takeIf { it.length in 8..15 && !it.startsWith('0') }
                    if (normalizedPartDigits != null) {
                        candidates.add(normalizedPartDigits)
                        if (normalizedPartDigits == contactNormDigits) usedContactNorm = true
                    }
                }

                if (rawDigits.startsWith('0') && contactNormDigits != null && parts.size == 1) {
                    candidates.add(contactNormDigits)
                    usedContactNorm = true
                }
                if (rawDigits.length in 8..15) {
                    candidates.add(rawDigits)
                }

                if (candidates.isNotEmpty()) {
                    groups.add(candidates.toList())
                }
            }
        }

        if (!usedContactNorm && contactNormDigits != null) {
            groups.add(listOf(contactNormDigits))
        }

        return groups
    }
}
