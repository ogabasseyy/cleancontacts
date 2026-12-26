package com.ogabassey.contactscleaner

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.repository.ContactDuplicateMetadataResolver
import com.ogabassey.contactscleaner.data.repository.WhatsAppAccuracyMatcher
import com.ogabassey.contactscleaner.data.repository.WhatsAppCloudSuitePlanner
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.JunkType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import com.ogabassey.contactscleaner.platform.RegionProvider
import com.ogabassey.contactscleaner.platform.TextAnalyzer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NeonAegisAuditRegressionTest {

    private fun sampleEntity(
        id: Long,
        displayName: String?,
        rawNumbers: String,
        normalizedNumber: String? = null,
        isWhatsApp: Boolean = false,
        accountType: String? = "com.google",
        accountName: String? = "user@gmail.com"
    ) = LocalContact(
        id = id,
        displayName = displayName,
        normalizedNumber = normalizedNumber,
        rawNumbers = rawNumbers,
        rawEmails = "",
        isWhatsApp = isWhatsApp,
        isTelegram = false,
        accountType = accountType,
        accountName = accountName,
        isJunk = false,
        junkType = null,
        duplicateType = null,
        isFormatIssue = false,
        detectedRegion = "US",
        isSensitive = false,
        lastSynced = 1_700_000_000_000L
    )

    @Test
    fun `ScanResult totalIssues does not double count fancyFontCount`() {
        val result = ScanResult(
            total = 25,
            junkCount = 10,
            fancyFontCount = 4,
            duplicateCount = 3,
            formatIssueCount = 2,
            sensitiveCount = 1
        )
        assertEquals(16, result.totalIssues)
    }

    @Test
    fun `WhatsAppAccuracyMatcher preserves isWhatsApp true on partial delta checks`() {
        val multiNumberContact = sampleEntity(
            id = 1L,
            displayName = "Chidi",
            rawNumbers = "+2348031112222,+2348093334444",
            normalizedNumber = "+2348031112222",
            isWhatsApp = true
        )
        // Partial delta map only checked the secondary dead number and returned false
        val deltaOnlySecondary = WhatsAppAccuracyMatcher.normalizeResults(
            mapOf("+2348093334444" to false)
        )

        val updated = WhatsAppAccuracyMatcher.applyResults(
            contact = multiNumberContact,
            results = deltaOnlySecondary,
            normalizer = { it }
        )
        assertTrue(updated.isWhatsApp, "Partial delta check must not downgrade existing WhatsApp contact")
    }

    @Test
    fun `WhatsAppCloudSuitePlanner avoids NANP national suffix collisions across different area codes`() {
        // +1 202 555 0146 vs +1 302 555 0146 share the same last 9 digits (025550146),
        // which must NEVER collide via national-suffix matching.
        val dcContact = sampleEntity(
            id = 10L,
            displayName = "Customer 1",
            rawNumbers = "+12025550146",
            normalizedNumber = "+12025550146",
            isWhatsApp = false
        )
        val delawareWhatsApp = listOf(
            WhatsAppContact(
                jid = "13025550146@s.whatsapp.net",
                phoneNumber = "+13025550146",
                pushName = "Delaware Shop"
            )
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = delawareWhatsApp,
            existingPhoneContacts = listOf(dcContact)
        )
        assertTrue(plan.nicknameUpgrades.isEmpty())
    }

    @Test
    fun `WhatsAppCloudSuitePlanner retains duplicate formatted inactive secondary variants`() {
        val multiFormatContact = sampleEntity(
            id = 20L,
            displayName = "Tunde",
            rawNumbers = "+2348031234567, 0809 555 0000, +2348095550000",
            normalizedNumber = "+2348031234567",
            isWhatsApp = true
        )
        val waContacts = listOf(
            WhatsAppContact(
                jid = "2348031234567@s.whatsapp.net",
                phoneNumber = "+2348031234567",
                pushName = "Tunde Bakare"
            )
        )

        val plan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = waContacts,
            existingPhoneContacts = listOf(multiFormatContact),
            cachedWhatsAppResults = mapOf(
                "2348031234567" to true,
                "2348095550000" to false
            )
        )

        assertEquals(1, plan.deadSecondaryNumbers.size)
        val candidate = plan.deadSecondaryNumbers.single()
        assertEquals(listOf("0809 555 0000", "+2348095550000"), candidate.inactiveNumbersToRemove)
        assertTrue(candidate.verifiedInactiveByCloudCheck)
    }

    @Test
    fun `ContactDuplicateMetadataResolver excludes read-only messenger accounts and ignoredIds`() {
        val detector = DuplicateDetector(
            phoneNumberHandler = PhoneNumberHandler(),
            regionProvider = object : RegionProvider {
                override fun getRegionIso(): String = "US"
                override fun getDisplayCountry(regionCode: String): String = "United States"
            }
        )

        val googleContact = sampleEntity(
            id = 1L,
            displayName = "Ada Okafor",
            rawNumbers = "+12025550146",
            normalizedNumber = "+12025550146",
            accountType = "com.google"
        )
        val whatsAppSyncedCopy = sampleEntity(
            id = 2L,
            displayName = "Ada Okafor",
            rawNumbers = "+12025550146",
            normalizedNumber = "+12025550146",
            accountType = "com.whatsapp"
        )
        val ignoredDuplicateCopy = sampleEntity(
            id = 3L,
            displayName = "Ada Okafor",
            rawNumbers = "+12025550146",
            normalizedNumber = "+12025550146",
            accountType = "com.google"
        )

        val resolved = ContactDuplicateMetadataResolver.apply(
            contacts = listOf(googleContact, whatsAppSyncedCopy, ignoredDuplicateCopy),
            duplicateDetector = detector,
            ignoredIds = setOf(3L)
        )

        assertNull(resolved.first { it.id == 1L }.duplicateType)
        assertNull(resolved.first { it.id == 2L }.duplicateType)
        assertNull(resolved.first { it.id == 3L }.duplicateType)
    }

    @Test
    fun `JunkDetector permits dialer pause and extension chars while catching alpha and fullwidth fonts`() {
        val detector = JunkDetector(TextAnalyzer())

        assertNull(detector.getJunkType("Office Reception", "+1 (202) 555-0146,102#"))
        assertNull(detector.getJunkType("Dot Separated", "202.555.0146"))
        assertEquals(JunkType.INVALID_CHAR, detector.getJunkType("Bad Number", "202-555-ABCD"))
        assertEquals(JunkType.FANCY_FONT_NAME, detector.getJunkType("Ｊｏｈｎ １２３", "+12025550146"))
    }

    private fun runSuspendTest(block: suspend () -> Unit) {
        var failure: Throwable? = null
        var completed = false
        block.startCoroutine(
            Continuation(EmptyCoroutineContext) { outcome ->
                completed = true
                failure = outcome.exceptionOrNull()
            }
        )
        failure?.let { throw it }
        assertTrue(completed, "Expected synchronous test coroutine to complete")
    }

    @Test
    fun `UndoUseCase skips non-undoable audit entries when finding latest undoable action`() = runSuspendTest {
        val undoableTrash = Snapshot(
            id = 1,
            contacts = listOf(Contact(id = 10L, name = "Restorable", numbers = listOf("+12025550146"), normalizedNumber = "+12025550146")),
            actionType = "TRASH",
            description = "Moved 1 to Trash",
            timestamp = 100L
        )
        val nonUndoableFormat = Snapshot(
            id = 2,
            contacts = listOf(Contact(id = 11L, name = "Formatted", numbers = listOf("+12025550147"), normalizedNumber = "+12025550147")),
            actionType = "FORMAT",
            description = "Standardized 1 number",
            timestamp = 200L
        )

        val snapshots = MutableStateFlow(listOf(nonUndoableFormat, undoableTrash))
        val backupRepo = object : BackupRepository {
            override suspend fun performBackup(contacts: List<Contact>, actionType: String, description: String) = Unit
            override suspend fun getLastSnapshot(): Snapshot? = snapshots.value.firstOrNull()
            override suspend fun getSnapshotById(id: Int): Snapshot? = snapshots.value.find { it.id == id }
            override fun getAllSnapshots(): Flow<List<Snapshot>> = snapshots
            override suspend fun clearLastSnapshot(id: Int) {
                snapshots.value = snapshots.value.filterNot { it.id == id }
            }
            override suspend fun cleanupOldSnapshots() = Unit
        }
        val contactRepo = object : ContactRepository {
            override suspend fun refreshAfterTrash(): Boolean = true
            override fun getContactsFlow(type: ContactType): Flow<List<Contact>> = emptyFlow()
            override suspend fun scanContacts(): Flow<ScanStatus> = emptyFlow()
            override suspend fun deleteContacts(contacts: List<Contact>): Result<Unit> = Result.success(Unit)
            override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = true
            override suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus> = emptyFlow()
            override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean = true
            override suspend fun saveContacts(contacts: List<Contact>): Boolean = true
            override suspend fun getDuplicateGroups(type: ContactType) = emptyList<com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary>()
            override suspend fun getAccountGroups() = emptyList<com.ogabassey.contactscleaner.domain.model.AccountGroupSummary>()
            override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> = emptyList()
            override suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus> = emptyFlow()
            override suspend fun standardizeFormat(ids: List<Long>): Boolean = true
            override suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus> = emptyFlow()
            override suspend fun getContactsAllSnapshot(): List<Contact> = emptyList()
            override suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact> = emptyList()
            override suspend fun getContactsSnapshotByType(type: ContactType): List<Contact> = emptyList()
            override suspend fun updateScanResultSummary() = Unit
            override suspend fun restoreContacts(contacts: List<Contact>): Boolean = true
            override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean = true
            override suspend fun unignoreContact(id: String): Boolean = true
            override fun getIgnoredContacts() = emptyFlow<List<com.ogabassey.contactscleaner.data.db.entity.IgnoredContact>>()
            override suspend fun refreshContacts(contacts: List<Contact>): Boolean = true
            override fun getAccountCount(): Flow<Int> = emptyFlow()
            override suspend fun recalculateWhatsAppCounts() = Unit
            override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String> = emptyList()
            override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>): Int = 0
            override suspend fun clearWhatsAppFlags() = Unit
            override suspend fun getCrossAccountContacts() = emptyList<com.ogabassey.contactscleaner.domain.model.CrossAccountContact>()
            override suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact> = emptyList()
            override suspend fun consolidateContactToAccount(matchingKey: String, keepAccountType: String?, keepAccountName: String?): Boolean = true
            override suspend fun consolidateContactsToAccount(matchingKeys: List<String>, keepAccountType: String?, keepAccountName: String?): Flow<CleanupStatus> = emptyFlow()
            override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean = true
            override suspend fun restoreContactNames(contacts: List<Contact>): Boolean = true
            override suspend fun enrichContactsWithBusinessProfiles(enrichments: List<ContactBusinessEnrichment>): Boolean = true
            override suspend fun assignBusinessCategoryLabels(assignments: List<BusinessCategoryLabelAssignment>): Int = 0
            override suspend fun pruneSecondaryNumbers(removalsByContactId: Map<Long, List<String>>): Boolean = true
            override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean = true
        }

        val undoUseCase = UndoUseCase(backupRepo, contactRepo)
        assertTrue(undoUseCase.hasPendingUndo())
        val result = undoUseCase.undoLastAction()
        assertTrue(result.isSuccess)
        assertEquals("Moved 1 to Trash", result.getOrNull())
        // Non-undoable FORMAT audit log remains intact while TRASH snapshot was undone
        assertEquals(listOf(2), snapshots.value.map { it.id })
    }
}
