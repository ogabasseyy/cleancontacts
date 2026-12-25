package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.DuplicateGroup
import com.ogabassey.contactscleaner.domain.model.DuplicateType
import com.ogabassey.contactscleaner.util.decodeRawContactList

object ContactDuplicateMetadataResolver {

    fun apply(
        contacts: List<LocalContact>,
        duplicateDetector: DuplicateDetector,
        ignoredIds: Set<Long> = emptySet()
    ): List<LocalContact> {
        if (contacts.isEmpty()) return contacts

        // Exclude read-only synced accounts (WhatsApp/Telegram) and Safe List contacts BEFORE
        // running DuplicateDetector so synced rows never hijack/poison editable duplicate groups.
        val domainContacts = ArrayList<Contact>(contacts.size)
        for (i in contacts.indices) {
            val entity = contacts[i]
            if (entity.id in ignoredIds) continue
            if (WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(entity.accountType)) continue
            domainContacts.add(entity.toDuplicateContact())
        }

        val duplicateGroups = duplicateDetector.detectDuplicates(domainContacts) +
            duplicateDetector.detectSimilarNameDuplicates(domainContacts)
        val assignments = buildDuplicateAssignments(duplicateGroups)

        // Prevent second list allocation and iteration overhead via map
        val result = ArrayList<LocalContact>(contacts.size)
        for (i in contacts.indices) {
            val contact = contacts[i]
            val isExcluded = contact.id in ignoredIds ||
                WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(contact.accountType)
            val assignment = if (isExcluded) null else assignments[contact.id]
            result.add(
                contact.copy(
                    duplicateType = assignment?.first?.name,
                    matchingKey = if (isExcluded) null else (assignment?.second ?: defaultMatchingKey(contact))
                )
            )
        }
        return result
    }

    internal fun buildDuplicateAssignments(
        groups: List<DuplicateGroup>
    ): Map<Long, Pair<DuplicateType, String>> {
        val assignments = mutableMapOf<Long, Pair<DuplicateType, String>>()

        groups.forEach { group ->
            group.contacts.forEach { contact ->
                val current = assignments[contact.id]
                if (current == null || priorityOf(group.duplicateType) >= priorityOf(current.first)) {
                    assignments[contact.id] = group.duplicateType to group.matchingKey
                }
            }
        }

        return assignments
    }

    /**
     * Resolves a fallback phone/email identity key for cross-account matching when a contact has
     * no duplicate-group assignment. Never falls back to [LocalContact.displayName] so name-only
     * contacts with different or missing numbers never collide across accounts.
     */
    internal fun defaultMatchingKey(contact: LocalContact): String? {
        return contact.normalizedNumber?.trim()?.takeIf { it.isNotEmpty() }
            ?: contact.rawNumbers
                .decodeRawContactList()
                .firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            ?: contact.rawEmails
                .decodeRawContactList()
                .firstOrNull()
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
    }

    private fun priorityOf(type: DuplicateType): Int = when (type) {
        DuplicateType.NUMBER_MATCH -> 4
        DuplicateType.EMAIL_MATCH -> 3
        DuplicateType.NAME_MATCH -> 2
        DuplicateType.SIMILAR_NAME_MATCH -> 1
    }

    private fun LocalContact.toDuplicateContact(): Contact {
        return Contact(
            id = id,
            name = displayName,
            numbers = rawNumbers.decodeRawContactList(),
            emails = rawEmails.decodeRawContactList(),
            normalizedNumber = normalizedNumber,
            isWhatsApp = isWhatsApp,
            isTelegram = isTelegram,
            accountType = accountType,
            accountName = accountName,
            platform_uid = platformUid,
            matchingKey = matchingKey
        )
    }
}
