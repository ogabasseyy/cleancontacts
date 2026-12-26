package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.domain.model.Contact

data class TrashCandidateSelection(
    val eligibleIds: List<Long>,
    val skippedCount: Int
)

object TrashCandidateFilter {
    /**
     * Filters bulk cleanup candidates on Android to single-source cards whose scanned
     * `platform_uid` matches the live provider `trashTokens` and is not already in Trash.
     */
    fun filterAndroidCandidates(
        contacts: List<Contact>,
        liveTokensById: Map<Long, String>,
        existingTrashedUids: Set<String>
    ): TrashCandidateSelection {
        val eligibleIds = LinkedHashSet<Long>()
        for (card in contacts) {
            val uid = card.platform_uid
            if (!uid.isNullOrBlank() &&
                uid == liveTokensById[card.id] &&
                uid !in existingTrashedUids
            ) {
                eligibleIds.add(card.id)
            }
        }
        val list = eligibleIds.toList()
        return TrashCandidateSelection(
            eligibleIds = list,
            skippedCount = (contacts.size - list.size).coerceAtLeast(0)
        )
    }

    /**
     * Filters bulk cleanup candidates on iOS to unique non-blank UIDs still live in CNContactStore
     * and not already in Trash.
     */
    fun filterIosCandidates(
        contacts: List<Contact>,
        liveUids: Set<String>,
        existingTrashedUids: Set<String>
    ): TrashCandidateSelection {
        val seenUids = HashSet<String>()
        val eligibleIds = LinkedHashSet<Long>()
        for (card in contacts) {
            val uid = card.platform_uid
            if (!uid.isNullOrBlank() &&
                uid !in existingTrashedUids &&
                uid in liveUids &&
                seenUids.add(uid)
            ) {
                eligibleIds.add(card.id)
            }
        }
        val list = eligibleIds.toList()
        return TrashCandidateSelection(
            eligibleIds = list,
            skippedCount = (contacts.size - list.size).coerceAtLeast(0)
        )
    }
}
