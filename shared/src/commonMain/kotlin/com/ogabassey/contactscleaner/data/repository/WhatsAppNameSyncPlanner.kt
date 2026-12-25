package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.platform.CommonPhoneNumberEngine
import com.ogabassey.contactscleaner.util.extractDigits

data class TargetContactAccount(
    val accountType: String?,
    val accountName: String?
) {
    val displayLabel: String
        get() = when {
            accountType?.contains("google", ignoreCase = true) == true && !accountName.isNullOrBlank() ->
                "Google ($accountName)"
            !accountName.isNullOrBlank() -> accountName
            !accountType.isNullOrBlank() -> accountType
            else -> "Device Contacts"
        }

    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "TargetContactAccount(accountType=$accountType, accountName=***REDACTED***)"
    }
}

data class WhatsAppNameSyncPlan(
    val newContactsToSave: List<Contact>,
    val existingContactsToRename: Map<Long, String>,
    val previewContacts: List<WhatsAppContact>,
    val alreadyNamedCount: Int,
    val missingWhatsAppNameCount: Int,
    val targetAccount: TargetContactAccount
) {
    val newCount: Int get() = newContactsToSave.size
    val renameCount: Int get() = existingContactsToRename.size
    val totalActionableCount: Int get() = newContactsToSave.size + existingContactsToRename.size

    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WhatsAppNameSyncPlan(newCount=$newCount, renameCount=$renameCount, previewCount=${previewContacts.size}, alreadyNamedCount=$alreadyNamedCount, missingWhatsAppNameCount=$missingWhatsAppNameCount, targetAccount=$targetAccount, newContactsToSave=[***REDACTED***], existingContactsToRename={***REDACTED***})"
    }
}

/**
 * Plans non-destructive synchronization of WhatsApp profile/business names into device contacts:
 * 1. Brand-new unsaved WhatsApp numbers with a real WhatsApp name -> inserted as new contacts.
 * 2. Existing device contacts saved only as a phone number (or blank name) -> renamed in-place.
 * 3. Existing device contacts that already have a real name -> left untouched.
 */
object WhatsAppNameSyncPlanner {

    fun plan(
        whatsAppContacts: List<WhatsAppContact>,
        existingPhoneContacts: List<LocalContact>,
        accountGroups: List<AccountGroupSummary> = emptyList(),
        ignoredContactIds: Set<Long> = emptySet(),
        defaultRegion: String = "US"
    ): WhatsAppNameSyncPlan {
        val editableContacts = existingPhoneContacts.filterNot { isReadOnlySyncedAccount(it.accountType) }
        val nonIgnoredEditable = editableContacts.filterNot { it.id in ignoredContactIds }
        val targetAccount = selectTargetAccount(nonIgnoredEditable.ifEmpty { editableContacts }, accountGroups)

        // Index ALL editable device contacts (including ignored/sensitive) so existing contacts
        // on the Safe List or flagged Sensitive are never duplicated as brand-new unsaved contacts.
        val contactsByMatchKey = HashMap<String, MutableList<LocalContact>>()
        for (local in editableContacts) {
            val keys = buildLocalContactMatchKeys(local, defaultRegion)
            for (key in keys) {
                contactsByMatchKey.getOrPut(key) { ArrayList() }.add(local)
            }
        }

        val newContactsToSave = ArrayList<Contact>()
        val existingContactsToRename = LinkedHashMap<Long, String>()
        val previewContacts = ArrayList<WhatsAppContact>()
        var alreadyNamedCount = 0
        var missingWhatsAppNameCount = 0
        val processedPhoneDigits = HashSet<String>()

        for (waContact in whatsAppContacts) {
            val waDigits = waContact.phoneNumber.extractDigits()
            if (waDigits.length !in 7..15) continue
            if (!processedPhoneDigits.add(waDigits)) continue

            val waName = waContact.preferredWhatsAppName
            if (waName == null) {
                missingWhatsAppNameCount++
                continue
            }

            val matchingLocals = findMatchingEditableContacts(waDigits, contactsByMatchKey)
            if (matchingLocals.isEmpty()) {
                val emails = waContact.businessProfile?.email
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let(::listOf)
                    ?: emptyList()

                newContactsToSave.add(
                    Contact(
                        id = 0L,
                        name = waName,
                        numbers = listOf(waContact.phoneNumber),
                        emails = emails,
                        normalizedNumber = waContact.phoneNumber,
                        isWhatsApp = true,
                        accountType = targetAccount.accountType,
                        accountName = targetAccount.accountName
                    )
                )
                previewContacts.add(waContact)
            } else {
                // If every matching device contact is ignored, leave it completely untouched
                if (matchingLocals.all { it.id in ignoredContactIds }) {
                    continue
                }

                val hasRealSavedName = matchingLocals.any { local ->
                    !WhatsAppContact.isPhoneLikeDisplayName(local.displayName)
                }
                if (hasRealSavedName) {
                    alreadyNamedCount++
                } else {
                    var queuedAny = false
                    for (local in matchingLocals) {
                        if (local.id in ignoredContactIds || local.isSensitive) continue
                        if (!existingContactsToRename.containsKey(local.id)) {
                            existingContactsToRename[local.id] = waName
                            queuedAny = true
                        }
                    }
                    if (queuedAny) {
                        previewContacts.add(waContact)
                    }
                }
            }
        }

        return WhatsAppNameSyncPlan(
            newContactsToSave = newContactsToSave,
            existingContactsToRename = existingContactsToRename,
            previewContacts = previewContacts,
            alreadyNamedCount = alreadyNamedCount,
            missingWhatsAppNameCount = missingWhatsAppNameCount,
            targetAccount = targetAccount
        )
    }

    fun selectTargetAccount(
        editableContacts: List<LocalContact>,
        accountGroups: List<AccountGroupSummary> = emptyList()
    ): TargetContactAccount {
        // 1. Dominant Google account from account summary
        val googleGroup = accountGroups
            .filter {
                !isReadOnlySyncedAccount(it.accountType) &&
                    it.accountType?.contains("google", ignoreCase = true) == true &&
                    !it.accountName.isNullOrBlank()
            }
            .maxByOrNull { it.count }
        if (googleGroup != null) {
            return TargetContactAccount(googleGroup.accountType, googleGroup.accountName)
        }

        // 2. Google account from existing contacts
        val googleContact = editableContacts.firstOrNull {
            it.accountType?.contains("google", ignoreCase = true) == true && !it.accountName.isNullOrBlank()
        }
        if (googleContact != null) {
            return TargetContactAccount(googleContact.accountType, googleContact.accountName)
        }

        // 3. Dominant editable non-local account from summary
        val syncableGroup = accountGroups
            .filter { !isReadOnlySyncedAccount(it.accountType) && !it.accountType.isNullOrBlank() }
            .maxByOrNull { it.count }
        if (syncableGroup != null) {
            return TargetContactAccount(syncableGroup.accountType, syncableGroup.accountName)
        }

        return TargetContactAccount(null, null)
    }

    internal fun isReadOnlySyncedAccount(accountType: String?): Boolean {
        if (accountType.isNullOrBlank()) return false
        return accountType.contains("whatsapp", ignoreCase = true) ||
            accountType.contains("telegram", ignoreCase = true)
    }

    /**
     * Splits [rawNumbers] into distinct phone number entries.
     * - When newline-encoded (`'\n' in rawNumbers`), splits strictly on `'\n'` so commas inside
     *   individual phone numbers are preserved as DTMF dialer pauses.
     * - For legacy comma-separated strings without `'\n'`, keeps `< 7`-digit, `#`/`*`, or
     *   unspaced `<= 7`-digit non-`+` dial-pause/PIN suffixes attached to the preceding number
     *   (so `"+1 (202) 555-0146,8887777"` and `"+1 (202) 555-0146,102#"` remain single numbers).
     */
    internal fun splitRawNumbers(rawNumbers: String): List<String> {
        if (rawNumbers.isBlank()) return emptyList()
        if ('\n' in rawNumbers) {
            return rawNumbers
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        val rawSegments = rawNumbers.split(',')
        if (rawSegments.size <= 1) {
            val single = rawNumbers.trim()
            return if (single.isNotEmpty()) listOf(single) else emptyList()
        }

        val result = ArrayList<String>(rawSegments.size)
        for (segment in rawSegments) {
            val trimmed = segment.trim()
            if (result.isEmpty()) {
                if (trimmed.isNotEmpty()) {
                    result.add(trimmed)
                }
                continue
            }

            val prevHasDialableNumber = extractNetworkDialablePortion(result.last()).extractDigits().length >= 7
            if (trimmed.isEmpty()) {
                if (prevHasDialableNumber) {
                    result[result.lastIndex] = "${result.last()},"
                }
                continue
            }

            val digits = trimmed.extractDigits()
            val hasLeadingWhitespace = segment.isNotEmpty() && segment[0].isWhitespace()
            val isDialPauseSuffix = prevHasDialableNumber && (
                digits.length < 7 ||
                    '#' in trimmed ||
                    '*' in trimmed ||
                    (!hasLeadingWhitespace && !trimmed.startsWith('+') && !trimmed.startsWith("00") && digits.length <= 7)
                )

            if (isDialPauseSuffix) {
                result[result.lastIndex] = "${result.last()},$segment".trim()
            } else {
                result.add(trimmed)
            }
        }
        return result
    }

    /**
     * Strips any post-connect DTMF pause/wait extension or conference PIN suffix
     * (after `,` or `;`) once a single phone number entry has been isolated.
     */
    internal fun extractNetworkDialablePortion(singleRawNumber: String): String {
        val trimmed = singleRawNumber.trim()
        val pauseIndex = trimmed.indexOfFirst { it == ',' || it == ';' }
        if (pauseIndex <= 0) return trimmed
        val prefix = trimmed.substring(0, pauseIndex).trim()
        return if (prefix.extractDigits().length >= 7) prefix else trimmed
    }

    internal fun resolveEffectiveRegion(local: LocalContact, defaultRegion: String): String {
        val detected = local.detectedRegion?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals("ZZ", ignoreCase = true)
        }
        return detected ?: defaultRegion.trim().ifEmpty { "US" }
    }

    internal fun buildLocalContactMatchKeys(
        local: LocalContact,
        defaultRegion: String = "US"
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        val effectiveRegion = resolveEffectiveRegion(local, defaultRegion)
        if (!local.normalizedNumber.isNullOrBlank()) {
            addRegionAwareNumberKeys(local.normalizedNumber, effectiveRegion, keys)
        }
        if (local.rawNumbers.isNotBlank()) {
            val parts = splitRawNumbers(local.rawNumbers)
            for (part in parts) {
                addRegionAwareNumberKeys(part, effectiveRegion, keys)
            }
        }
        return keys
    }

    internal fun addRegionAwareNumberKeys(
        rawNumber: String,
        effectiveRegion: String,
        out: MutableSet<String>
    ) {
        val dialable = extractNetworkDialablePortion(rawNumber)
        if (dialable.isEmpty() || dialable.startsWith('*') || dialable.startsWith('#')) return
        val digits = dialable.extractDigits()
        if (digits.length !in 7..15) return

        // Handle explicit 00 ITU international dialing prefix on any device region (including US/CA)
        if (dialable.startsWith("00") && digits.length >= 9) {
            val intlDigits = digits.drop(2)
            if (intlDigits.length in 7..15 && CommonPhoneNumberEngine.isValidNumber("+$intlDigits", "ZZ")) {
                out.add("full:$intlDigits")
                return
            }
        }

        val normalized = CommonPhoneNumberEngine.normalizeToE164(dialable, effectiveRegion)
        if (normalized.startsWith("+")) {
            val e164Digits = normalized.extractDigits()
            if (e164Digits.length in 7..15) {
                out.add("full:$e164Digits")
                return
            }
        }

        out.add("full:$digits")

        // Only fall back to non-NANP nat: matching when normalizeToE164 did not produce '+',
        // and never emit nat: keys for explicit '+' numbers.
        if (!dialable.startsWith('+')) {
            if (digits.startsWith('0') && digits.length >= 8) {
                val subscriber = digits.trimStart('0')
                if (subscriber.length in 7..11) {
                    out.add("nat:$subscriber")
                }
            } else if (!CommonPhoneNumberEngine.isNanpRegion(effectiveRegion) && digits.length == 10) {
                out.add("nat:$digits")
            }
        }
    }

    internal fun findMatchingEditableContacts(
        waDigits: String,
        contactsByMatchKey: Map<String, List<LocalContact>>
    ): List<LocalContact> {
        val matchedById = LinkedHashMap<Long, LocalContact>()

        contactsByMatchKey["full:$waDigits"]?.forEach { matchedById[it.id] = it }

        // Never match a local trunk-'0' / nat: fallback number against a +1 NANP WhatsApp number.
        if (!waDigits.startsWith('1')) {
            for (subscriberLen in intArrayOf(10, 9, 8)) {
                if (waDigits.length > subscriberLen && waDigits.length - subscriberLen <= 3) {
                    val subscriber = waDigits.takeLast(subscriberLen)
                    contactsByMatchKey["nat:$subscriber"]?.forEach { matchedById[it.id] = it }
                }
            }
        }

        return matchedById.values.toList()
    }

    internal fun matchesWaDigits(
        waDigits: String,
        contactKeys: Set<String>
    ): Boolean {
        if (contactKeys.isEmpty()) return false
        if ("full:$waDigits" in contactKeys) return true
        if (!waDigits.startsWith('1')) {
            for (subscriberLen in intArrayOf(10, 9, 8)) {
                if (waDigits.length > subscriberLen && waDigits.length - subscriberLen <= 3) {
                    if ("nat:${waDigits.takeLast(subscriberLen)}" in contactKeys) {
                        return true
                    }
                }
            }
        }
        return false
    }
}
