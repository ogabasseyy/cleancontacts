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
        val assignments = LinkedHashMap<Long, Pair<DuplicateType, String>>()
        val groupCounts = HashMap<Pair<DuplicateType, String>, Int>()

        groups.forEach { group ->
            val targetGroup = group.duplicateType to group.matchingKey
            val targetPriority = priorityOf(group.duplicateType)
            val distinctContacts = group.contacts.distinctBy { it.id }
            if (distinctContacts.size < 2) return@forEach

            val tentativeCounts = HashMap<Pair<DuplicateType, String>, Int>()
            val eligibleIds = ArrayList<Long>(distinctContacts.size)
            var existingInTarget = groupCounts[targetGroup] ?: 0

            for (contact in distinctContacts) {
                val current = assignments[contact.id]
                when {
                    current == null -> eligibleIds.add(contact.id)
                    current == targetGroup -> Unit
                    targetPriority > priorityOf(current.first) -> {
                        val remaining = (tentativeCounts[current] ?: groupCounts[current] ?: 0) - 1
                        tentativeCounts[current] = remaining
                        eligibleIds.add(contact.id)
                    }
                    targetPriority == priorityOf(current.first) -> {
                        val currentSize = tentativeCounts[current] ?: groupCounts[current] ?: 0
                        if (currentSize > 2) {
                            tentativeCounts[current] = currentSize - 1
                            eligibleIds.add(contact.id)
                        }
                    }
                }
            }

            if (existingInTarget + eligibleIds.size >= 2) {
                for (contactId in eligibleIds) {
                    val previous = assignments.put(contactId, targetGroup)
                    if (previous != null && previous != targetGroup) {
                        val updatedPrev = (groupCounts[previous] ?: 1) - 1
                        if (updatedPrev <= 0) {
                            groupCounts.remove(previous)
                        } else {
                            groupCounts[previous] = updatedPrev
                        }
                    }
                    existingInTarget++
                }
                groupCounts[targetGroup] = existingInTarget
            }
        }

        // Remove any singleton remnants left behind if a higher-priority group stole a member
        val iterator = assignments.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if ((groupCounts[entry.value] ?: 0) < 2) {
                iterator.remove()
            }
        }

        return assignments
    }

    /**
     * Resolves a fallback phone/email identity key for cross-account matching when a contact has
     * no duplicate-group assignment. Never falls back to [LocalContact.displayName] so name-only
     * contacts with different or missing numbers never collide across accounts.
     */
    fun defaultMatchingKey(contact: LocalContact): String? {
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
