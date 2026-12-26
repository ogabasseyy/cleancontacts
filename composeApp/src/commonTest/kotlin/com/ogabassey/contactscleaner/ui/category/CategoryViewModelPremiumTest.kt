package com.ogabassey.contactscleaner.ui.category

import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.CrossAccountContact
import com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary
import com.ogabassey.contactscleaner.domain.model.FormatIssue
import com.ogabassey.contactscleaner.domain.model.PaywallPackage
import com.ogabassey.contactscleaner.domain.model.Resource
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.repository.BillingRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.util.BackgroundOperationManager
import com.ogabassey.contactscleaner.util.CleanupOperations
import com.ogabassey.contactscleaner.util.OperationStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import androidx.lifecycle.viewModelScope
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class CategoryViewModelPremiumTest {
    private val activeOperations = mutableListOf<CleanupOperations>()
    private val activeViewModels = mutableListOf<CategoryViewModel>()
    private lateinit var mainDispatcher: kotlinx.coroutines.test.TestDispatcher

    @BeforeTest
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    private fun createViewModel(
        contactRepository: ContactRepository,
        billingRepository: BillingRepository,
        usageRepository: UsageRepository
    ): CategoryViewModel {
        val isolatedOperations = CleanupOperations().also { activeOperations.add(it) }
        return CategoryViewModel(
            contactRepository = contactRepository,
            billingRepository = billingRepository,
            usageRepository = usageRepository,
            operations = isolatedOperations
        ).also { activeViewModels.add(it) }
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
            activeOperations.forEach { ops ->
                ops.cancel(reason = "test_teardown")
                ops.dismiss()
                ops.closeAndJoin()
            }
            activeOperations.clear()
            BackgroundOperationManager.cancel(reason = "test_teardown")
            BackgroundOperationManager.dismiss()
            mainDispatcher.scheduler.advanceUntilIdle()
        }
        Dispatchers.resetMain()
    }

    @Test
    fun performActionChargesFreeActionOnlyAfterSuccessfulCleanup() = runTest(mainDispatcher) {
        val contacts = FakeContactRepository()
        val usage = FakeUsageRepository()
        val viewModel = createViewModel(
            contactRepository = contacts,
            billingRepository = FakeBillingRepository(isPremium = false),
            usageRepository = usage
        )

        viewModel.loadCategory(ContactType.FORMAT_ISSUE)
        advanceUntilIdle()

        viewModel.performAction(ContactType.FORMAT_ISSUE)
        advanceUntilIdle()

        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(1_000) {
                contacts.cleanupStarted.await()
            }
        }
        assertEquals(0, usage.incrementCount)

        contacts.cleanupResult.complete(CleanupStatus.Success("Standardized 1 contact"))

        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(1_000) {
                while (
                    usage.incrementCount == 0 ||
                    viewModel.operations.currentOperation.value?.status == OperationStatus.Running
                ) {
                    delay(10)
                }
            }
        }
        advanceUntilIdle()
        assertEquals(1, usage.incrementCount)
    }

    @Test
    fun performActionDoesNotChargeWhenDuplicateGroupsAreEmpty() = runTest(mainDispatcher) {
        val contacts = FakeContactRepository()
        contacts.mergeDuplicateResult = CleanupStatus.Success("No duplicates found")
        val usage = FakeUsageRepository()
        val viewModel = createViewModel(
            contactRepository = contacts,
            billingRepository = FakeBillingRepository(isPremium = false),
            usageRepository = usage
        )

        viewModel.performAction(ContactType.DUP_NUMBER)
        advanceUntilIdle()

        assertEquals(0, usage.incrementCount)
        assertEquals(false, contacts.mergeDuplicateStarted.isCompleted)
    }

    @Test
    fun pagedCategoryUsesSqlCountWithoutMaterializingContactsAndRefreshesCountOnSingleDelete() = runTest(mainDispatcher) {
        val contacts = FakeContactRepository(pagingEnabled = true)
        val viewModel = createViewModel(
            contactRepository = contacts,
            billingRepository = FakeBillingRepository(isPremium = true),
            usageRepository = FakeUsageRepository()
        )

        viewModel.loadCategory(ContactType.FORMAT_ISSUE)
        advanceUntilIdle()

        assertEquals(true, viewModel.isPagedMode.value)
        assertEquals(1, viewModel.categoryCount.value)
        assertEquals(emptyList(), viewModel.contacts.value)

        val target = contacts.peekType(ContactType.FORMAT_ISSUE).single()
        viewModel.deleteSingleContact(target, ContactType.FORMAT_ISSUE)
        advanceUntilIdle()

        assertEquals(0, viewModel.categoryCount.value)
    }

    @Test
    fun deletingOneMemberOfTwoContactDuplicateGroupDissolvesGroupAndClearsCounts() = runTest(mainDispatcher) {
        val contacts = FakeContactRepository()
        val viewModel = createViewModel(
            contactRepository = contacts,
            billingRepository = FakeBillingRepository(isPremium = true),
            usageRepository = FakeUsageRepository()
        )

        viewModel.loadCategory(ContactType.DUP_NUMBER)
        viewModel.loadGroupContacts("+2348011111111", ContactType.DUP_NUMBER)
        advanceUntilIdle()
        assertEquals(1, viewModel.duplicateGroups.value.size)
        assertEquals(2, viewModel.categoryCount.value)
        assertEquals(2, viewModel.groupContacts.value.size)

        val firstMember = viewModel.groupContacts.value.first()
        viewModel.deleteSingleContact(firstMember, ContactType.DUP_NUMBER)
        advanceUntilIdle()

        assertEquals(emptyList(), viewModel.duplicateGroups.value)
        assertEquals(0, viewModel.categoryCount.value)
        assertEquals(emptyList(), viewModel.groupContacts.value)
    }

    private class FakeBillingRepository(isPremium: Boolean) : BillingRepository {
        override val isPremium = MutableStateFlow(isPremium)
        override val packages = MutableStateFlow<Resource<List<PaywallPackage>>>(Resource.Success(emptyList()))

        override suspend fun purchasePremium(packageId: String): Result<Unit> = Result.success(Unit)
        override suspend fun restorePurchases(): Result<Unit> = Result.success(Unit)
        override fun refresh() = Unit
    }

    private class FakeUsageRepository : UsageRepository {
        private val used = MutableStateFlow(0)
        var incrementCount = 0
            private set

        override val freeActionsUsed: Flow<Int> = used
        override val freeActionsRemaining: Flow<Int> = used.map { UsageRepository.MAX_FREE_ACTIONS - it }
        override val rawScannedCount: Flow<Int> = MutableStateFlow(0)

        override suspend fun incrementFreeActions() {
            incrementCount += 1
            used.value += 1
        }

        override suspend fun canPerformFreeAction(): Boolean = used.value < UsageRepository.MAX_FREE_ACTIONS
        override suspend fun updateRawScannedCount(count: Int) = Unit
    }

    private class FakeContactRepository(
        private val pagingEnabled: Boolean = false
    ) : ContactRepository {
        val cleanupStarted = CompletableDeferred<Unit>()
        val cleanupResult = CompletableDeferred<CleanupStatus>()
        val mergeDuplicateStarted = CompletableDeferred<Unit>()
        var mergeDuplicateResult: CleanupStatus? = null
        private val contactsByType = mutableMapOf(
            ContactType.FORMAT_ISSUE to mutableListOf(
                Contact(
                    id = 1,
                    name = "Local Friend",
                    numbers = listOf("0801 111 1111"),
                    emails = emptyList(),
                    normalizedNumber = "08011111111",
                    formatIssue = FormatIssue(
                        normalizedNumber = "+2348011111111",
                        countryCode = 234,
                        regionCode = "NG",
                        displayCountry = "Nigeria"
                    )
                )
            ),
            ContactType.DUP_NUMBER to mutableListOf(
                Contact(
                    id = 10,
                    name = "Ada 1",
                    numbers = listOf("+2348011111111"),
                    emails = emptyList(),
                    normalizedNumber = "+2348011111111",
                    matchingKey = "+2348011111111"
                ),
                Contact(
                    id = 11,
                    name = "Ada 2",
                    numbers = listOf("+2348011111111"),
                    emails = emptyList(),
                    normalizedNumber = "+2348011111111",
                    matchingKey = "+2348011111111"
                )
            )
        )

        fun peekType(type: ContactType): List<Contact> = contactsByType[type].orEmpty().toList()

        override fun supportsPaging(type: ContactType): Boolean =
            pagingEnabled && !type.name.startsWith("DUP_") && type != ContactType.DUPLICATE

        override suspend fun countContactsByType(type: ContactType): Int =
            contactsByType[type]?.size ?: 0

        override suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus> = flow {
            cleanupStarted.complete(Unit)
            emit(CleanupStatus.Progress(0.5f, "Standardizing"))
            emit(cleanupResult.await())
        }

        override suspend fun scanContacts(): Flow<ScanStatus> = emptyFlow()
        override suspend fun deleteContacts(contacts: List<Contact>): Result<Unit> {
            val deletedIds = contacts.map { it.id }.toSet()
            contactsByType.forEach { (type, list) ->
                list.removeAll { it.id in deletedIds }
                // Dissolve 2-contact duplicate group when fewer than 2 members remain
                if (type == ContactType.DUP_NUMBER && list.size < 2) {
                    list.clear()
                }
            }
            return Result.success(Unit)
        }
        override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = true
        override suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus> = emptyFlow()
        override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean = true
        override suspend fun saveContacts(contacts: List<Contact>): Boolean = true
        override suspend fun getDuplicateGroups(type: ContactType): List<DuplicateGroupSummary> {
            val items = contactsByType[type].orEmpty()
            return items.groupBy { it.matchingKey.orEmpty() }
                .filter { it.key.isNotEmpty() && it.value.size > 1 }
                .map { (key, members) ->
                    DuplicateGroupSummary(
                        groupKey = key,
                        count = members.size,
                        previewNames = members.mapNotNull { it.name }.joinToString(",")
                    )
                }
        }
        override suspend fun getAccountGroups(): List<AccountGroupSummary> = emptyList()
        override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> =
            contactsByType[type].orEmpty().filter { it.matchingKey == key }
        override suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus> = flow {
            mergeDuplicateStarted.complete(Unit)
            mergeDuplicateResult?.let { emit(it) }
        }
        override suspend fun standardizeFormat(ids: List<Long>): Boolean = true
        override suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact> = emptyList()
        override suspend fun getContactsAllSnapshot(): List<Contact> = emptyList()
        override suspend fun getContactsSnapshotByType(type: ContactType): List<Contact> = contactsByType[type].orEmpty()
        override suspend fun restoreContacts(contacts: List<Contact>): Boolean = true
        override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean = true
        override suspend fun unignoreContact(id: String): Boolean = true
        override fun getIgnoredContacts(): Flow<List<IgnoredContact>> = emptyFlow()
        override fun getContactsFlow(type: ContactType): Flow<List<Contact>> = emptyFlow()
        override fun getAccountCount(): Flow<Int> = MutableStateFlow(0)
        override suspend fun updateScanResultSummary() = Unit
        override suspend fun recalculateWhatsAppCounts() = Unit
        override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String> = emptyList()
        override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>): Int = 0
        override suspend fun clearWhatsAppFlags() = Unit
        override suspend fun getCrossAccountContacts(): List<CrossAccountContact> = emptyList()
        override suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact> = emptyList()
        override suspend fun consolidateContactToAccount(
            matchingKey: String,
            keepAccountType: String?,
            keepAccountName: String?
        ): Boolean = true
        override suspend fun consolidateContactsToAccount(
            matchingKeys: List<String>,
            keepAccountType: String?,
            keepAccountName: String?
        ): Flow<CleanupStatus> = emptyFlow()
        override suspend fun refreshContacts(contacts: List<Contact>): Boolean = true
    }
}
