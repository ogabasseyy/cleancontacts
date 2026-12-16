package com.ogabassey.contactscleaner.ui

import com.ogabassey.contactscleaner.domain.model.*
import com.ogabassey.contactscleaner.ui.dashboard.*
import com.ogabassey.contactscleaner.data.repository.*
import com.ogabassey.contactscleaner.domain.repository.*
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ReversibleCleanupTest {
    @Test fun undoNeverReinsertsLinksOrReplaysAnOldAction() = runTest {
        val history = MockBackupRepository()
        var allowed = false
        var calls = 0
        val repo = object : ContactRepository by MockContactRepository() {
            override suspend fun restoreContacts(contacts: List<Contact>): Boolean = error("Unexpected insertion")
            override suspend fun undoLink(snapshot: Snapshot): Boolean {
                calls++
                return allowed
            }
        }
        val undo = UndoUseCase(history, repo)
        history.performBackup(GuestBook().cards, "LINK", "Linked")
        val snapshot = assertNotNull(history.getLastSnapshot())
        assertTrue(undo.undo(snapshot).isFailure)
        assertEquals(snapshot, history.getLastSnapshot())
        allowed = true
        assertTrue(undo.undoLastAction().isSuccess)
        assertTrue(undo.undo(snapshot).isFailure)
        assertEquals(2, calls)
        assertTrue(undo.undo(assertNotNull(history.getSnapshotById(2))).isFailure)
        assertFalse(undo.hasPendingUndoFor(assertNotNull(history.getSnapshotById(2))))
    }

    @Test fun allTrashVersionsAndOriginalDialPausesSurvive() {
        val original = Contact(7, "Test", listOf("+12025550118,123"), normalizedNumber = null, platform_uid = "uid")
        val indexed = original.copy(numbers = listOf("+12025550118", "123"))
        assertEquals(listOf(original), liveTrashCards(listOf(indexed), listOf(original)))
        assertNull(liveTrashCards(listOf(indexed), emptyList()))
        assertNull(liveTrashCards(listOf(indexed), listOf(original.copy(platform_uid = "other"))))
        val versions = trashVersions(listOf(original.copy(platform_uid = "9:2"), original.copy(platform_uid = "9:1")))
        assertTrue((7L to "9:2") in versions)
        assertTrue((7L to "9:1") in versions)
        assertFalse((7L to "9:3") in versions)
    }

    @Test fun trashUndoNeverDeletesAndFailedPurgeKeepsTheJournal() = runTest {
        val history = MockBackupRepository()
        var deletes = 0
        val repo = object : ContactRepository by MockContactRepository() {
            override suspend fun refreshAfterTrash() = true
            override suspend fun permanentlyDelete(snapshot: Snapshot): Boolean {
                deletes++
                return false
            }
        }
        val undo = UndoUseCase(history, repo)
        history.performBackup(GuestBook().cards, "TRASH", "Moved")
        val snapshot = assertNotNull(history.getLastSnapshot())
        assertTrue(undo.undo(snapshot, permanent = true).isFailure)
        assertEquals(snapshot, history.getLastSnapshot())
        assertTrue(undo.undo(snapshot).isSuccess)
        assertTrue(undo.undo(snapshot, permanent = true).isFailure)
        assertEquals(1, deletes)
        assertFalse(undo.hasPendingUndoFor(snapshot))
    }

    @Test fun rejectsPartialAmbiguousAndOverlappingGroups() {
        val rows = mapOf(1L to listOf(10L), 2L to listOf(20L))
        assertEquals(listOf(10L,20L), singleRawIds(listOf(1L,2L), rows))
        assertNull(singleRawIds(listOf(1L,2L,3L), rows))
        assertNull(singleRawIds(listOf(1L,1L), rows))
        assertNull(singleRawIds(listOf(1L,2L), rows + (2L to listOf(20L,30L))))
        assertNull(singleRawIds(listOf(1L,2L), rows + (2L to listOf(10L))))
    }

    @Test fun onlyCompleteUnchangedGroupsAreHidden() {
        val saved = listOf(setOf("a","b"))
        assertEquals(setOf("a","b"), groupedIds(saved, listOf(listOf("b","a"))))
        assertTrue(groupedIds(saved, listOf(listOf("a","c"))).isEmpty())
        assertTrue(groupedIds(saved, listOf(listOf("a","b","c"))).isEmpty())
        assertTrue(groupedIds(saved, listOf(listOf("a",null))).isEmpty())
    }

    @Test fun guestCanRepeatAndReverseEveryOperation() {
        val initial = GuestBook()
        repeat(8) {
            val cleaned = initial.link().format().remove()
            assertEquals(2, cleaned.cards.size)
            assertEquals(listOf("ada@example.com"), cleaned.cards.first().emails)
            assertEquals(initial, cleaned.undo().undo().undo())
        }
    }
}
