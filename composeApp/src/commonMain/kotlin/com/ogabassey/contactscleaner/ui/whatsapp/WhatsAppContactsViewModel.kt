package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.BusinessDetectionProgress
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.repository.WhatsAppCloudSuitePlanner
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlan
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlanner
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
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
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
)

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
    private val samples: (suspend () -> WhatsAppContactsState.Loaded)?
) : ViewModel() {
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
        contactRepository: ContactRepository? = null
    ) : this(Live(whatsAppRepository, settings, contactDao, contactRepository), null)

    internal constructor(samples: suspend () -> WhatsAppContactsState.Loaded) : this(null, samples)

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

    private var businessDetectionJob: Job? = null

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

    private suspend fun buildSyncAndCloudPlans(
        source: Live,
        whatsAppContacts: List<WhatsAppContact>
    ): Pair<WhatsAppNameSyncPlan, WhatsAppCloudSuitePlan> = withContext(Dispatchers.Default) {
        val localContacts = source.dao.getAllContacts()
        val accountGroups = source.dao.getAccountGroups()
        val cachedAccuracy = source.api.getCachedAccuracyResults()
        val namePlan = WhatsAppNameSyncPlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = localContacts,
            accountGroups = accountGroups
        )
        val cloudPlan = WhatsAppCloudSuitePlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = localContacts,
            cachedWhatsAppResults = cachedAccuracy
        )
        namePlan to cloudPlan
    }

    /**
     * Save unsaved WhatsApp numbers and rename phone-number-only contacts using their WhatsApp names.
     */
    fun saveWhatsAppNamesToDeviceContacts() {
        val source = live ?: return
        val repository = source.contactRepository ?: run {
            _saveNamesState.value = SaveWhatsAppNamesState.Error("Contact saving is unavailable")
            return
        }
        val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        val plan = loaded.nameSyncPlan ?: return
        if (plan.totalActionableCount == 0) return

        viewModelScope.launch {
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
                    val inserted = repository.saveContacts(plan.newContactsToSave)
                    if (!inserted) {
                        _saveNamesState.value = SaveWhatsAppNamesState.Error(
                            "Could not save new contacts. Please ensure Contacts write permission is granted."
                        )
                        return@launch
                    }
                    savedNew = plan.newCount
                }

                if (plan.existingContactsToRename.isNotEmpty()) {
                    _saveNamesState.value = SaveWhatsAppNamesState.Saving(
                        "Updating ${plan.renameCount} number-only contacts with WhatsApp names..."
                    )
                    val updated = repository.updateContactDisplayNames(plan.existingContactsToRename)
                    if (!updated) {
                        _saveNamesState.value = SaveWhatsAppNamesState.Error(
                            "Could not update existing number-only contacts. Please check Contacts permission."
                        )
                        return@launch
                    }
                    renamedExisting = plan.renameCount
                }

                val (refreshedPlan, refreshedSuitePlan) = buildSyncAndCloudPlans(source, loaded.contacts)
                val nonWhatsAppCount = source.dao.countNonWhatsApp()

                _state.update { current ->
                    if (current is WhatsAppContactsState.Loaded) {
                        current.copy(
                            nonWhatsAppCount = nonWhatsAppCount,
                            nameSyncPlan = refreshedPlan,
                            cloudSuitePlan = refreshedSuitePlan
                        )
                    } else {
                        current
                    }
                }

                _saveNamesState.value = SaveWhatsAppNamesState.Success(
                    savedNewCount = savedNew,
                    renamedExistingCount = renamedExisting
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _saveNamesState.value = SaveWhatsAppNamesState.Error(
                    e.message ?: "Failed to save WhatsApp contact names"
                )
            }
        }
    }

    fun dismissSaveNamesStatus() {
        _saveNamesState.value = SaveWhatsAppNamesState.Idle
    }

    fun dismissCloudSuiteActionStatus() {
        _cloudSuiteActionState.value = CloudSuiteActionState.Idle
    }

    private suspend fun refreshPlansAfterMutation(source: Live, contacts: List<WhatsAppContact>) {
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
     * Tool 1: Replace selected placeholder / nickname contact names with official WhatsApp names.
     */
    fun applyNicknameUpgrades(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty()) return
        val source = live ?: return
        val repository = source.contactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact editing is unavailable")
            return
        }
        val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        val candidates = loaded.cloudSuitePlan?.nicknameUpgrades.orEmpty()
            .filter { it.contactId in selectedContactIds }
        if (candidates.isEmpty()) return

        viewModelScope.launch {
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
                    return@launch
                }
                refreshPlansAfterMutation(source, loaded.contacts)
                _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                    title = "Contact Names Upgraded!",
                    summary = "Updated ${updates.size} contacts with official WhatsApp names. Undo anytime in History."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                    e.message ?: "Failed to upgrade contact names"
                )
            }
        }
    }

    /**
     * Tool 2: Enrich selected contacts with WhatsApp Business profile details.
     */
    fun applyBusinessProfileEnrichments(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty()) return
        val source = live ?: return
        val repository = source.contactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact enrichment is unavailable")
            return
        }
        val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        val enrichments = loaded.cloudSuitePlan?.businessEnrichments.orEmpty()
            .filter { it.contactId in selectedContactIds }
        if (enrichments.isEmpty()) return

        viewModelScope.launch {
            _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                "Enriching ${enrichments.size} business contacts..."
            )
            try {
                val enriched = repository.enrichContactsWithBusinessProfiles(enrichments)
                if (!enriched) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                        "Could not enrich business contacts. Please check Contacts write permission."
                    )
                    return@launch
                }
                refreshPlansAfterMutation(source, loaded.contacts)
                _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                    title = "Business Profiles Enriched!",
                    summary = "Populated missing business details (company, category, email, website, or address) on ${enrichments.size} contacts."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                    e.message ?: "Failed to enrich business profiles"
                )
            }
        }
    }

    /**
     * Tool 3: Create and assign native Google / Device Contact Group labels by WhatsApp Business category.
     */
    fun applyBusinessCategoryLabels(selectedLabels: Set<String>) {
        if (selectedLabels.isEmpty()) return
        val source = live ?: return
        val repository = source.contactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Contact group labeling is unavailable")
            return
        }
        val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        val assignments = loaded.cloudSuitePlan?.categoryLabels.orEmpty()
            .filter { it.categoryLabel in selectedLabels }
        if (assignments.isEmpty()) return

        viewModelScope.launch {
            _cloudSuiteActionState.value = CloudSuiteActionState.Running(
                "Creating ${selectedLabels.size} business category labels..."
            )
            try {
                val assignedCount = repository.assignBusinessCategoryLabels(assignments)
                if (assignedCount <= 0) {
                    _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                        title = "Business Labels Up to Date",
                        summary = "Selected business contacts are already assigned to their category groups."
                    )
                    return@launch
                }
                refreshPlansAfterMutation(source, loaded.contacts)
                _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                    title = "Smart Business Labels Applied!",
                    summary = "Assigned $assignedCount business contacts across ${selectedLabels.size} searchable contact groups."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                    e.message ?: "Failed to create business category labels"
                )
            }
        }
    }

    /**
     * Tool 4: Remove inactive secondary phone numbers while keeping active WhatsApp numbers intact.
     */
    fun applyDeadSecondaryNumberCleanup(selectedContactIds: Set<Long>) {
        if (selectedContactIds.isEmpty()) return
        val source = live ?: return
        val repository = source.contactRepository ?: run {
            _cloudSuiteActionState.value = CloudSuiteActionState.Error("Phone number cleanup is unavailable")
            return
        }
        val loaded = _state.value as? WhatsAppContactsState.Loaded ?: return
        val selectedCandidates = loaded.cloudSuitePlan?.deadSecondaryNumbers.orEmpty()
            .filter { it.contactId in selectedContactIds }
        if (selectedCandidates.isEmpty()) return

        viewModelScope.launch {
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
                    return@launch
                }
                refreshPlansAfterMutation(source, loaded.contacts)
                _cloudSuiteActionState.value = CloudSuiteActionState.Success(
                    title = "Secondary Numbers Cleaned!",
                    summary = "Removed $totalNumbers inactive numbers from ${removals.size} contacts while keeping active WhatsApp numbers. Undo anytime in History."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _cloudSuiteActionState.value = CloudSuiteActionState.Error(
                    e.message ?: "Failed to clean secondary numbers"
                )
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
                        loadContacts()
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

    fun exportToCsv(): String {
        val contacts = getFilteredContacts()
        return buildCsvPayload(
            contacts = contacts,
            fileName = "whatsapp_contacts.csv",
            formatLabel = "CSV"
        )
    }

    fun exportToVCard(): String {
        val contacts = getFilteredContacts()
        return buildVCardPayload(
            contacts = contacts,
            fileName = "whatsapp_contacts.vcf",
            formatLabel = "vCard"
        )
    }

    /**
     * Export only unsaved + number-only contacts with their WhatsApp names as a preview vCard (.vcf).
     */
    fun exportNameSyncPreviewToVCard(): String {
        val loaded = _state.value as? WhatsAppContactsState.Loaded
        val preview = loaded?.nameSyncPlan?.previewContacts.orEmpty()
        return buildVCardPayload(
            contacts = preview,
            fileName = "whatsapp_names_preview.vcf",
            formatLabel = "WhatsApp Names vCard Preview"
        )
    }

    /**
     * Export only unsaved + number-only contacts with their WhatsApp names as a preview CSV.
     */
    fun exportNameSyncPreviewToCsv(): String {
        val loaded = _state.value as? WhatsAppContactsState.Loaded
        val preview = loaded?.nameSyncPlan?.previewContacts.orEmpty()
        return buildCsvPayload(
            contacts = preview,
            fileName = "whatsapp_names_preview.csv",
            formatLabel = "WhatsApp Names CSV Preview"
        )
    }

    private fun buildCsvPayload(
        contacts: List<WhatsAppContact>,
        fileName: String,
        formatLabel: String
    ): String {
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

        val csv = sb.toString()
        _exportData.update { csv }
        _exportPayload.update {
            WhatsAppExportPayload(
                content = csv,
                fileName = fileName,
                mimeType = ExportFormat.CSV.mimeType,
                formatLabel = formatLabel,
                contactCount = contacts.size
            )
        }
        return csv
    }

    private fun buildVCardPayload(
        contacts: List<WhatsAppContact>,
        fileName: String,
        formatLabel: String
    ): String {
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

        val vcard = sb.toString()
        _exportData.update { vcard }
        _exportPayload.update {
            WhatsAppExportPayload(
                content = vcard,
                fileName = fileName,
                mimeType = ExportFormat.VCARD.mimeType,
                formatLabel = formatLabel,
                contactCount = contacts.size
            )
        }
        return vcard
    }

    fun clearExportData() {
        _exportData.update { null }
        _exportPayload.update { null }
    }

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"
    }
}
