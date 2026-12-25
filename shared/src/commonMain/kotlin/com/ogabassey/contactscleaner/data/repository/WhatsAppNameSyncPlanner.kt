package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.Contact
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
        accountGroups: List<AccountGroupSummary> = emptyList()
    ): WhatsAppNameSyncPlan {
        val editableContacts = existingPhoneContacts.filterNot { isReadOnlySyncedAccount(it.accountType) }
        val targetAccount = selectTargetAccount(editableContacts, accountGroups)

        // Index editable device contacts by full digits and national subscriber digits
        val contactsByMatchKey = HashMap<String, MutableList<LocalContact>>()
        for (local in editableContacts) {
            val keys = buildLocalContactMatchKeys(local)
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
                val hasRealSavedName = matchingLocals.any { local ->
                    !WhatsAppContact.isPhoneLikeDisplayName(local.displayName)
                }
                if (hasRealSavedName) {
                    alreadyNamedCount++
                } else {
                    var queuedAny = false
                    for (local in matchingLocals) {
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

    private fun buildLocalContactMatchKeys(local: LocalContact): Set<String> {
        val keys = LinkedHashSet<String>()
        if (!local.normalizedNumber.isNullOrBlank()) {
            addNumberKeys(local.normalizedNumber, keys)
        }
        if (local.rawNumbers.isNotBlank()) {
            val parts = local.rawNumbers.split(',')
            for (part in parts) {
                addNumberKeys(part, keys)
            }
        }
        return keys
    }

    private fun addNumberKeys(rawNumber: String, out: MutableSet<String>) {
        val trimmed = rawNumber.trim()
        if (trimmed.isEmpty()) return
        val digits = trimmed.extractDigits()
        if (digits.length !in 7..15) return

        if (trimmed.startsWith("00") && digits.length >= 9) {
            val intlDigits = digits.drop(2)
            if (intlDigits.length in 7..15) {
                out.add("full:$intlDigits")
            }
            return
        }

        out.add("full:$digits")

        // Index national-format numbers (without '+' or '00') by subscriber digits so e.g. 08031234567 matches +2348031234567
        if (!trimmed.startsWith('+')) {
            if (digits.startsWith('0') && digits.length >= 8) {
                val subscriber = digits.trimStart('0')
                if (subscriber.length in 7..11) {
                    out.add("nat:$subscriber")
                }
            } else if (digits.length == 10) {
                out.add("nat:$digits")
            }
        }
    }

    private fun findMatchingEditableContacts(
        waDigits: String,
        contactsByMatchKey: Map<String, List<LocalContact>>
    ): List<LocalContact> {
        val matchedById = LinkedHashMap<Long, LocalContact>()

        contactsByMatchKey["full:$waDigits"]?.forEach { matchedById[it.id] = it }

        // Check national subscriber suffixes (10, 9, and 8 digits after country code)
        for (subscriberLen in intArrayOf(10, 9, 8)) {
            if (waDigits.length > subscriberLen && waDigits.length - subscriberLen <= 3) {
                val subscriber = waDigits.takeLast(subscriberLen)
                contactsByMatchKey["nat:$subscriber"]?.forEach { matchedById[it.id] = it }
            }
        }

        return matchedById.values.toList()
    }
}
