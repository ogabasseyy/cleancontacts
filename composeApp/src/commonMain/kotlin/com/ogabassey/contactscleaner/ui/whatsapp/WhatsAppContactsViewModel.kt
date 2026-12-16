package com.ogabassey.contactscleaner.ui.whatsapp

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.BusinessDetectionProgress
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.util.ExportUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import com.russhwolf.settings.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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
        val businessDetectionProgress: BusinessDetectionProgress? = null
    ) : WhatsAppContactsState
    @Immutable data class Error(val message: String) : WhatsAppContactsState
}

/**
 * Tab filter for contacts display.
 */
enum class ContactsTab {
    ALL, BUSINESS, PERSONAL
}

/**
 * ViewModel for WhatsApp contacts screen.
 * Fetches contacts from the linked WhatsApp session and enables export.
 */
class WhatsAppContactsViewModel private constructor(
    private val live: Live?,
    private val samples: (suspend () -> WhatsAppContactsState.Loaded)?
) : ViewModel() {
    private class Live(val api: WhatsAppDetectorRepository, val settings: Settings, val dao: ContactDao)

    constructor(whatsAppRepository: WhatsAppDetectorRepository, settings: Settings, contactDao: ContactDao) :
        this(Live(whatsAppRepository, settings, contactDao), null)

    internal constructor(samples: suspend () -> WhatsAppContactsState.Loaded) : this(null, samples)

    private val _state = MutableStateFlow<WhatsAppContactsState>(WhatsAppContactsState.Loading)
    val state: StateFlow<WhatsAppContactsState> = _state.asStateFlow()

    private val _selectedTab = MutableStateFlow(ContactsTab.ALL)
    val selectedTab: StateFlow<ContactsTab> = _selectedTab.asStateFlow()

    private val _exportData = MutableStateFlow<String?>(null)
    val exportData: StateFlow<String?> = _exportData.asStateFlow()

    // 2026 Best Practice: Track polling job to prevent multiple concurrent pollers
    private var businessDetectionJob: Job? = null

    /**
     * 2026 Best Practice: Expose filtered contacts as a derived StateFlow.
     * Computed once per state change, not on every recomposition.
     */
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

                val response = source.api.getContacts(deviceId)
                if (response.success) {
                    // 2026 Best Practice: Calculate non-WhatsApp count from phone contacts
                    // This shows phone contacts that don't have WhatsApp accounts
                    val totalPhoneContacts = source.dao.countTotal()
                    val phoneWhatsAppCount = source.dao.countWhatsApp()
                    val nonWhatsAppCount = totalPhoneContacts - phoneWhatsAppCount

                    _state.update {
                        WhatsAppContactsState.Loaded(
                            contacts = response.contacts,
                            businessCount = response.businessCount,
                            personalCount = response.personalCount,
                            totalCount = response.total,
                            nonWhatsAppCount = nonWhatsAppCount.coerceAtLeast(0),
                            hasMore = response.contacts.size < response.total,
                            businessDetectionProgress = status.businessDetectionProgress
                        )
                    }

                    // 2026 Best Practice: Poll for business detection progress if still in progress
                    if (status.businessDetectionProgress?.inProgress == true) {
                        startBusinessDetectionPolling()
                    }
                } else {
                    _state.update { WhatsAppContactsState.Error(response.error ?: "Failed to load contacts") }
                }
            } catch (e: Exception) {
                _state.update { WhatsAppContactsState.Error(e.message ?: "Unknown error") }
            }
        }
    }

    /**
     * 2026 Best Practice: Poll for business detection progress updates.
     * Refreshes every 5 seconds while detection is in progress.
     * Uses isActive for cooperative cancellation.
     */
    private fun startBusinessDetectionPolling() {
        val source = live ?: return
        // 2026 Best Practice: Cancel any existing polling job to prevent multiple concurrent pollers
        businessDetectionJob?.cancel()
        businessDetectionJob = viewModelScope.launch {
            // 2026 Best Practice: Use isActive for cooperative cancellation
            while (isActive) {
                delay(5000) // Poll every 5 seconds

                try {
                    val status = source.api.getSessionStatus(deviceId)
                    val progress = status.businessDetectionProgress

                    // Update progress in current state
                    _state.update { currentState ->
                        if (currentState is WhatsAppContactsState.Loaded) {
                            currentState.copy(businessDetectionProgress = progress)
                        } else {
                            currentState
                        }
                    }

                    // Stop polling when detection is complete
                    if (progress?.done == true || progress?.inProgress != true) {
                        // Reload contacts to get final business flags
                        loadContacts()
                        break
                    }
                } catch (e: CancellationException) {
                    // 2026 Best Practice: Always rethrow CancellationException
                    throw e
                } catch (e: Exception) {
                    // Ignore polling errors, continue polling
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

    /**
     * Export contacts to CSV format.
     * 2026 Best Practice: Uses shared ExportUtils for RFC 4180 compliant escaping.
     */
    fun exportToCsv(): String {
        val contacts = getFilteredContacts()
        val sb = StringBuilder()
        sb.appendLine("Phone Number,Name,Push Name,Is Business,Category,Email,Website,Address")

        for (contact in contacts) {
            val phoneNumber = ExportUtils.escapeCsvValue(contact.phoneNumber, isPhoneField = true)
            val name = ExportUtils.escapeCsvValue(contact.name ?: "")
            val pushName = ExportUtils.escapeCsvValue(contact.pushName ?: "")
            val category = ExportUtils.escapeCsvValue(contact.businessProfile?.category ?: "")
            val email = ExportUtils.escapeCsvValue(contact.businessProfile?.email ?: "")
            val website = ExportUtils.escapeMultiValueCsv(contact.businessProfile?.website ?: emptyList())
            val address = ExportUtils.escapeCsvValue(contact.businessProfile?.address ?: "")

            sb.appendLine("$phoneNumber,$name,$pushName,${contact.isBusiness},$category,$email,$website,$address")
        }

        val csv = sb.toString()
        _exportData.update { csv }
        return csv
    }

    /**
     * Export contacts to vCard format.
     * 2026 Best Practice: Uses shared ExportUtils for RFC 6350 compliant escaping.
     */
    fun exportToVCard(): String {
        val contacts = getFilteredContacts()
        val sb = StringBuilder()

        for (contact in contacts) {
            sb.appendLine("BEGIN:VCARD")
            sb.appendLine("VERSION:3.0")

            val displayName = contact.name ?: contact.pushName ?: contact.phoneNumber
            sb.appendLine("FN:${ExportUtils.escapeVCardValue(displayName)}")

            // 2026 Fix: Use local variable for smart cast across module boundaries
            val contactName = contact.name
            if (contactName != null) {
                sb.appendLine("N:;${ExportUtils.escapeVCardValue(contactName)};;;")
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
        return vcard
    }

    fun clearExportData() {
        _exportData.update { null }
    }

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"
    }
}
