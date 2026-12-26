
package com.ogabassey.contactscleaner.ui.whatsapp
import com.ogabassey.contactscleaner.util.extractDigitsAndPlus


import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.SessionStatus
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppCheckProgress
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppSyncProgress
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * State for WhatsApp linking flow.
 * 2026 Best Practice: Use sealed interface with data object for stateless states.
 * @Immutable helps Compose compiler skip unnecessary recompositions.
 */
@Immutable
sealed interface WhatsAppLinkState {
    data object NotLinked : WhatsAppLinkState
    data object Checking : WhatsAppLinkState
    @Immutable data class RequestingCode(val phoneNumber: String) : WhatsAppLinkState {
        // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
        override fun toString(): String = "RequestingCode(phoneNumber=***REDACTED***)"
    }
    @Immutable data class WaitingForPairing(val code: String, val phoneNumber: String) : WhatsAppLinkState {
        // 2026 Security Fix: Override toString to prevent accidental logging of PII & auth code (CWE-532)
        override fun toString(): String = "WaitingForPairing(code=***REDACTED***, phoneNumber=***REDACTED***)"
    }
    data object Connected : WhatsAppLinkState
    @Immutable data class Error(val message: String) : WhatsAppLinkState
}

/**
 * State for WhatsApp contacts sync progress.
 */
@Immutable
sealed interface SyncState {
    data object Idle : SyncState
    @Immutable data class Syncing(val synced: Int, val total: Int, val percent: Int) : SyncState
    @Immutable data class Complete(val totalCount: Int, val businessCount: Int, val personalCount: Int) : SyncState
    @Immutable data class Error(val message: String) : SyncState
}

/**
 * Check mode for WhatsApp live accuracy verification:
 * - [FAST_DELTA]: ~5-10x faster on Android — checks only local Non-WhatsApp, Format-Issue,
 *   and Multi-Number contacts not yet verified in cache, merging into existing cache.
 * - [FULL_AUDIT]: Checks every unique phone number in the address book from scratch,
 *   catching both false Non-WhatsApp contacts and stale/deactivated old WhatsApp numbers.
 */
enum class AccuracyCheckMode {
    FAST_DELTA,
    FULL_AUDIT
}

/**
 * State for explicit local-number WhatsApp checking.
 */
@Immutable
sealed interface AccuracyState {
    data object Idle : AccuracyState
    @Immutable data class Checking(
        val checked: Int,
        val total: Int,
        val whatsAppCount: Int,
        val percent: Int,
        val mode: AccuracyCheckMode = AccuracyCheckMode.FAST_DELTA
    ) : AccuracyState
    @Immutable data class Complete(
        val totalChecked: Int,
        val whatsAppCount: Int,
        val updatedCount: Int,
        val mode: AccuracyCheckMode = AccuracyCheckMode.FAST_DELTA
    ) : AccuracyState
    @Immutable data class Error(val message: String) : AccuracyState
}

/**
 * ViewModel for WhatsApp linking flow.
 * Manages the state of linking a user's WhatsApp account via pairing code.
 *
 * Multi-Session Support: Each device gets a unique session ID stored in Settings.
 * This allows multiple users to link their WhatsApp independently.
 */
class WhatsAppLinkViewModel(
    private val whatsAppRepository: WhatsAppDetectorRepository,
    private val settings: Settings,
    private val contactRepository: ContactRepository
) : ViewModel() {

    // 2026 Best Practice: Start with NotLinked to avoid spinner flash on screen open
    private val _state = MutableStateFlow<WhatsAppLinkState>(WhatsAppLinkState.NotLinked)
    val state: StateFlow<WhatsAppLinkState> = _state.asStateFlow()

    private val _pairingCodeExpiration = MutableStateFlow<Long?>(null)
    val pairingCodeExpiration: StateFlow<Long?> = _pairingCodeExpiration.asStateFlow()

    // Sync state for caching WhatsApp contacts after linking
    private val _syncState = MutableStateFlow<SyncState>(SyncState.Idle)
    val syncState: StateFlow<SyncState> = _syncState.asStateFlow()

    private val _accuracyState = MutableStateFlow<AccuracyState>(AccuracyState.Idle)
    val accuracyState: StateFlow<AccuracyState> = _accuracyState.asStateFlow()

    private var pollingJob: Job? = null
    private var timerJob: Job? = null
    private var wsJob: Job? = null
    private var syncJob: Job? = null
    private var accuracyJob: Job? = null
    private var lastAppliedCacheSyncMillis: Long = 0L

    /**
     * Unique device/session ID for multi-session support.
     * Generated once and persisted in Settings.
     */
    private val deviceId: String by lazy {
        settings.getStringOrNull(KEY_DEVICE_ID) ?: generateDeviceId().also {
            settings.putString(KEY_DEVICE_ID, it)
        }
    }

    private var wasConnected: Boolean
        get() = settings.getBoolean(KEY_WAS_CONNECTED, false)
        set(value) {
            settings.putBoolean(KEY_WAS_CONNECTED, value)
        }

    init {
        checkConnectionStatus()
    }

    /**
     * Generate a unique device ID using UUID v4.
     * 2026 Best Practice: Use kotlin.uuid.Uuid for cryptographically secure IDs.
     */
    @OptIn(ExperimentalUuidApi::class)
    private fun generateDeviceId(): String = Uuid.random().toString()

    /**
     * Check if WhatsApp is already connected for this device.
     * 2026 Best Practice: Silent background check - no spinner, only update if connected.
     */
    fun checkConnectionStatus() {
        viewModelScope.launch {
            try {
                val status = whatsAppRepository.getSessionStatus(deviceId)
                if (status.connected) {
                    handleVerifiedConnection(status)
                } else if (!status.connected && !status.isTransportError && shouldClearDisconnectedState()) {
                    clearStaleConnectedState()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Silently fail - stay on current state
            }
        }
    }

    private fun canonicalPhoneDigits(phone: String?): String? {
        return phone
            ?.substringBefore('@')
            ?.substringBefore(':')
            ?.filter { it.isDigit() }
            ?.takeIf { it.isNotEmpty() }
    }

    private suspend fun handleVerifiedConnection(
        status: SessionStatus,
        fallbackPairingPhone: String? = null,
        forceFreshSync: Boolean = false
    ) {
        val previousState = _state.value
        val alreadyConnected = previousState is WhatsAppLinkState.Connected
        val wasWaitingForPairing = previousState is WhatsAppLinkState.WaitingForPairing
        val pendingPhone = fallbackPairingPhone
            ?: (previousState as? WhatsAppLinkState.WaitingForPairing)?.phoneNumber
            ?: (previousState as? WhatsAppLinkState.RequestingCode)?.phoneNumber

        timerJob?.cancel()
        timerJob = null
        val jobToStop = pollingJob
        pollingJob = null
        if (jobToStop != null && currentCoroutineContext()[Job] !== jobToStop) {
            jobToStop.cancel()
        }
        _pairingCodeExpiration.value = null
        wasConnected = true

        val statusPhoneDigits = canonicalPhoneDigits(status.phoneNumber)
        val previousLinkedDigits = canonicalPhoneDigits(settings.getStringOrNull(KEY_LINKED_PHONE))
        val effectiveLinkedDigits = statusPhoneDigits ?: canonicalPhoneDigits(pendingPhone)
        val phoneChanged = effectiveLinkedDigits != null &&
            previousLinkedDigits != null &&
            effectiveLinkedDigits != previousLinkedDigits

        _state.update { WhatsAppLinkState.Connected }

        if (phoneChanged) {
            syncJob?.cancelAndJoin()
            syncJob = null
            accuracyJob?.cancelAndJoin()
            accuracyJob = null
            whatsAppRepository.clearCache()
            contactRepository.clearWhatsAppFlags()
            settings.putString(KEY_LINKED_PHONE, effectiveLinkedDigits)
            lastAppliedCacheSyncMillis = 0L
            _accuracyState.value = AccuracyState.Idle
            startWhatsAppSync()
        } else {
            if (effectiveLinkedDigits != null) {
                settings.putString(KEY_LINKED_PHONE, effectiveLinkedDigits)
            }
            if (forceFreshSync || wasWaitingForPairing) {
                startWhatsAppSync()
            } else if (!alreadyConnected || _syncState.value is SyncState.Idle || _syncState.value is SyncState.Error) {
                restoreCacheStateOrSync()
            }
        }
    }

    private suspend fun clearStaleConnectedState() {
        syncJob?.cancelAndJoin()
        accuracyJob?.cancelAndJoin()
        syncJob = null
        accuracyJob = null
        whatsAppRepository.clearCache()
        contactRepository.clearWhatsAppFlags()
        settings.remove(KEY_LINKED_PHONE)
        wasConnected = false
        lastAppliedCacheSyncMillis = 0L
        _syncState.value = SyncState.Idle
        _accuracyState.value = AccuracyState.Idle
        _state.update { WhatsAppLinkState.NotLinked }
    }

    private suspend fun shouldClearDisconnectedState(): Boolean {
        return _state.value is WhatsAppLinkState.Connected ||
            wasConnected ||
            whatsAppRepository.getCacheMeta() != null
    }

    private suspend fun restoreCacheStateOrSync() {
        val meta = whatsAppRepository.getCacheMeta()
        if (meta != null && whatsAppRepository.isCacheValid()) {
            if (lastAppliedCacheSyncMillis != meta.lastFullSync) {
                lastAppliedCacheSyncMillis = meta.lastFullSync
                contactRepository.recalculateWhatsAppCounts()
            }
            _syncState.value = SyncState.Complete(
                totalCount = meta.totalCount,
                businessCount = meta.businessCount,
                personalCount = meta.personalCount
            )
        } else if (syncJob?.isActive != true) {
            startWhatsAppSync()
        }
    }

    /**
     * Request a pairing code for the given phone number.
     * 2026 Best Practice: Use HTTP directly - simpler, more reliable than WebSocket.
     *
     * @param phoneNumber Phone number in E.164 format (e.g., +1234567890)
     */
    fun requestPairingCode(phoneNumber: String) {
        // Normalize phone number
        val normalizedNumber = normalizePhoneNumber(phoneNumber)
        if (!isValidPhoneNumber(normalizedNumber)) {
            _state.update { WhatsAppLinkState.Error("Invalid phone number format. Include country code (e.g., +1234567890)") }
            return
        }

        // Cancel any existing jobs
        wsJob?.cancel()
        pollingJob?.cancel()
        timerJob?.cancel()
        val previousSyncJob = syncJob
        val previousAccuracyJob = accuracyJob
        syncJob = null
        accuracyJob = null

        _state.update { WhatsAppLinkState.RequestingCode(normalizedNumber) }

        wsJob = viewModelScope.launch {
            try {
                previousSyncJob?.cancelAndJoin()
                previousAccuracyJob?.cancelAndJoin()
                // Clear any stale cache from a previously linked WhatsApp session before pairing starts
                whatsAppRepository.clearCache()
                lastAppliedCacheSyncMillis = 0L
                _syncState.value = SyncState.Idle
                _accuracyState.value = AccuracyState.Idle

                // Network check
                if (!whatsAppRepository.isServiceAvailable()) {
                    _state.update { WhatsAppLinkState.Error("WhatsApp service is currently unavailable. Please check your internet connection.") }
                    return@launch
                }

                // Use HTTP directly (no WebSocket on backend)
                requestPairingViaHttp(normalizedNumber)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { WhatsAppLinkState.Error(e.message ?: "Failed to request pairing code") }
            }
        }
    }

    /**
     * Request pairing code via HTTP and poll for connection status.
     */
    private suspend fun requestPairingViaHttp(normalizedNumber: String) {
        try {
            val code = whatsAppRepository.requestPairingCode(deviceId, normalizedNumber)
            if (code != null) {
                _state.update { WhatsAppLinkState.WaitingForPairing(code, normalizedNumber) }
                startPairingTimer()
                startPollingForConnection(normalizedNumber)
            } else {
                _state.update { WhatsAppLinkState.Error("Failed to get pairing code. Please try again.") }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { WhatsAppLinkState.Error(e.message ?: "Failed to request pairing code") }
        }
    }

    /**
     * Start a 20-minute countdown timer for the pairing code.
     * 2026 Best Practice: Use isActive for cancellable loops, ensureActive for cooperative cancellation.
     */
    private fun startPairingTimer() {
        timerJob?.cancel()
        val startTime = Clock.System.now().toEpochMilliseconds()
        val expirationMillis = startTime + (20 * 60 * 1000L)
        _pairingCodeExpiration.value = 1200L // 20 minutes in seconds

        timerJob = viewModelScope.launch {
            // 2026 Best Practice: Use isActive for cooperative cancellation
            while (isActive) {
                ensureActive() // Check for cancellation before each iteration
                val now = Clock.System.now().toEpochMilliseconds()
                val remainingSeconds = (expirationMillis - now) / 1000
                if (remainingSeconds <= 0) {
                    _pairingCodeExpiration.value = 0
                    _state.update { WhatsAppLinkState.Error("Pairing code expired. Please request a new one.") }
                    break
                }
                _pairingCodeExpiration.value = remainingSeconds
                delay(1000)
            }
        }
    }

    /**
     * Normalize phone number to E.164 format.
     */
    private fun normalizePhoneNumber(phone: String): String {
        // Remove spaces, dashes, parentheses
        val cleaned = phone.extractDigitsAndPlus()
        // Ensure it starts with +
        return if (cleaned.startsWith("+")) cleaned else "+$cleaned"
    }

    /**
     * Validate phone number format (basic E.164 validation).
     */
    private fun isValidPhoneNumber(phone: String): Boolean {
        // E.164: starts with +, 8-15 digits total (including country code)
        if (!phone.startsWith("+")) return false
        val digits = phone.drop(1)
        return digits.length in 8..15 && digits.all { it.isDigit() }
    }

    /**
     * Start polling for connection status after pairing code is displayed.
     * Uses exponential backoff starting at 2s, max 8s.
     * 2026 Best Practice: Use isActive and ensureActive for cooperative cancellation.
     */
    private fun startPollingForConnection(pairingPhoneNumber: String) {
        // Cancel any existing polling job
        pollingJob?.cancel()

        pollingJob = viewModelScope.launch {
            var attempts = 0
            val maxAttempts = 240 // Full 20-minute pairing code window at <=5s intervals
            var delayMs = 2000L

            while (isActive && attempts < maxAttempts) {
                ensureActive() // Check for cancellation before each iteration
                delay(delayMs)
                attempts++

                try {
                    val status = whatsAppRepository.getSessionStatus(deviceId)
                    if (status.connected) {
                        handleVerifiedConnection(
                            status = status,
                            fallbackPairingPhone = pairingPhoneNumber,
                            forceFreshSync = true
                        )
                        return@launch
                    }
                } catch (e: CancellationException) {
                    // 2026 Best Practice: Always rethrow CancellationException for cooperative cancellation
                    throw e
                } catch (e: Exception) {
                    // Continue polling on transient errors (e.g., while app is backgrounded in WhatsApp)
                }

                // Smooth backoff: 2s -> 3s -> 5s (max) for snappy detection on app switch
                delayMs = (delayMs * 1.5).toLong().coerceAtMost(5000L)
            }

            // Final check before reporting timeout in case pairing finished while backgrounded
            if (isActive) {
                val finalStatus = runCatching { whatsAppRepository.getSessionStatus(deviceId) }.getOrNull()
                if (finalStatus?.connected == true) {
                    handleVerifiedConnection(
                        status = finalStatus,
                        fallbackPairingPhone = pairingPhoneNumber,
                        forceFreshSync = true
                    )
                } else {
                    _state.update {
                        WhatsAppLinkState.Error(
                            "Pairing check timed out while waiting for WhatsApp. If you already linked in WhatsApp, tap Check Connection below."
                        )
                    }
                }
            }
        }
    }

    /**
     * Start syncing WhatsApp contacts to local cache.
     * 2026 Best Practice: Cache all 51k+ contacts locally for instant lookup during scan,
     * serialized against [accuracyJob] and prior [syncJob] via cancelAndJoin().
     */
    fun startWhatsAppSync() {
        val previousSyncJob = syncJob
        val previousAccuracyJob = accuracyJob
        accuracyJob = null
        syncJob = viewModelScope.launch {
            previousAccuracyJob?.cancelAndJoin()
            previousSyncJob?.cancelAndJoin()
            if (_accuracyState.value is AccuracyState.Checking) {
                _accuracyState.value = AccuracyState.Idle
            }
            _syncState.value = SyncState.Syncing(0, 0, 0)

            whatsAppRepository.syncAllContactsToCache(deviceId)
                .catch { e ->
                    // 2026 Best Practice: Rethrow CancellationException for structured concurrency
                    if (e is CancellationException) throw e
                    _syncState.value = SyncState.Error(e.message ?: "Sync failed")
                }
                .collect { progress ->
                    when (progress) {
                        is WhatsAppSyncProgress.InProgress -> {
                            val percent = if (progress.total > 0) {
                                ((progress.synced.toFloat() / progress.total) * 100).toInt()
                            } else 0
                            _syncState.value = SyncState.Syncing(
                                synced = progress.synced,
                                total = progress.total,
                                percent = percent
                            )
                        }
                        is WhatsAppSyncProgress.Complete -> {
                            val meta = whatsAppRepository.getCacheMeta()
                            if (meta != null) {
                                lastAppliedCacheSyncMillis = meta.lastFullSync
                            }
                            contactRepository.recalculateWhatsAppCounts()
                            _syncState.value = SyncState.Complete(
                                totalCount = progress.totalCount,
                                businessCount = progress.businessCount,
                                personalCount = progress.personalCount
                            )
                        }
                        is WhatsAppSyncProgress.Error -> {
                            _syncState.value = SyncState.Error(progress.message)
                        }
                    }
                }
        }
    }

    fun improveAccuracy(mode: AccuracyCheckMode = AccuracyCheckMode.FAST_DELTA) {
        if (syncJob?.isActive == true || _syncState.value is SyncState.Syncing) return
        val previousAccuracyJob = accuracyJob
        val finishingSyncJob = syncJob
        accuracyJob = viewModelScope.launch {
            try {
                previousAccuracyJob?.cancelAndJoin()
                finishingSyncJob?.join()
                if (syncJob?.isActive == true || _syncState.value is SyncState.Syncing) return@launch
                val status = whatsAppRepository.getSessionStatus(deviceId)
                if (!status.connected) {
                    _accuracyState.value = AccuracyState.Error("WhatsApp is not connected")
                    return@launch
                }

                val alreadyVerifiedDigits = if (mode == AccuracyCheckMode.FAST_DELTA && whatsAppRepository.isCacheValid()) {
                    whatsAppRepository.getCachedAccuracyResults().keys
                } else {
                    emptySet()
                }

                val numbers = if (mode == AccuracyCheckMode.FAST_DELTA) {
                    contactRepository.getDeltaPhoneNumbersForWhatsAppAccuracy(alreadyVerifiedDigits)
                } else {
                    contactRepository.getUniquePhoneNumbersForWhatsAppAccuracy()
                }

                if (numbers.isEmpty()) {
                    _accuracyState.value = AccuracyState.Complete(
                        totalChecked = 0,
                        whatsAppCount = 0,
                        updatedCount = 0,
                        mode = mode
                    )
                    return@launch
                }

                _accuracyState.value = AccuracyState.Checking(
                    checked = 0,
                    total = numbers.size,
                    whatsAppCount = 0,
                    percent = 0,
                    mode = mode
                )

                val pendingCheckpoint = LinkedHashMap<String, Boolean>()
                var cumulativeUpdatedCount = 0
                var checkpointedAny = false

                whatsAppRepository.checkNumbersBatch(
                    userId = deviceId,
                    numbers = numbers,
                    batchSize = 1000
                )
                    .catch { e ->
                        if (e is CancellationException) throw e
                        _accuracyState.value = AccuracyState.Error(e.message ?: "Accuracy check failed")
                    }
                    .collect { progress ->
                        when (progress) {
                            is WhatsAppCheckProgress.InProgress -> {
                                val percent = if (progress.total > 0) {
                                    ((progress.checked.toFloat() / progress.total) * 100).toInt()
                                } else 0
                                _accuracyState.value = AccuracyState.Checking(
                                    checked = progress.checked,
                                    total = progress.total,
                                    whatsAppCount = progress.whatsappCount,
                                    percent = percent,
                                    mode = mode
                                )

                                // Incremental checkpoint every 3,000 numbers in FAST_DELTA mode so large scans are resumable
                                if (mode == AccuracyCheckMode.FAST_DELTA && progress.latestBatchResults.isNotEmpty()) {
                                    pendingCheckpoint.putAll(progress.latestBatchResults)
                                    if (pendingCheckpoint.size >= 3000 && progress.checked < progress.total) {
                                        val snapshotToPersist = LinkedHashMap(pendingCheckpoint)
                                        pendingCheckpoint.clear()
                                        checkpointedAny = true
                                        whatsAppRepository.mergeCacheWithAccuracyResults(snapshotToPersist)
                                        val mergedCache = whatsAppRepository.getCachedAccuracyResults().ifEmpty { snapshotToPersist }
                                        cumulativeUpdatedCount += contactRepository.applyWhatsAppAccuracyResults(mergedCache)
                                    }
                                }
                            }
                            is WhatsAppCheckProgress.Complete -> {
                                if (mode == AccuracyCheckMode.FULL_AUDIT) {
                                    whatsAppRepository.replaceCacheWithAccuracyResults(progress.results)
                                    val fullResults = whatsAppRepository.getCachedAccuracyResults().ifEmpty { progress.results }
                                    cumulativeUpdatedCount += contactRepository.applyWhatsAppAccuracyResults(fullResults)
                                } else {
                                    if (!checkpointedAny) {
                                        whatsAppRepository.mergeCacheWithAccuracyResults(progress.results)
                                        pendingCheckpoint.clear()
                                    } else if (pendingCheckpoint.isNotEmpty()) {
                                        whatsAppRepository.mergeCacheWithAccuracyResults(pendingCheckpoint)
                                        pendingCheckpoint.clear()
                                    }
                                    val fullMergedResults = whatsAppRepository.getCachedAccuracyResults().ifEmpty { progress.results }
                                    cumulativeUpdatedCount += contactRepository.applyWhatsAppAccuracyResults(fullMergedResults)
                                }

                                val meta = whatsAppRepository.getCacheMeta()
                                if (meta != null) {
                                    lastAppliedCacheSyncMillis = meta.lastFullSync
                                }

                                _accuracyState.value = AccuracyState.Complete(
                                    totalChecked = progress.results.size,
                                    whatsAppCount = progress.whatsappCount,
                                    updatedCount = cumulativeUpdatedCount,
                                    mode = mode
                                )
                                _syncState.value = SyncState.Complete(
                                    totalCount = meta?.totalCount ?: progress.whatsappCount,
                                    businessCount = meta?.businessCount ?: 0,
                                    personalCount = meta?.personalCount ?: progress.whatsappCount
                                )
                            }
                            is WhatsAppCheckProgress.Error -> {
                                if (mode == AccuracyCheckMode.FAST_DELTA && pendingCheckpoint.isNotEmpty()) {
                                    whatsAppRepository.mergeCacheWithAccuracyResults(pendingCheckpoint)
                                    val mergedCache = whatsAppRepository.getCachedAccuracyResults().ifEmpty { pendingCheckpoint }
                                    contactRepository.applyWhatsAppAccuracyResults(mergedCache)
                                    pendingCheckpoint.clear()
                                }
                                _accuracyState.value = AccuracyState.Error(progress.message)
                            }
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _accuracyState.value = AccuracyState.Error(e.message ?: "Accuracy check failed")
            }
        }
    }

    /**
     * Stop any active pairing (WebSocket or polling) and reset to not linked state.
     * Does not tear down an active Connected session or its post-link sync/accuracy jobs.
     */
    fun cancelLinking() {
        if (_state.value is WhatsAppLinkState.Connected) return
        wsJob?.cancel()
        pollingJob?.cancel()
        timerJob?.cancel()
        syncJob?.cancel()
        accuracyJob?.cancel()
        wsJob = null
        pollingJob = null
        timerJob = null
        syncJob = null
        accuracyJob = null
        _pairingCodeExpiration.value = null
        _state.update { WhatsAppLinkState.NotLinked }
        // 2026 Best Practice: Reset sync state to avoid stale UI
        _syncState.value = SyncState.Idle
        _accuracyState.value = AccuracyState.Idle
    }

    /**
     * Disconnect the current WhatsApp session for this device.
     */
    fun disconnect() {
        viewModelScope.launch {
            try {
                syncJob?.cancelAndJoin()
                syncJob = null
                accuracyJob?.cancelAndJoin()
                accuracyJob = null

                val disconnected = whatsAppRepository.disconnect(deviceId)
                if (!disconnected) {
                    _syncState.value = SyncState.Error("Failed to disconnect")
                    return@launch
                }

                whatsAppRepository.clearCache()
                contactRepository.clearWhatsAppFlags()
                settings.remove(KEY_LINKED_PHONE)
                wasConnected = false
                lastAppliedCacheSyncMillis = 0L
                _state.update { WhatsAppLinkState.NotLinked }
                _syncState.value = SyncState.Idle
                _accuracyState.value = AccuracyState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _syncState.value = SyncState.Error("Failed to disconnect")
            }
        }
    }

    /**
     * Re-check whether the session actually connected in the background before resetting to NotLinked.
     */
    fun clearError() {
        viewModelScope.launch {
            val previousState = _state.value
            val pendingPhone = (previousState as? WhatsAppLinkState.WaitingForPairing)?.phoneNumber
                ?: (previousState as? WhatsAppLinkState.RequestingCode)?.phoneNumber
            _state.update { WhatsAppLinkState.Checking }
            try {
                val status = whatsAppRepository.getSessionStatus(deviceId)
                if (status.connected) {
                    handleVerifiedConnection(
                        status = status,
                        fallbackPairingPhone = pendingPhone,
                        forceFreshSync = previousState is WhatsAppLinkState.WaitingForPairing
                    )
                    return@launch
                } else if (!status.isTransportError && shouldClearDisconnectedState()) {
                    clearStaleConnectedState()
                    return@launch
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Fall through to NotLinked so user can request a new code
            }
            _state.update { WhatsAppLinkState.NotLinked }
        }
    }

    /**
     * 2026 Best Practice: Clear sync error state separately from main state.
     * Allows UI to reset sync error without affecting pairing state.
     */
    fun clearSyncError() {
        _syncState.value = SyncState.Idle
    }

    override fun onCleared() {
        super.onCleared()
        wsJob?.cancel()
        pollingJob?.cancel()
        timerJob?.cancel()
        syncJob?.cancel()
        accuracyJob?.cancel()
        wsJob = null
        pollingJob = null
        timerJob = null
        syncJob = null
        accuracyJob = null
    }

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"
        private const val KEY_WAS_CONNECTED = "whatsapp_was_connected"
        internal const val KEY_LINKED_PHONE = "whatsapp_linked_phone"
    }
}
