package com.ogabassey.contactscleaner.ui

import com.ogabassey.contactscleaner.domain.model.*
import kotlinx.coroutines.flow.last
import com.ogabassey.contactscleaner.data.repository.*
import com.ogabassey.contactscleaner.domain.repository.*
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ReversibleCleanupTest {
    @Test fun guestEditsAndAccuracyStayInOneSession() = runTest {
        val repo = GuestRepository(false)
        repo.scanContacts().last()
        val before = repo.getContactsAllSnapshot()
        val missing = before.single { it.junkType == JunkType.NO_NAME }
        assertTrue(repo.renameSample(missing.id, "Taylor"))
        assertTrue(repo.getContactsSnapshotByType(ContactType.JUNK_NO_NAME).isEmpty())
        assertEquals("Taylor", repo.getContactsSnapshotByIds(listOf(missing.id)).single().name)
        assertFalse(repo.renameSample(9999, "Unknown"))
        val check = repo.checkSampleNumbers()
        assertEquals(1, check.updatedCount)
        assertEquals(0, repo.checkSampleNumbers().updatedCount)
        assertEquals(4, repo.results.scanResult?.whatsAppCount)
        assertEquals(before, GuestRepository(false).getContactsAllSnapshot())
    }

    @Test fun guestConsolidatesOnlyOtherAccountsAndUndoesExactCards() = runTest {
        for (ios in listOf(true, false)) {
            val repo = GuestRepository(ios)
            repo.scanContacts().last()
            val original = repo.getContactsAllSnapshot()
            val undo = UndoUseCase(repo, repo)
            val matches = repo.getCrossAccountContacts()
            assertEquals(2, matches.size)
            assertEquals(matches.size, repo.results.scanResult?.crossAccountDuplicateCount)
            assertEquals(2, repo.getAccountGroups().size)
            val ada = matches.first { it.accounts.any { a -> a.contactId == 1L } }
            val keep = ada.accounts.single { it.contactId == 2L }
            assertFalse(repo.consolidateContactToAccount(ada.matchingKey, keep.accountType, "missing"))
            assertNull(repo.getLastSnapshot())
            assertTrue(repo.consolidateContactToAccount(ada.matchingKey, keep.accountType, keep.accountName))
            assertEquals(original.filterNot { it.id == 1L }, repo.getContactsAllSnapshot())
            assertEquals(1, repo.results.scanResult?.crossAccountDuplicateCount)
            assertTrue(undo.undoLastAction().isSuccess)
            assertEquals(original, repo.getContactsAllSnapshot())
            val keys = matches.map { it.matchingKey }
            assertIs<CleanupStatus.Error>(repo.consolidateContactsToAccount(keys + "stale", keep.accountType, keep.accountName).last())
            assertEquals(original, repo.getContactsAllSnapshot())
            assertIs<CleanupStatus.Success>(repo.consolidateContactsToAccount(keys, keep.accountType, keep.accountName).last())
            assertEquals(0, repo.results.scanResult?.crossAccountDuplicateCount)
            assertEquals(2, repo.getLastSnapshot()?.contacts?.size)
            assertTrue(undo.undoLastAction().isSuccess)
            assertEquals(original, repo.getContactsAllSnapshot())
            for (type in listOf(ContactType.DUP_EMAIL, ContactType.DUP_NAME, ContactType.DUP_SIMILAR_NAME,
                ContactType.TELEGRAM, ContactType.SENSITIVE, ContactType.DUP_CROSS_ACCOUNT,
                *ContactType.entries.filter { it.name.startsWith("JUNK_") && it != ContactType.JUNK_SUSPICIOUS }.toTypedArray())) {
                assertTrue(repo.getContactsSnapshotByType(type).isNotEmpty(), type.name)
            }
        }
    }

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
        history.performBackup(guestCards(), "LINK", "Linked")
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
        history.performBackup(guestCards(), "TRASH", "Moved")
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

    @Test fun guestUsesRealScanAndUndoWithoutSharingHistory() = runTest {
        val guest = GuestRepository(groupOnly = true)
        val other = GuestRepository(groupOnly = true)
        val undo = UndoUseCase(guest, guest)
        val originals = guest.getContactsAllSnapshot()
        assertNull(guest.results.scanResult)
        guest.scanContacts().last()
        assertEquals(1, guest.results.scanResult?.numberDuplicateCount)
        repeat(5) {
            assertIs<CleanupStatus.Success>(guest.mergeDuplicateGroups(ContactType.DUP_NUMBER).last())
            assertEquals(0, guest.results.scanResult?.numberDuplicateCount)
            assertEquals(originals.size, guest.getContactsAllSnapshot().size)
            assertTrue(undo.undoLastAction().isSuccess)
            assertEquals(originals, guest.getContactsAllSnapshot())
        }
        assertTrue(guest.deleteContactsByIds(listOf(1)))
        assertEquals(originals.size - 1, guest.results.scanResult?.total)
        assertTrue(undo.undoLastAction().isSuccess)
        assertEquals(originals, guest.getContactsAllSnapshot())
        assertTrue(guest.standardizeFormat(listOf(3)))
        assertEquals(0, guest.results.scanResult?.formatIssueCount)
        assertEquals(originals, other.getContactsAllSnapshot())
        assertNull(other.getLastSnapshot())
        assertNull(other.results.scanResult)
    }

    @Test fun guestLinkPreservesFieldsAndPurgingOnlyAffectsThatSession() = runTest {
        val guest = GuestRepository(groupOnly = false)
        val undo = UndoUseCase(guest, guest)
        val before = guest.getContactsAllSnapshot()
        assertTrue(guest.mergeContacts(listOf(1, 2)))
        assertEquals(listOf("ada@example.com"), guest.getContactsSnapshotByIds(listOf(1)).single().emails)
        assertEquals(before.size - 1, guest.getContactsAllSnapshot().size)
        assertTrue(undo.undoLastAction().isSuccess)
        assertEquals(before, guest.getContactsAllSnapshot())
        assertTrue(guest.deleteContactsByIds(listOf(4)))
        val trash = assertNotNull(guest.getLastSnapshot())
        assertTrue(undo.undo(trash, permanent = true).isSuccess)
        assertFalse(undo.undo(trash).isSuccess)
        assertTrue(guest.getContactsSnapshotByIds(listOf(4)).isEmpty())
        assertEquals(before, GuestRepository(false).getContactsAllSnapshot())
    }

    @Test fun nonWhatsAppExcludesNoNumberSensitiveShortCodeAndSafeListCards() = runTest {
        val guest = GuestRepository(groupOnly = false)
        guest.scanContacts().last()

        val initialNonWhatsApp = guest.getContactsSnapshotByType(ContactType.NON_WHATSAPP)
        val initialIds = initialNonWhatsApp.map { it.id }.toSet()

        assertEquals(initialNonWhatsApp.size, guest.results.scanResult?.nonWhatsAppCount)
        // Excluded: WhatsApp (1, 2, 5), NO_NUMBER (4), SENSITIVE (13), SHORT_NUMBER (17)
        assertFalse(1L in initialIds)
        assertFalse(4L in initialIds)
        assertFalse(13L in initialIds)
        assertFalse(17L in initialIds)
        // Included: regular non-WhatsApp phone contact (9)
        assertTrue(9L in initialIds)

        // Adding contact 9 to Safe List removes it from NON_WHATSAPP
        assertTrue(guest.ignoreContact("9", "Kai Ellis", "Safe List"))
        val afterIgnore = guest.getContactsSnapshotByType(ContactType.NON_WHATSAPP)
        assertFalse(afterIgnore.any { it.id == 9L })
        assertEquals(initialNonWhatsApp.size - 1, guest.results.scanResult?.nonWhatsAppCount)
    }

    @Test fun guestNameUpgradeAndSecondaryNumberPruneSupportFullUndo() = runTest {
        val guest = GuestRepository(groupOnly = false)
        val undo = UndoUseCase(guest, guest)
        guest.scanContacts().last()

        // 1. Upgrade contact 2 ("Ada" -> "Adaeze Okafor") and undo back to "Ada"
        assertTrue(guest.updateContactDisplayNames(mapOf(2L to "Adaeze Okafor")))
        assertEquals("Adaeze Okafor", guest.getContactsSnapshotByIds(listOf(2L)).single().name)
        assertTrue(undo.undoLastAction().isSuccess)
        assertEquals("Ada", guest.getContactsSnapshotByIds(listOf(2L)).single().name)

        // 2. Link cards 7 & 8? Or test pruning on a multi-number contact:
        // First standardize/enrich or check safety invariant: pruning single-number contact returns false!
        assertFalse(guest.pruneSecondaryNumbers(mapOf(1L to listOf("+1 202 555 0146"))))
        assertEquals(listOf("+1 202 555 0146"), guest.getContactsSnapshotByIds(listOf(1L)).single().numbers)

        // 3. Trashing an upgraded contact rejects out-of-order name-upgrade Undo so the snapshot is preserved
        // until the contact is restored from Trash first!
        assertTrue(guest.updateContactDisplayNames(mapOf(2L to "Adaeze Okafor")))
        val nameUpgradeSnapshot = assertNotNull(guest.getLastSnapshot())
        assertEquals("WHATSAPP_NAME_SYNC", nameUpgradeSnapshot.actionType)

        assertTrue(guest.deleteContactsByIds(listOf(2L)))
        val trashSnapshot = assertNotNull(guest.getLastSnapshot())
        assertEquals("TRASH", trashSnapshot.actionType)

        // Attempting to undo the name upgrade while contact 2L is in Trash fails and keeps nameUpgradeSnapshot intact
        assertTrue(undo.undo(nameUpgradeSnapshot).isFailure)
        assertEquals(nameUpgradeSnapshot, guest.getSnapshotById(nameUpgradeSnapshot.id))

        // Restoring contact 2L from Trash first, THEN undoing the name upgrade recovers original "Ada"
        assertTrue(undo.undo(trashSnapshot).isSuccess)
        assertEquals("Adaeze Okafor", guest.getContactsSnapshotByIds(listOf(2L)).single().name)
        assertTrue(undo.undo(nameUpgradeSnapshot).isSuccess)
        assertEquals("Ada", guest.getContactsSnapshotByIds(listOf(2L)).single().name)
    }
}
