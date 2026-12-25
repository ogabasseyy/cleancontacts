package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.BusinessDetectionProgress
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlan
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlanner
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.util.ExportFormat
import com.ogabassey.contactscleaner.util.ExportUtils
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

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
        val nameSyncPlan: WhatsAppNameSyncPlan? = null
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
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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
                    val totalPhoneContacts = source.dao.countTotal()
                    val phoneWhatsAppCount = source.dao.countWhatsApp()
                    val nonWhatsAppCount = (totalPhoneContacts - phoneWhatsAppCount).coerceAtLeast(0)
                    val syncPlan = buildNameSyncPlan(source, response.contacts)

                    _state.update {
                        WhatsAppContactsState.Loaded(
                            contacts = response.contacts,
                            businessCount = response.businessCount,
                            personalCount = response.personalCount,
                            totalCount = response.total,
                            nonWhatsAppCount = nonWhatsAppCount,
                            hasMore = false,
                            businessDetectionProgress = status.businessDetectionProgress,
                            nameSyncPlan = syncPlan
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

    private suspend fun buildNameSyncPlan(
        source: Live,
        whatsAppContacts: List<WhatsAppContact>
    ): WhatsAppNameSyncPlan {
        val localContacts = source.dao.getAllContacts()
        val accountGroups = source.dao.getAccountGroups()
        return WhatsAppNameSyncPlanner.plan(
            whatsAppContacts = whatsAppContacts,
            existingPhoneContacts = localContacts,
            accountGroups = accountGroups
        )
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

                val refreshedPlan = buildNameSyncPlan(source, loaded.contacts)
                val totalPhoneContacts = source.dao.countTotal()
                val phoneWhatsAppCount = source.dao.countWhatsApp()
                val nonWhatsAppCount = (totalPhoneContacts - phoneWhatsAppCount).coerceAtLeast(0)

                _state.update { current ->
                    if (current is WhatsAppContactsState.Loaded) {
                        current.copy(
                            nonWhatsAppCount = nonWhatsAppCount,
                            nameSyncPlan = refreshedPlan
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
