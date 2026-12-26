package com.ogabassey.contactscleaner.ui.whatsapp

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.data.repository.BaseContactRepository
import com.ogabassey.contactscleaner.data.repository.MockContactRepository
import com.ogabassey.contactscleaner.data.repository.TargetContactAccount
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlan
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryAssignmentOutcome
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.BusinessProfileEnrichmentOutcome
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.ContactSaveOutcome
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import com.ogabassey.contactscleaner.platform.RegionProvider
import com.ogabassey.contactscleaner.platform.TextAnalyzer
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WhatsAppContactsViewModelPartialOutcomeTest {
    private val activeViewModels = mutableListOf<WhatsAppContactsViewModel>()
    private lateinit var mainDispatcher: kotlinx.coroutines.test.TestDispatcher

    @BeforeTest
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    private fun track(vm: WhatsAppContactsViewModel): WhatsAppContactsViewModel {
        activeViewModels.add(vm)
        return vm
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            activeViewModels.forEach { vm ->
                val vmJob = vm.viewModelScope.coroutineContext[Job]
                vm.viewModelScope.cancel()
                mainDispatcher.scheduler.advanceUntilIdle()
                vmJob?.join()
            }
            activeViewModels.clear()
            mainDispatcher.scheduler.advanceUntilIdle()
        }
        Dispatchers.resetMain()
    }

    @Test
    fun applyBusinessCategoryLabelsPersistsOnlyConfirmedAssignmentsSoFailedContactsRemainRetryable() = runTest(mainDispatcher) {
        val assignment1 = BusinessCategoryLabelAssignment(
            contactId = 10L,
            displayName = "Lagos Bakery",
            categoryLabel = "WhatsApp • Food & Beverage",
            accountType = "com.google",
            accountName = "work@example.com"
        )
        val assignment2 = BusinessCategoryLabelAssignment(
            contactId = 20L,
            displayName = "Exchange Vendor",
            categoryLabel = "WhatsApp • Food & Beverage",
            accountType = "com.microsoft.exchange",
            accountName = "corp@example.com"
        )

        val repo = object : ContactRepository by MockContactRepository() {
            override suspend fun assignBusinessCategoryLabelsDetailed(
                assignments: List<BusinessCategoryLabelAssignment>
            ): BusinessCategoryAssignmentOutcome {
                // Only contactId 10L succeeded; 20L was in an unsupported/read-only container
                return BusinessCategoryAssignmentOutcome(
                    newlyAssignedKeys = setOf("10|WhatsApp • Food & Beverage"),
                    newlyAssignedContactCount = 1,
                    failed = false
                )
            }
        }

        val viewModel = track(WhatsAppContactsViewModel(
            contactRepository = repo,
            samples = {
                WhatsAppContactsState.Loaded(
                    contacts = emptyList(),
                    businessCount = 2,
                    personalCount = 0,
                    totalCount = 2,
                    hasMore = false,
                    cloudSuitePlan = WhatsAppCloudSuitePlan(
                        categoryLabels = listOf(assignment1, assignment2)
                    )
                )
            }
        ))
        advanceUntilIdle()

        viewModel.applyBusinessCategoryLabels(setOf("WhatsApp • Food & Beverage"))
        advanceUntilIdle()

        val loaded = assertIs<WhatsAppContactsState.Loaded>(viewModel.state.value)
        val remainingLabels = loaded.cloudSuitePlan?.categoryLabels.orEmpty()
        assertEquals(listOf(20L), remainingLabels.map { it.contactId })
        assertIs<CloudSuiteActionState.Success>(viewModel.cloudSuiteActionState.value)
    }

    @Test
    fun applyBusinessProfileEnrichmentsPersistsOnlyConfirmedContactsAndLeavesFailedRetryable() = runTest(mainDispatcher) {
        val enrich1 = ContactBusinessEnrichment(
            contactId = 101L,
            displayName = "Alpha Studio",
            organization = "Alpha Studio Ltd"
        )
        val enrich2 = ContactBusinessEnrichment(
            contactId = 102L,
            displayName = "Read Only Store",
            organization = "Read Only Store"
        )

        val repo = object : ContactRepository by MockContactRepository() {
            override suspend fun enrichContactsWithBusinessProfilesDetailed(
                enrichments: List<ContactBusinessEnrichment>
            ): BusinessProfileEnrichmentOutcome {
                return BusinessProfileEnrichmentOutcome(
                    appliedContactIds = setOf(101L),
                    errorMessage = "Could not enrich 1 of 2 contacts"
                )
            }
        }

        val viewModel = track(WhatsAppContactsViewModel(
            contactRepository = repo,
            samples = {
                WhatsAppContactsState.Loaded(
                    contacts = emptyList(),
                    businessCount = 2,
                    personalCount = 0,
                    totalCount = 2,
                    hasMore = false,
                    cloudSuitePlan = WhatsAppCloudSuitePlan(
                        businessEnrichments = listOf(enrich1, enrich2)
                    )
                )
            }
        ))
        advanceUntilIdle()

        viewModel.applyBusinessProfileEnrichments(setOf(101L, 102L))
        advanceUntilIdle()

        val loaded = assertIs<WhatsAppContactsState.Loaded>(viewModel.state.value)
        assertEquals(listOf(102L), loaded.cloudSuitePlan?.businessEnrichments.orEmpty().map { it.contactId })
    }

    @Test
    fun saveWhatsAppNamesReconcilesPlanAfterPartialBatchInsertBeforeRetry() = runTest(mainDispatcher) {
        val contactA = Contact(
            id = 0L,
            name = "Ada Okafor",
            numbers = listOf("+2348011111111"),
            normalizedNumber = "+2348011111111"
        )
        val contactB = Contact(
            id = 0L,
            name = "Bola Tinubu",
            numbers = listOf("+2348022222222"),
            normalizedNumber = "+2348022222222"
        )
        val committedNumbers = LinkedHashSet<String>()

        val repo = object : ContactRepository by MockContactRepository() {
            override suspend fun saveContactsDetailed(contacts: List<Contact>): ContactSaveOutcome {
                // First contact commits; second fails
                val first = contacts.first()
                committedNumbers.addAll(first.numbers)
                return ContactSaveOutcome(savedCount = 1, requestedCount = contacts.size)
            }
        }

        val viewModel = track(WhatsAppContactsViewModel(
            contactRepository = repo,
            samples = {
                val pending = listOf(contactA, contactB).filterNot { c ->
                    c.numbers.any { it in committedNumbers }
                }
                WhatsAppContactsState.Loaded(
                    contacts = listOf(
                        WhatsAppContact(jid = "1@s.whatsapp.net", phoneNumber = "+2348011111111", pushName = "Ada Okafor"),
                        WhatsAppContact(jid = "2@s.whatsapp.net", phoneNumber = "+2348022222222", pushName = "Bola Tinubu")
                    ),
                    businessCount = 0,
                    personalCount = 2,
                    totalCount = 2,
                    hasMore = false,
                    nameSyncPlan = WhatsAppNameSyncPlan(
                        newContactsToSave = pending,
                        existingContactsToRename = emptyMap(),
                        previewContacts = emptyList(),
                        alreadyNamedCount = committedNumbers.size,
                        missingWhatsAppNameCount = 0,
                        targetAccount = TargetContactAccount("Local", "Device")
                    )
                )
            }
        ))
        advanceUntilIdle()

        viewModel.saveWhatsAppNamesToDeviceContacts()
        advanceUntilIdle()

        // Error surfaces partial progress, AND plan was refreshed so retrying only attempts contactB
        val saveState = assertIs<SaveWhatsAppNamesState.Error>(viewModel.saveNamesState.value)
        assertTrue(saveState.message.contains("Saved 1 of 2"))
        val refreshedLoaded = assertIs<WhatsAppContactsState.Loaded>(viewModel.state.value)
        assertEquals(
            listOf("+2348022222222"),
            refreshedLoaded.nameSyncPlan?.newContactsToSave.orEmpty().flatMap { it.numbers }
        )
    }

    @Test
    fun recordWriteAheadBackupAbortsDestructiveMutationWhenBackupThrowsOrReturnsInvalidId() = runTest(mainDispatcher) {
        val sampleContact = Contact(
            id = 55L,
            name = "Before Name",
            numbers = listOf("+2348031112222"),
            normalizedNumber = "+2348031112222"
        )
        var providerMutated = false

        fun buildHarness(backupRepo: BackupRepository): BaseContactRepository {
            val phoneHandler = PhoneNumberHandler()
            val regionProvider = object : RegionProvider {
                override fun getRegionIso() = "NG"
                override fun getDisplayCountry(regionCode: String) = "Nigeria"
            }
            val unimplementedContactDao = object : ContactDao by ThrowingContactDaoStub {}
            val unimplementedIgnoredDao = object : IgnoredContactDao {
                override fun getAll() = emptyFlow<List<com.ogabassey.contactscleaner.data.db.entity.IgnoredContact>>()
                override suspend fun insert(ignoredContact: com.ogabassey.contactscleaner.data.db.entity.IgnoredContact) = Unit
                override suspend fun delete(id: String) = Unit
                override suspend fun getAllIds(): List<String> = emptyList()
                override suspend fun isIgnored(id: String): Boolean = false
            }
            val usageRepo = object : UsageRepository {
                override val freeActionsUsed: Flow<Int> = emptyFlow()
                override val freeActionsRemaining: Flow<Int> = emptyFlow()
                override suspend fun incrementFreeActions() = Unit
                override suspend fun canPerformFreeAction(): Boolean = true
                override val rawScannedCount: Flow<Int> = emptyFlow()
                override suspend fun updateRawScannedCount(count: Int) = Unit
            }

            return object : BaseContactRepository(
                contactDao = unimplementedContactDao,
                junkDetector = JunkDetector(TextAnalyzer()),
                duplicateDetector = DuplicateDetector(phoneHandler, regionProvider),
                formatDetector = FormatDetector(phoneHandler, regionProvider),
                sensitiveDetector = SensitiveDataDetector(phoneHandler),
                ignoredContactDao = unimplementedIgnoredDao,
                scanResultProvider = ScanResultProvider(),
                usageRepository = usageRepo,
                backupRepository = backupRepo
            ) {
                override suspend fun rebuildLocalCacheFromProvider(): Boolean = true
                override suspend fun scanContacts(): Flow<ScanStatus> = emptyFlow()
                override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = false
                override suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus> = emptyFlow()
                override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean = false
                override suspend fun saveContacts(contacts: List<Contact>): Boolean = false
                override suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus> = emptyFlow()
                override suspend fun standardizeFormat(ids: List<Long>): Boolean = false
                override suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus> = emptyFlow()
                override suspend fun restoreContacts(contacts: List<Contact>): Boolean = false
                override suspend fun refreshContacts(contacts: List<Contact>): Boolean = false
                override suspend fun recalculateWhatsAppCounts() = Unit
                override suspend fun clearWhatsAppFlags() = Unit

                override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean {
                    recordWriteAheadBackup(
                        contacts = listOf(sampleContact),
                        actionType = "WHATSAPP_NAME_SYNC",
                        description = "Test write-ahead guard"
                    )
                    providerMutated = true
                    return true
                }
            }
        }

        val throwingBackup = object : BackupRepository {
            override suspend fun performBackup(contacts: List<Contact>, actionType: String, description: String) =
                throw IllegalStateException("SQLITE_FULL")
            override suspend fun performBackupReturningId(contacts: List<Contact>, actionType: String, description: String): Int? =
                throw IllegalStateException("SQLITE_FULL")
            override suspend fun getLastSnapshot(): Snapshot? = null
            override suspend fun getSnapshotById(id: Int): Snapshot? = null
            override fun getAllSnapshots(): Flow<List<Snapshot>> = emptyFlow()
            override suspend fun clearLastSnapshot(id: Int) = Unit
            override suspend fun cleanupOldSnapshots() = Unit
        }

        val nullIdBackup = object : BackupRepository {
            override suspend fun performBackup(contacts: List<Contact>, actionType: String, description: String) = Unit
            override suspend fun performBackupReturningId(contacts: List<Contact>, actionType: String, description: String): Int? = null
            override suspend fun getLastSnapshot(): Snapshot? = null
            override suspend fun getSnapshotById(id: Int): Snapshot? = null
            override fun getAllSnapshots(): Flow<List<Snapshot>> = emptyFlow()
            override suspend fun clearLastSnapshot(id: Int) = Unit
            override suspend fun cleanupOldSnapshots() = Unit
        }

        assertFailsWith<IllegalStateException> {
            buildHarness(throwingBackup).updateContactDisplayNames(mapOf(55L to "After Name"))
        }
        assertFalse(providerMutated, "Provider mutation must not execute when backup throws")

        assertFailsWith<IllegalStateException> {
            buildHarness(nullIdBackup).updateContactDisplayNames(mapOf(55L to "After Name"))
        }
        assertFalse(providerMutated, "Provider mutation must not execute when backup returns null ID")
    }
}

private object ThrowingContactDaoStub : ContactDao {
    private fun unsupported(): Nothing = error("Unused DAO method in unit test")
    override suspend fun getScanStats() = unsupported()
    override suspend fun countTotal() = unsupported()
    override suspend fun countWhatsApp() = unsupported()
    override suspend fun countNonWhatsApp() = unsupported()
    override suspend fun countTelegram() = unsupported()
    override suspend fun countJunk() = unsupported()
    override suspend fun countDuplicates() = unsupported()
    override suspend fun countNoName() = unsupported()
    override suspend fun countNoNumber() = unsupported()
    override suspend fun countInvalidChar() = unsupported()
    override suspend fun countLongNumber() = unsupported()
    override suspend fun countShortNumber() = unsupported()
    override suspend fun countRepetitiveNumber() = unsupported()
    override suspend fun countSymbolName() = unsupported()
    override suspend fun countNumericalName() = unsupported()
    override suspend fun countEmojiName() = unsupported()
    override suspend fun countFancyFontName() = unsupported()
    override suspend fun countAccounts() = unsupported()
    override suspend fun countDuplicateNumbers() = unsupported()
    override suspend fun countDuplicateEmails() = unsupported()
    override suspend fun countDuplicateNames() = unsupported()
    override suspend fun countFormatIssues() = unsupported()
    override suspend fun countSensitive() = unsupported()
    override suspend fun countSimilarNames() = unsupported()
    override suspend fun countCrossAccountContacts() = unsupported()
    override suspend fun countDuplicateContactRows() = unsupported()
    override suspend fun countDuplicateContactRowsByType(duplicateType: String) = unsupported()
    override suspend fun countCrossAccountContactRows() = unsupported()
    override suspend fun getCrossAccountContactsSnapshot() = unsupported()
    override suspend fun getContactInstancesByMatchingKey(matchingKey: String) = unsupported()
    override suspend fun getAllDuplicateGroups() = unsupported()
    override suspend fun getDuplicateNumberGroups() = unsupported()
    override suspend fun getDuplicateEmailGroups() = unsupported()
    override suspend fun getDuplicateNameGroups() = unsupported()
    override suspend fun getSimilarNameGroups() = unsupported()
    override suspend fun getAccountGroups() = unsupported()
    override suspend fun getContactsByCompositeDuplicateKey(compositeKey: String) = unsupported()
    override suspend fun getContactsByDuplicateTypeAndKey(duplicateType: String, key: String) = unsupported()
    override suspend fun getContactsByNumberKey(key: String) = unsupported()
    override suspend fun getContactsByEmailKey(key: String) = unsupported()
    override suspend fun getContactsByNameKey(key: String) = unsupported()
    override suspend fun getContactsBySimilarNameKey(key: String) = unsupported()
    override suspend fun getNonWhatsAppContactIds() = unsupported()
    override suspend fun getJunkContactIds() = unsupported()
    override suspend fun getNoNameContactIds() = unsupported()
    override suspend fun getNoNumberContactIds() = unsupported()
    override suspend fun getInvalidCharContactIds() = unsupported()
    override suspend fun getLongNumberContactIds() = unsupported()
    override suspend fun getShortNumberContactIds() = unsupported()
    override suspend fun getRepetitiveNumberContactIds() = unsupported()
    override suspend fun getSymbolNameContactIds() = unsupported()
    override suspend fun getNumericalNameContactIds() = unsupported()
    override suspend fun getEmojiNameContactIds() = unsupported()
    override suspend fun getFancyFontNameContactIds() = unsupported()
    override suspend fun getFormatIssueIds() = unsupported()
    override fun getAllContactsPagingSource() = unsupported()
    override fun getWhatsAppContactsPagingSource() = unsupported()
    override fun getTelegramContactsPagingSource() = unsupported()
    override fun getNonWhatsAppContactsPagingSource() = unsupported()
    override fun getJunkContactsPagingSource() = unsupported()
    override fun getFormatIssueContactsPagingSource() = unsupported()
    override fun getSensitiveContactsPagingSource() = unsupported()
    override fun getJunkByTypePagingSource(junkType: String) = unsupported()
    override suspend fun getFormatIssueContactsSnapshot() = unsupported()
    override suspend fun getContactsByIds(ids: List<Long>) = unsupported()
    override suspend fun getPlatformUidsByIds(ids: List<Long>) = unsupported()
    override suspend fun getFormatIssueContactsByIds(ids: List<Long>) = unsupported()
    override suspend fun getWhatsAppContactsSnapshot() = unsupported()
    override suspend fun getTelegramContactsSnapshot() = unsupported()
    override suspend fun getNonWhatsAppContactsSnapshot() = unsupported()
    override suspend fun getJunkContactsSnapshot() = unsupported()
    override suspend fun getDuplicateContactsSnapshot() = unsupported()
    override suspend fun getSensitiveContactsSnapshot() = unsupported()
    override suspend fun getNoNameContactsSnapshot() = unsupported()
    override suspend fun getNoNumberContactsSnapshot() = unsupported()
    override suspend fun getInvalidCharContactsSnapshot() = unsupported()
    override suspend fun getLongNumberContactsSnapshot() = unsupported()
    override suspend fun getShortNumberContactsSnapshot() = unsupported()
    override suspend fun getRepetitiveNumberContactsSnapshot() = unsupported()
    override suspend fun getSymbolNameContactsSnapshot() = unsupported()
    override suspend fun getNumericalNameContactsSnapshot() = unsupported()
    override suspend fun getEmojiNameContactsSnapshot() = unsupported()
    override suspend fun getFancyFontNameContactsSnapshot() = unsupported()
    override suspend fun getDuplicateNumberContactsSnapshot() = unsupported()
    override suspend fun getDuplicateEmailContactsSnapshot() = unsupported()
    override suspend fun getDuplicateNameContactsSnapshot() = unsupported()
    override suspend fun getSimilarNameContactsSnapshot() = unsupported()
    override suspend fun getAllContacts() = unsupported()
    override suspend fun getContactsBatch(limit: Int, offset: Int) = unsupported()
    override fun getAllContactsFlow() = unsupported()
    override fun getWhatsAppContactsFlow() = unsupported()
    override fun getJunkContactsFlow() = unsupported()
    override suspend fun insertContacts(contacts: List<com.ogabassey.contactscleaner.data.db.entity.LocalContact>) = unsupported()
    override suspend fun deleteContacts(contactIds: List<Long>) = unsupported()
    override suspend fun deleteAll() = unsupported()
    override suspend fun resetSensitiveFlag(id: Long) = unsupported()
    override suspend fun clearAllIssueFlagsForIgnored(id: Long) = unsupported()
    override suspend fun clearFormatIssueFlag(id: Long) = unsupported()
    override suspend fun clearFormatIssueFlags(ids: List<Long>) = unsupported()
    override suspend fun clearWhatsAppFlags() = unsupported()
    override suspend fun getCount() = unsupported()
}
