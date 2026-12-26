package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.domain.model.Contact
import kotlin.test.Test
import kotlin.test.assertEquals

class TrashCandidateFilterTest {
    @Test
    fun androidBulkDeleteSkipsMultiAccountEditedAndAlreadyTrashedCardsInsteadOfFailingBatch() {
        val contacts = listOf(
            card(id = 1L, uid = "101:1"), // eligible single-source
            card(id = 2L, uid = null),    // multi-account aggregated raw contacts
            card(id = 3L, uid = "103:1"), // modified externally since scan (live is 103:2)
            card(id = 4L, uid = "104:1"), // already in Trash
            card(id = 5L, uid = "105:4")  // eligible single-source
        )
        val liveTokens = mapOf(
            1L to "101:1",
            3L to "103:2",
            4L to "104:1",
            5L to "105:4"
        )
        val trashed = setOf("104:1")

        val selection = TrashCandidateFilter.filterAndroidCandidates(
            contacts = contacts,
            liveTokensById = liveTokens,
            existingTrashedUids = trashed
        )

        assertEquals(listOf(1L, 5L), selection.eligibleIds)
        assertEquals(3, selection.skippedCount)
    }

    @Test
    fun iosBulkDeleteSkipsMissingDuplicateAndAlreadyTrashedUids() {
        val contacts = listOf(
            card(id = 10L, uid = "ios-10"), // eligible
            card(id = 11L, uid = null),     // missing uid
            card(id = 12L, uid = "ios-12"), // deleted externally
            card(id = 13L, uid = "ios-13"), // already trashed
            card(id = 14L, uid = "ios-10")  // duplicate uid reference
        )

        val selection = TrashCandidateFilter.filterIosCandidates(
            contacts = contacts,
            liveUids = setOf("ios-10"),
            existingTrashedUids = setOf("ios-13")
        )

        assertEquals(listOf(10L), selection.eligibleIds)
        assertEquals(4, selection.skippedCount)
    }

    private fun card(id: Long, uid: String?) = Contact(
        id = id,
        name = "Card $id",
        numbers = listOf("+234803000000$id"),
        normalizedNumber = "+234803000000$id",
        platform_uid = uid
    )
}
