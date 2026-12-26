package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.BusinessDetectionProgress
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.repository.WhatsAppCloudSuitePlanner
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlan
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlanner
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.domain.repository.BillingRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.platform.CommonPhoneNumberEngine
import com.ogabassey.contactscleaner.platform.RegionProvider
import com.ogabassey.contactscleaner.util.ExportFormat
import com.ogabassey.contactscleaner.util.ExportUtils
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * State for WhatsApp contacts screen.
 */
@Immutable
sealed interface WhatsAppContactsState {
    data object Loading : WhatsAppContactsState
    data object LoadingMore : WhatsAppContactsState
    data object NotConnected : WhatsAppContactsState
    @Immutable data class Loaded(
        val contacts: List<WhatsAppContact>,
        val businessCount: Int,
        val personalCount: Int,
        val totalCount: Int,
        val nonWhatsAppCount: Int = 0,
        val hasMore: Boolean,
        val businessDetectionProgress: BusinessDetectionProgress? = null,
        val nameSyncPlan: WhatsAppNameSyncPlan? = null,
        val cloudSuitePlan: WhatsAppCloudSuitePlan? = null
    ) : WhatsAppContactsState
    @Immutable data class Error(val message: String) : WhatsAppContactsState
}

/**
 * State for saving WhatsApp profile/business names into device contacts.
 */
@Immutable
sealed interface SaveWhatsAppNamesState {
    data object Idle : SaveWhatsAppNamesState
    @Immutable data class Saving(val statusMessage: String) : SaveWhatsAppNamesState
    @Immutable data class Success(val savedNewCount: Int, val renamedExistingCount: Int) : SaveWhatsAppNamesState
    @Immutable data class Error(val message: String) : SaveWhatsAppNamesState
}

/**
 * State for running WhatsApp Cloud Suite actions (nickname upgrades, business enrichment,
 * smart category labels, and dead secondary number pruning).
 */
@Immutable
sealed interface CloudSuiteActionState {
    data object Idle : CloudSuiteActionState
    @Immutable data class Running(val statusMessage: String) : CloudSuiteActionState
    @Immutable data class Success(val title: String, val summary: String) : CloudSuiteActionState
    @Immutable data class Error(val message: String) : CloudSuiteActionState
}

@Immutable
data class WhatsAppExportPayload(
    val content: String,
    val fileName: String,
    val mimeType: String,
    val formatLabel: String,
    val contactCount: Int
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of exported contact PII (CWE-532)
    override fun toString(): String {
        return "WhatsAppExportPayload(fileName=$fileName, mimeType=$mimeType, formatLabel=$formatLabel, contactCount=$contactCount, content=***REDACTED (length=${content.length})***)"
    }
}

/**
 * Tab filter for contacts display.
 */
enum class ContactsTab {
    ALL, BUSINESS, PERSONAL
}

/**
 * ViewModel for WhatsApp contacts screen.
 * Fetches all contacts from the linked WhatsApp session, supports file export (.vcf/.csv),
 * and saves unsaved or number-only contacts using their WhatsApp profile/business names.
 */
class WhatsAppContactsViewModel private constructor(
    private val live: Live?,
    private val samples: (suspend () -> WhatsAppContactsState.Loaded)?,
    private val repositoryOverride: ContactRepository? = null,
    private val billingRepository: BillingRepository? = null,
    private val usageRepository: UsageRepository? = null,
    private val ignoredContactDao: IgnoredContactDao? = null,
    private val regionProvider: RegionProvider? = null
) : ViewModel(), KoinComponent {
    private class Live(
        val api: WhatsAppDetectorRepository,
        val settings: Settings,
        val dao: ContactDao,
        val contactRepository: ContactRepository?
    )

    constructor(
        whatsAppRepository: WhatsAppDetectorRepository,
        settings: Settings,
        contactDao: ContactDao,
        contactRepository: ContactRepository? = null,
        billingRepository: BillingRepository? = null,
        usageRepository: UsageRepository? = null,
        ignoredContactDao: IgnoredContactDao? = null,
        regionProvider: RegionProvider? = null
    ) : this(
        live = Live(whatsAppRepository, settings, contactDao, contactRepository),
        samples = null,
        repositoryOverride = contactRepository,
        billingRepository = billingRepository,
        usageRepository = usageRepository,
        ignoredContactDao = ignoredContactDao,
        regionProvider = regionProvider
    )

    internal constructor(
        contactRepository: ContactRepository? = null,
        samples: suspend () -> WhatsAppContactsState.Loaded
    ) : this(
        live = null,
        samples = samples,
        repositoryOverride = contactRepository,
        billingRepository = null,
        usageRepository = null,
        ignoredContactDao = null,
        regionProvider = null
    )

    private val _state = MutableStateFlow<WhatsAppContactsState>(WhatsAppContactsState.Loading)
    val state: StateFlow<WhatsAppContactsState> = _state.asStateFlow()

    private val _selectedTab = MutableStateFlow(ContactsTab.ALL)
    val selectedTab: StateFlow<ContactsTab> = _selectedTab.asStateFlow()

    private val _exportData = MutableStateFlow<String?>(null)
    val exportData: StateFlow<String?> = _exportData.asStateFlow()

    private val _exportPayload = MutableStateFlow<WhatsAppExportPayload?>(null)
    val exportPayload: StateFlow<WhatsAppExportPayload?> = _exportPayload.asStateFlow()

    private val _saveNamesState = MutableStateFlow<SaveWhatsAppNamesState>(SaveWhatsAppNamesState.Idle)
    val saveNamesState: StateFlow<SaveWhatsAppNamesState> = _saveNamesState.asStateFlow()

    private val _cloudSuiteActionState = MutableStateFlow<CloudSuiteActionState>(CloudSuiteActionState.Idle)
    val cloudSuiteActionState: StateFlow<CloudSuiteActionState> = _cloudSuiteActionState.asStateFlow()

    private val _showPaywall = MutableStateFlow(false)
    val showPaywall: StateFlow<Boolean> = _showPaywall.asStateFlow()

    private val appliedEnrichmentContactIds = HashSet<Long>()
    private val appliedCategoryLabels = HashSet<String>()
    private var loadedPersistenceScope: String? = null
    private val mutationMutex = Mutex()
    @OptIn(ExperimentalAtomicApi::class)
    private val userMutationClaimed = AtomicBoolean(false)
    private var businessDetectionJob: Job? = null
    private var exportJob: Job? = null

    private val activeContactRepository: ContactRepository?
        get() = repositoryOverride ?: live?.contactRepository

    @OptIn(ExperimentalAtomicApi::class)
    private val isUserMutationActive: Boolean
        get() = userMutationClaimed.load() ||
            _saveNamesState.value is SaveWhatsAppNamesState.Saving ||
            _cloudSuiteActionState.value is CloudSuiteActionState.Running

    @OptIn(ExperimentalAtomicApi::class)
    private fun launchUserMutation(block: suspend () -> Unit) {
        if (isUserMutationActive || !userMutationClaimed.compareAndSet(false, true)) return
        try {
            viewModelScope.launch {
                try {
                    mutationMutex.withLock {
                        block()
                    }
                } finally {
                    userMutationClaimed.store(false)
                }
            }
        } catch (t: Throwable) {
            userMutationClaimed.store(false)
            throw t
        }
    }

    private fun canonicalPhoneDigits(phone: String?): String? {
        return phone
            ?.substringBefore('@')
            ?.substringBefore(':')
            ?.filter { it.isDigit() }
            ?.takeIf { it.isNotEmpty() }
    }

    private fun categoryAssignmentKey(assignment: BusinessCategoryLabelAssignment): String {
        return "${assignment.contactId}|${assignment.categoryLabel}"
    }

    fun consumeShowPaywall() {
        _showPaywall.value = false
    }

    private suspend fun runWithPremiumGate(action: suspend () -> Boolean) {
        if (samples != null) {
            action()
            return
        }
        val billing = billingRepository
        val usage = usageRepository
        if (billing == null || usage == null) {
            // Fail closed in live mode when billing or usage repositories are absent
            _showPaywall.value = true
            return
        }
        val isPremium = billing.isPremium.first()
        val canPerform = usage.canPerformFreeAction()
        if (!isPremium && !canPerform) {
            _showPaywall.value = true
            return
        }
        val succeeded = action()
        if (!isPremium && succeeded) {
            usage.incrementFreeActions()
        }
    }

    private fun activePersistenceScope(): String {
        val settings = live?.settings ?: return "guest"
        val linkedDigits = canonicalPhoneDigits(
            settings.getStringOrNull(WhatsAppLinkViewModel.KEY_LINKED_PHONE)
        )
        val devId = settings.getStringOrNull(KEY_DEVICE_ID)
            ?.takeIf { it.isNotEmpty() }
            ?: "default"
        return if (linkedDigits != null) "${devId}_$linkedDigits" else devId
    }

    private fun syncAppliedItemsFromSettings() {
        val settings = live?.settings ?: return
        val scope = activePersistenceScope()
        if (loadedPersistenceScope != scope) {
            appliedEnrichmentContactIds.clear()
            appliedCategoryLabels.clear()
            loadedPersistenceScope = scope
        }
        val persistedIds = settings.getStringOrNull("$KEY_APPLIED_ENRICHMENTS_PREFIX$scope")
        if (!persistedIds.isNullOrBlank()) {
            persistedIds.split(',')
                .mapNotNull { it.trim().toLongOrNull() }
                .forEach { appliedEnrichmentContactIds.add(it) }
        }
        val persistedLabels = settings.getStringOrNull("$KEY_APPLIED_LABELS_PREFIX$scope")
        if (!persistedLabels.isNullOrBlank()) {
            persistedLabels.split('\n')
                .map { it.trim() }
                .filter { it.contains('|') }
                .forEach { appliedCategoryLabels.add(it) }
        }
    }

    private fun persistAppliedEnrichments() {
        val settings = live?.settings ?: return
        val scope = activePersistenceScope()
        loadedPersistenceScope = scope
        settings.putString(
            "$KEY_APPLIED_ENRICHMENTS_PREFIX$scope",
            appliedEnrichmentContactIds.joinToString(",")
        )
    }

    private fun persistAppliedLabels() {
        val settings = live?.settings ?: return
        val scope = activePersistenceScope()
        loadedPersistenceScope = scope
        settings.putString(
            "$KEY_APPLIED_LABELS_PREFIX$scope",
            appliedCategoryLabels.joinToString("\n")
        )
    }

    private suspend fun resolveIgnoredContactIds(): Set<Long> {
        ignoredContactDao?.let { dao ->
            return dao.getAllIds().mapNotNull { it.toLongOrNull() }.toSet()
        }
        activeContactRepository?.let { repo ->
            return repo.getIgnoredContacts().first().mapNotNull { it.id.toLongOrNull() }.toSet()
        }
        val koinDao = runCatching { getKoin().getOrNull<IgnoredContactDao>() }.getOrNull()
        if (koinDao != null) {
            return koinDao.getAllIds().mapNotNull { it.toLongOrNull() }.toSet()
        }
        return emptySet()
    }

    private fun resolveDefaultRegion(source: Live): String {
        regionProvider?.getRegionIso()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val koinRegion = runCatching {
            getKoin().getOrNull<RegionProvider>()?.getRegionIso()?.trim()
        }.getOrNull()
        if (!koinRegion.isNullOrEmpty()) {
            return koinRegion
        }
        val linkedDigits = canonicalPhoneDigits(
            source.settings.getStringOrNull(WhatsAppLinkViewModel.KEY_LINKED_PHONE)
        )
        if (linkedDigits != null) {
            val inferred = CommonPhoneNumberEngine.getRegionCode("+$linkedDigits", "ZZ")
            if (inferred.isNotBlank() && inferred != "ZZ") {
                return inferred
            }
        }
        return "US"
    }

    val filteredContacts: StateFlow<List<WhatsAppContact>> = combine(
        _state,
        _selectedTab
    ) { state, tab ->
        if (state !is WhatsAppContactsState.Loaded) {
            emptyList()
        } else {
            when (tab) {
                ContactsTab.ALL -> state.contacts
                ContactsTab.BUSINESS -> state.contacts.filter { it.isBusiness }
                ContactsTab.PERSONAL -> state.contacts.filter { !it.isBusiness }
            }
        }
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val deviceId: String
        get() = live?.settings?.getStringOrNull(KEY_DEVICE_ID) ?: ""

    init {
        loadContacts()
    }

    fun loadContacts() {
        if (samples != null) {
            viewModelScope.launch { _state.value = samples.invoke() }
            return
        }
        val source = checkNotNull(live)
        if (deviceId.isEmpty()) {
            _state.update { WhatsAppContactsState.NotConnected }
            return
        }

        viewModelScope.launch {
            _state.update { WhatsAppContactsState.Loading }
            try {
                val status = source.api.getSessionStatus(deviceId)
                if (!status.connected) {
                    _state.update { WhatsAppContactsState.NotConnected }
                    return@launch
                }

                canonicalPhoneDigits(status.phoneNumber)?.let { digits ->
                    if (canonicalPhoneDigits(source.settings.getStringOrNull(WhatsAppLinkViewModel.KEY_LINKED_PHONE)) == null) {
                        source.settings.putString(WhatsAppLinkViewModel.KEY_LINKED_PHONE, digits)
                    }
                }

                // Fetch ALL pages instead of truncating at the first 500 contacts
                val response = source.api.getAllContacts(deviceId)
                if (response.success) {
                    val nonWhatsAppCount = source.dao.countNonWhatsApp()
                    val (syncPlan, suitePlan) = buildSyncAndCloudPlans(source, response.contacts)

                    _state.update {
                        WhatsAppContactsState.Loaded(
                            contacts = response.contacts,
                            businessCount = response.businessCount,
                            personalCount = response.personalCount,
                            totalCount = response.total,
                            nonWhatsAppCount = nonWhatsAppCount,
                            hasMore = false,
                            businessDetectionProgress = status.businessDetectionProgress,
                            nameSyncPlan = syncPlan,
                            cloudSuitePlan = suitePlan
                        )
                    }

                    if (status.businessDetectionProgress?.inProgress == true) {
                        startBusinessDetectionPolling()
                    }
                } else {
                    _state.update { WhatsAppContactsState.Error(response.error ?: "Failed to load contacts") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { WhatsAppContactsState.Error(e.message ?: "Unknown error") }
            }
        }
    }

    private fun filterSessionAppliedItems(plan: WhatsAppCloudSuitePlan?): WhatsAppCloudSuitePlan? {
        if (plan == null) return null
        syncAppliedItemsFromSettings()
        if (appliedEnrichmentContactIds.isEmpty() && appliedCategoryLabels.isEmpty()) return plan
        val filteredEnrichments = plan.businessEnrichments.filterNot { it.contactId in appliedEnrichmentContactIds }
        val filteredLabels = plan.categoryLabels.filterNot { categoryAssignmentKey(it) in appliedCategoryLabels }
        return plan.copy(
            businessEnrichments = filteredEnrichments,
            categoryLabels = filteredLabels
        )
    }

    private suspend fun buildSyncAndCloudPlans(
        source: Live,
        whatsAppContacts: List<WhatsAppContact>
    ): Pair<WhatsAppNameSyncPlan, WhatsAppCloudSuitePlan> = withContext(Dispatchers.Default) {
        val localContacts = source.dao.getAllContacts()
        val accountGroups = source.dao.getAccountGroups()
        val cachedAccuracy = source.api.getCachedAccuracyResults()
        val ignoredIds = resolveIgnoredContactIds()
        val defaultRegion = resolveDefaultRegion(source)
        val namePlan = WhatsAppNameSyncPlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = localContacts,
            accountGroups = accountGroups,
            ignoredContactIds = ignoredIds,
            defaultRegion = defaultRegion
        )
        val cloudPlan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = localContacts,
            cachedWhatsAppResults = cachedAccuracy,
            ignoredContactIds = ignoredIds,
            defaultRegion = defaultRegion
        )
        namePlan to (filterSessionAppliedItems(cloudPlan) ?: cloudPlan)
    }

    private suspend fun refreshPlansAfterMutation(contacts: List<WhatsAppContact>) {
        val sampleLoader = samples
        if (sampleLoader != null) {
            val reloaded = sampleLoader.invoke()
            _state.value = reloaded.copy(cloudSuitePlan = filterSessionAppliedItems(reloaded.cloudSuitePlan))
            return
        }
        val source = live ?: return
        val (refreshedNamePlan, refreshedSuitePlan) = buildSyncAndCloudPlans(source, contacts)
        val nonWhatsAppCount = source.dao.countNonWhatsApp()
        _state.update { current ->
            if (current is WhatsAppContactsState.Loaded) {
                current.copy(
                    nonWhatsAppCount = nonWhatsAppCount,
                    nameSyncPlan = refreshedNamePlan,
                    cloudSuitePlan = refreshedSuitePlan
                )
            } else {
                current
            }
        }
    }

    /**
     * Save unsaved WhatsApp numbers and rename phone-number-only contacts using their WhatsApp names.
     */
    fun saveWhatsAppNamesToDeviceContacts() {
        if (isUserMutationActive) return
        val repository = activeContactRepository ?: run {
            _saveNamesState.value = SaveWhatsAppNamesState.Error("Contact saving is unavailable")
            return
        }
        val initialLoaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        if ((initialLoaded.nameSyncPlan?.totalActionableCount ?: 0) == 0) return

        launchUserMutation {
            val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return@launchUserMutation
            val plan = loaded.nameSyncPlan ?: return@launchUserMutation
            if (plan.totalActionableCount == 0) return@launchUserMutation

            runWithPremiumGate {
                _saveNamesState.value = SaveWhatsAppNamesState.Saving(
                    "Saving ${plan.totalActionableCount} WhatsApp contact names..."
                )
                try {
                    var savedNew = 0
                    var renamedExisting = 0

                    if (plan.newContactsToSave.isNotEmpty()) {
                        _saveNamesState.value = SaveWhatsAppNamesState.Saving(
                            "Adding ${plan.newCount} unsaved WhatsApp contacts..."
                        )
                        val saveOutcome = repository.saveContactsDetailed(plan.newContactsToSave)
                        savedNew = saveOutcome.savedCount
                        if (!saveOutcome.allSaved) {
                            if (savedNew > 0) {
                                refreshPlansAfterMutation(loaded.contacts)
                                val remainingCount = (plan.newCount - savedNew).coerceAtLeast(1)
                                _saveNamesState.value = SaveWhatsAppNamesState.Error(
                                    "Saved $savedNew of ${plan.newCount} new contacts. Retry to save the remaining $remainingCount."
                                )
                                return@runWithPremiumGate true
                            }
                            _saveNamesState.value = SaveWhatsAppNamesState.Error(
                                "Could not save new contacts. Please ensure Contacts write permission is granted."
                            )
                            return@runWithPremiumGate false
                        }
                    }

                    if (plan.existingContactsToRename.isNotEmpty()) {
                        _saveNamesState.value = SaveWhatsAppNamesState.Saving(
                            "Updating ${plan.renameCount} number-only contacts with WhatsApp names..."
                        )
                        val updated = repository.updateContactDisplayNames(plan.existingContactsToRename)
                        if (!updated) {
                            if (savedNew > 0) {
                                refreshPlansAfterMutation(loaded.contacts)
                                _saveNamesState.value = SaveWhatsAppNamesState.Error(
                                    "Saved $savedNew new contacts, but could not rename existing number-only contacts."
                                )
                                return@runWithPremiumGate true
                            }
                            _saveNamesState.value = SaveWhatsAppNamesState.Error(
                                "Could not update existing number-only contacts. Please check Contacts permission."
                            )
                            return@runWithPremiumGate false
                        }
                        renamedExisting = plan.renameCount
                    }

                    refreshPlansAfterMutation(loaded.contacts)

                    _saveNamesState.value = SaveWhatsAppNamesState.Success(
                        savedNewCount = savedNew,
                        renamedExistingCount = renamedExisting
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _saveNamesState.value = SaveWhatsAppNamesState.Error(
                        e.message ?: "Failed to save WhatsApp contact names"
                    )
                    false
                }
            }
        }
    }

    fun dismissSaveNamesStatus() {
        _saveNamesState.value = SaveWhatsAppNamesState.Idle
    }

    fun dismissCloudSuiteActionStatus() {
        _cloudSuiteActionState.value = CloudSuiteActionState.Idle
    }

    /**
     * Tool 1: Replace selected placeholder / nickname contact names with official WhatsApp names.
     */
    fun applyNicknameUpgrades(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty() || isUserMutationActive) return
        val repository = activeContactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact editing is unavailable")
            return
        }
        val initialLoaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        if (initialLoaded.cloudSuitePlan?.nicknameUpgrades.orEmpty().none { it.contactId in selectedContactIds }) return

        launchUserMutation {
            val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return@launchUserMutation
            val candidates = loaded.cloudSuitePlan?.nicknameUpgrades.orEmpty()
                .filter { it.contactId in selectedContactIds }
            if (candidates.isEmpty()) return@launchUserMutation

            runWithPremiumGate {
                _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                    "Upgrading ${candidates.size} contact names from WhatsApp..."
                )
                try {
                    val updates = candidates.associate { it.contactId to it.whatsAppName }
                    val updated = repository.updateContactDisplayNames(updates)
                    if (!updated) {
                        _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                            "Could not update contact names. Please check Contacts write permission."
                        )
                        return@runWithPremiumGate false
                    }
                    refreshPlansAfterMutation(loaded.contacts)
                    _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                        title = "Contact Names Upgraded!",
                        summary = "Updated ${updates.size} contacts with official WhatsApp names. Undo anytime in History."
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                        e.message ?: "Failed to upgrade contact names"
                    )
                    false
                }
            }
        }
    }

    /**
     * Tool 2: Enrich selected contacts with WhatsApp Business profile details.
     */
    fun applyBusinessProfileEnrichments(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty() || isUserMutationActive) return
        val repository = activeContactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact enrichment is unavailable")
            return
        }
        val initialLoaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        if (initialLoaded.cloudSuitePlan?.businessEnrichments.orEmpty().none { it.contactId in selectedContactIds }) return

        launchUserMutation {
            val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return@launchUserMutation
            val enrichments = loaded.cloudSuitePlan?.businessEnrichments.orEmpty()
                .filter { it.contactId in selectedContactIds }
            if (enrichments.isEmpty()) return@launchUserMutation

            runWithPremiumGate {
                _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                    "Enriching ${enrichments.size} business contacts..."
                )
                try {
                    val outcome = repository.enrichContactsWithBusinessProfilesDetailed(enrichments)
                    val confirmedIds = outcome.completedContactIds
                    if (confirmedIds.isNotEmpty()) {
                        appliedEnrichmentContactIds.addAll(confirmedIds)
                        persistAppliedEnrichments()
                        refreshPlansAfterMutation(loaded.contacts)
                    }

                    if (outcome.appliedContactIds.isEmpty()) {
                        if (outcome.errorMessage != null) {
                            _cloudSuiteActionState.value = CloudSuiteActionState.Error(outcome.errorMessage!!)
                        } else {
                            _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                                title = "Business Details Up to Date",
                                summary = "Selected contacts already have these business details"
                            )
                        }
                        return@runWithPremiumGate false
                    }

                    if (outcome.errorMessage != null) {
                        val remaining = (enrichments.size - confirmedIds.size).coerceAtLeast(1)
                        _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                            title = "Partially Enriched Business Profiles",
                            summary = "Populated business details on ${outcome.appliedContactIds.size} contacts ($remaining skipped or read-only — still available to retry)."
                        )
                        return@runWithPremiumGate true
                    }

                    _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                        title = "Business Profiles Enriched!",
                        summary = "Populated missing business details (company, category, email, website, or address) on ${outcome.appliedContactIds.size} contacts."
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                        e.message ?: "Failed to enrich business profiles"
                    )
                    false
                }
            }
        }
    }

    /**
     * Tool 3: Create and assign native Google / Device Contact Group labels by WhatsApp Business category.
     */
    fun applyBusinessCategoryLabels(selectedLabels: Set<String>) {
        if (selectedLabels.isEmpty() || isUserMutationActive) return
        val repository = activeContactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact group labeling is unavailable")
            return
        }
        val initialLoaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        if (initialLoaded.cloudSuitePlan?.categoryLabels.orEmpty().none { it.categoryLabel in selectedLabels }) return

        launchUserMutation {
            val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return@launchUserMutation
            val assignments = loaded.cloudSuitePlan?.categoryLabels.orEmpty()
                .filter { it.categoryLabel in selectedLabels }
            if (assignments.isEmpty()) return@launchUserMutation

            runWithPremiumGate {
                _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                    "Creating ${selectedLabels.size} business category labels..."
                )
                try {
                    val outcome = repository.assignBusinessCategoryLabelsDetailed(assignments)
                    val confirmedKeys = outcome.confirmedAssignmentKeys
                    if (confirmedKeys.isNotEmpty()) {
                        appliedCategoryLabels.addAll(confirmedKeys)
                        persistAppliedLabels()
                        refreshPlansAfterMutation(loaded.contacts)
                    }

                    if (outcome.newlyAssignedKeys.isEmpty()) {
                        if (outcome.alreadyAssignedKeys.isNotEmpty() && confirmedKeys.size >= assignments.size) {
                            _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                                title = "Labels Already Applied",
                                summary = "Selected business contacts are already assigned to their category groups."
                            )
                        } else {
                            _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                                "Could not create category labels for ${assignments.size - confirmedKeys.size} contacts. Check Contacts permissions or account support."
                            )
                        }
                        return@runWithPremiumGate false
                    }

                    val skippedCount = assignments.size - confirmedKeys.size
                    val appliedGroupCount = assignments
                        .filter { categoryAssignmentKey(it) in outcome.newlyAssignedKeys }
                        .map { it.categoryLabel }
                        .distinct()
                        .size
                        .coerceAtLeast(1)
                    val summary = if (skippedCount > 0) {
                        "Assigned ${outcome.newlyAssignedContactCount} business contacts across $appliedGroupCount contact groups ($skippedCount unsupported/read-only left for retry)."
                    } else {
                        "Assigned ${outcome.newlyAssignedContactCount} business contacts across $appliedGroupCount searchable contact groups."
                    }
                    _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                        title = "Smart Business Labels Applied!",
                        summary = summary
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                        e.message ?: "Failed to create business category labels"
                    )
                    false
                }
            }
        }
    }

    /**
     * Tool 4: Remove inactive secondary phone numbers while keeping active WhatsApp numbers intact.
     */
    fun applyDeadSecondaryNumberCleanup(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty() || isUserMutationActive) return
        val repository = activeContactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Phone number cleanup is unavailable")
            return
        }
        val initialLoaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        if (initialLoaded.cloudSuitePlan?.deadSecondaryNumbers.orEmpty().none { it.contactId in selectedContactIds }) return

        launchUserMutation {
            val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return@launchUserMutation
            val selectedCandidates = loaded.cloudSuitePlan?.deadSecondaryNumbers.orEmpty()
                .filter { it.contactId in selectedContactIds }
            if (selectedCandidates.isEmpty()) return@launchUserMutation

            runWithPremiumGate {
                val totalNumbers = selectedCandidates.sumOf { it.inactiveNumbersToRemove.size }
                _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                    "Removing $totalNumbers inactive secondary numbers..."
                )
                try {
                    val removals = selectedCandidates.associate { it.contactId to it.inactiveNumbersToRemove }
                    val pruned = repository.pruneSecondaryNumbers(removals)
                    if (!pruned) {
                        _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                            "Could not remove secondary numbers. Active primary numbers were kept untouched."
                        )
                        return@runWithPremiumGate false
                    }
                    refreshPlansAfterMutation(loaded.contacts)
                    _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                        title = "Secondary Numbers Cleaned!",
                        summary = "Removed $totalNumbers inactive numbers from ${removals.size} contacts while keeping active WhatsApp numbers. Undo anytime in History."
                    )
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                        e.message ?: "Failed to clean secondary numbers"
                    )
                    false
                }
            }
        }
    }

    private suspend fun refreshLoadedContactsSilently(
        source: Live,
        latestProgress: BusinessDetectionProgress?
    ) {
        // Wait if an in-flight user mutation is running before fetching & updating plans
        if (mutationMutex.isLocked) {
            mutationMutex.withLock { /* wait for active mutation */ }
        }

        val response = source.api.getAllContacts(deviceId)
        if (!response.success) return

        mutationMutex.withLock {
            val nonWhatsAppCount = source.dao.countNonWhatsApp()
            val (syncPlan, suitePlan) = buildSyncAndCloudPlans(source, response.contacts)
            _state.update { current ->
                if (current is WhatsAppContactsState.Loaded) {
                    current.copy(
                        contacts = response.contacts,
                        businessCount = response.businessCount,
                        personalCount = response.personalCount,
                        totalCount = response.total,
                        nonWhatsAppCount = nonWhatsAppCount,
                        hasMore = false,
                        businessDetectionProgress = latestProgress,
                        nameSyncPlan = syncPlan,
                        cloudSuitePlan = suitePlan
                    )
                } else {
                    current
                }
            }
        }
    }

    private fun startBusinessDetectionPolling() {
        val source = live ?: return
        businessDetectionJob?.cancel()
        businessDetectionJob = viewModelScope.launch {
            while (isActive) {
                delay(5000)

                try {
                    val status = source.api.getSessionStatus(deviceId)
                    val progress = status.businessDetectionProgress

                    _state.update { currentState ->
                        if (currentState is WhatsAppContactsState.Loaded) {
                            currentState.copy(businessDetectionProgress = progress)
                        } else {
                            currentState
                        }
                    }

                    if (progress?.done == true || progress?.inProgress != true) {
                        refreshLoadedContactsSilently(source, progress)
                        break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Continue polling on transient errors
                }
            }
        }
    }

    fun selectTab(tab: ContactsTab) {
        _selectedTab.update { tab }
    }

    fun getFilteredContacts(): List<WhatsAppContact> {
        val currentState = _state.value
        if (currentState !is WhatsAppContactsState.Loaded) return emptyList()

        return when (_selectedTab.value) {
            ContactsTab.ALL -> currentState.contacts
            ContactsTab.BUSINESS -> currentState.contacts.filter { it.isBusiness }
            ContactsTab.PERSONAL -> currentState.contacts.filter { !it.isBusiness }
        }
    }

    fun exportToCsv() {
        launchExport(
            contactsProvider = ::getFilteredContacts,
            fileName = "whatsapp_contacts.csv",
            mimeType = ExportFormat.CSV.mimeType,
            formatLabel = "CSV",
            builder = ::buildCsvString
        )
    }

    fun exportToVCard() {
        launchExport(
            contactsProvider = ::getFilteredContacts,
            fileName = "whatsapp_contacts.vcf",
            mimeType = ExportFormat.VCARD.mimeType,
            formatLabel = "vCard",
            builder = ::buildVCardString
        )
    }

    /**
     * Export only unsaved + number-only contacts with their WhatsApp names as a preview vCard (.vcf).
     */
    fun exportNameSyncPreviewToVCard() {
        launchExport(
            contactsProvider = {
                (_state.value as? WhatsAppContactsState.Loaded)
                    ?.nameSyncPlan
                    ?.previewContacts
                    .orEmpty()
            },
            fileName = "whatsapp_names_preview.vcf",
            mimeType = ExportFormat.VCARD.mimeType,
            formatLabel = "WhatsApp Names vCard Preview",
            builder = ::buildVCardString
        )
    }

    /**
     * Export only unsaved + number-only contacts with their WhatsApp names as a preview CSV.
     */
    fun exportNameSyncPreviewToCsv() {
        launchExport(
            contactsProvider = {
                (_state.value as? WhatsAppContactsState.Loaded)
                    ?.nameSyncPlan
                    ?.previewContacts
                    .orEmpty()
            },
            fileName = "whatsapp_names_preview.csv",
            mimeType = ExportFormat.CSV.mimeType,
            formatLabel = "WhatsApp Names CSV Preview",
            builder = ::buildCsvString
        )
    }

    private fun launchExport(
        contactsProvider: () -> List<WhatsAppContact>,
        fileName: String,
        mimeType: String,
        formatLabel: String,
        builder: (List<WhatsAppContact>) -> String
    ) {
        if (contactsProvider().isEmpty()) return
        exportJob?.cancel()
        exportJob = viewModelScope.launch {
            val contacts = contactsProvider()
            if (contacts.isEmpty()) return@launch
            runWithPremiumGate {
                val content = withContext(Dispatchers.Default) {
                    builder(contacts)
                }
                _exportData.update { content }
                _exportPayload.update {
                    WhatsAppExportPayload(
                        content = content,
                        fileName = fileName,
                        mimeType = mimeType,
                        formatLabel = formatLabel,
                        contactCount = contacts.size
                    )
                }
                true
            }
        }
    }

    internal fun buildCsvString(contacts: List<WhatsAppContact>): String {
        val sb = StringBuilder()
        sb.appendLine("Phone Number,WhatsApp Name,Saved Name,Push Name,Verified Name,Is Business,Category,Email,Website,Address")

        for (contact in contacts) {
            val phoneNumber = ExportUtils.escapeCsvValue(contact.phoneNumber, isPhoneField = true)
            val effectiveName = ExportUtils.escapeCsvValue(contact.effectiveDisplayName)
            val name = ExportUtils.escapeCsvValue(contact.name ?: "")
            val pushName = ExportUtils.escapeCsvValue(contact.pushName ?: "")
            val verifiedName = ExportUtils.escapeCsvValue(contact.verifiedName ?: "")
            val category = ExportUtils.escapeCsvValue(contact.businessProfile?.category ?: "")
            val email = ExportUtils.escapeCsvValue(contact.businessProfile?.email ?: "")
            val website = ExportUtils.escapeMultiValueCsv(contact.businessProfile?.website ?: emptyList())
            val address = ExportUtils.escapeCsvValue(contact.businessProfile?.address ?: "")

            sb.appendLine("$phoneNumber,$effectiveName,$name,$pushName,$verifiedName,${contact.isBusiness},$category,$email,$website,$address")
        }
        return sb.toString()
    }

    internal fun buildVCardString(contacts: List<WhatsAppContact>): String {
        val sb = StringBuilder()

        for (contact in contacts) {
            sb.appendLine("BEGIN:VCARD")
            sb.appendLine("VERSION:3.0")

            val displayName = contact.effectiveDisplayName
            sb.appendLine("FN:${ExportUtils.escapeVCardValue(displayName)}")

            if (!WhatsAppContact.isPhoneLikeDisplayName(displayName)) {
                sb.appendLine("N:;${ExportUtils.escapeVCardValue(displayName)};;;")
            }

            sb.appendLine("TEL;TYPE=CELL:${ExportUtils.escapeVCardValue(contact.phoneNumber)}")

            if (contact.isBusiness) {
                sb.appendLine("X-WHATSAPP-BUSINESS:TRUE")
                contact.businessProfile?.let { profile ->
                    profile.category?.let { sb.appendLine("ORG:${ExportUtils.escapeVCardValue(it)}") }
                    profile.email?.let { sb.appendLine("EMAIL:${ExportUtils.escapeVCardValue(it)}") }
                    profile.website?.forEach { sb.appendLine("URL:${ExportUtils.escapeVCardValue(it)}") }
                    profile.address?.let { sb.appendLine("ADR:;;${ExportUtils.escapeVCardValue(it)};;;;") }
                    profile.description?.let { sb.appendLine("NOTE:${ExportUtils.escapeVCardValue(it)}") }
                }
            }

            sb.appendLine("END:VCARD")
            sb.appendLine()
        }
        return sb.toString()
    }

    override fun onCleared() {
        super.onCleared()
        businessDetectionJob?.cancel()
        exportJob?.cancel()
        businessDetectionJob = null
        exportJob = null
    }

    fun clearExportData() {
        _exportData.update { null }
        _exportPayload.update { null }
    }

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"
        private const val KEY_APPLIED_ENRICHMENTS_PREFIX = "whatsapp_applied_enrichments_"
        private const val KEY_APPLIED_LABELS_PREFIX = "whatsapp_applied_labels_"
    }
}
