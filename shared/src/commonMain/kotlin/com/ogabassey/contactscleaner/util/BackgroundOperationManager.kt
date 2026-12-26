package com.ogabassey.contactscleaner.util

import com.ogabassey.contactscleaner.platform.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 2026 Best Practice: Singleton manager for background operations with streaming progress.
 * Allows operations to run in background while user navigates the app.
 * Supports minimize-to-bubble, real-time progress streaming, and proper job cancellation.
 */
object BackgroundOperationManager : CleanupOperations()

open class CleanupOperations {
    private val TAG = "BackgroundOperation"

    private val operationJob = SupervisorJob()
    private val operationScope = CoroutineScope(operationJob + Dispatchers.Default)

    fun close() {
        operationJob.cancel()
    }

    suspend fun closeAndJoin() {
        operationJob.cancel()
        operationJob.join()
    }

    private val _currentOperation = MutableStateFlow<BackgroundOperation?>(null)
    val currentOperation: StateFlow<BackgroundOperation?> = _currentOperation.asStateFlow()

    private val _isMinimized = MutableStateFlow(false)
    val isMinimized: StateFlow<Boolean> = _isMinimized.asStateFlow()

    private val _logEntries = MutableStateFlow<List<OperationLogEntry>>(emptyList())
    val logEntries: StateFlow<List<OperationLogEntry>> = _logEntries.asStateFlow()

    // 2026 Fix: Track the coroutine job for proper cancellation
    private var currentJob: Job? = null

    // Maximum log entries to keep for UI scrolling
    private val MAX_LOG_ENTRIES = 100

    /**
     * Launch a cleanup operation from the operation manager's own scope.
     *
     * The caller may be a screen ViewModel, but the work itself must not be a child of
     * that ViewModel; otherwise minimizing or navigating away can cancel a long-running
     * contact write while the global operation UI still shows it as background work.
     */
    fun launchOperation(
        type: OperationType,
        totalItems: Int,
        title: String? = null,
        recommendRescan: Boolean = true,
        block: suspend () -> Unit
    ): Job? {
        val job = operationScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (e: CancellationException) {
                Logger.w(TAG, "operation coroutine cancelled current=${_currentOperation.value?.summary()} reason=${e.message ?: "none"}")
                throw e
            } catch (e: Exception) {
                Logger.e(TAG, "operation coroutine failed current=${_currentOperation.value?.summary()}", e)
                complete(false, e.message ?: "Unknown error")
            }
        }

        val started = startOperation(
            type = type,
            totalItems = totalItems,
            title = title,
            job = job,
            recommendRescan = recommendRescan
        )
        if (!started) {
            job.cancel()
            return null
        }

        job.invokeOnCompletion { cause ->
            when (cause) {
                null -> {
                    Logger.d(TAG, "operation coroutine completed current=${_currentOperation.value?.summary()}")
                    if (_currentOperation.value?.status == OperationStatus.Running) {
                        Logger.w(TAG, "operation coroutine returned without explicit completion current=${_currentOperation.value?.summary()}")
                        complete(true, "Completed")
                    }
                }
                is CancellationException -> Logger.w(TAG, "operation coroutine ended cancelled current=${_currentOperation.value?.summary()} reason=${cause.message ?: "none"}")
                else -> Logger.e(TAG, "operation coroutine ended failed current=${_currentOperation.value?.summary()}", cause)
            }
        }
        job.start()
        return job
    }

    /**
     * Start a new background operation.
     * Only one operation can run at a time.
     * 2026 Fix: Use atomic update to prevent race conditions.
     *
     * @param type The type of operation
     * @param totalItems Total items to process
     * @param title Optional custom title
     * @param job The coroutine Job to enable proper cancellation
     */
    fun startOperation(type: OperationType, totalItems: Int, title: String? = null, job: Job? = null, recommendRescan: Boolean = true): Boolean {
        // Create the new operation before the atomic update
        val newOperation = BackgroundOperation(
            type = type,
            totalItems = totalItems,
            title = title ?: type.displayName,
            startTime = currentTimeMillis(),
            recommendRescan = recommendRescan
        )

        // Atomic check-and-set to prevent race conditions
        var wasStarted = false
        _currentOperation.update { current ->
            if (current?.status == OperationStatus.Running) {
                current // Already running, keep existing operation
            } else {
                wasStarted = true
                newOperation
            }
        }

        // Only reset side-effect state if we actually started a new operation
        if (wasStarted) {
            currentJob = job
            _logEntries.value = emptyList()
            _isMinimized.value = false
            Logger.i(
                TAG,
                "started id=${newOperation.id} type=${newOperation.type} totalItems=${newOperation.totalItems} hasJob=${job != null}"
            )
        } else {
            Logger.w(
                TAG,
                "start ignored because operation already running current=${_currentOperation.value?.summary()}"
            )
        }
        return wasStarted
    }

    /**
     * Register the job after operation has started (for cases where job isn't available at start).
     */
    fun registerJob(job: Job) {
        currentJob = job
        Logger.d(TAG, "registered job for current=${_currentOperation.value?.summary()}")
    }

    /**
     * Update progress with current item being processed.
     */
    fun updateProgress(processed: Int, currentItem: String? = null) {
        var updated: BackgroundOperation? = null
        _currentOperation.update { current ->
            val next = current?.copy(
                processedItems = processed,
                currentItem = currentItem,
                progress = if (current.totalItems > 0) {
                    (processed.toFloat() / current.totalItems.toFloat()).coerceIn(0f, 1f)
                } else 0f
            )
            updated = next
            next
        }
        updated?.let { operation ->
            Logger.d(
                TAG,
                "progress id=${operation.id} type=${operation.type} processed=${operation.processedItems}/${operation.totalItems} percent=${(operation.progress * 100).toInt()}"
            )
        }
    }

    /**
     * Add a log entry for streaming display.
     */
    fun addLogEntry(message: String, isSuccess: Boolean = true) {
        val entry = OperationLogEntry(
            timestamp = currentTimeMillis(),
            message = message,
            isSuccess = isSuccess
        )
        _logEntries.update { current ->
            (listOf(entry) + current).take(MAX_LOG_ENTRIES)
        }
    }

    /**
     * Mark operation as complete.
     */
    fun complete(success: Boolean, message: String? = null) {
        val before = _currentOperation.value
        currentJob = null // Clear job reference on completion
        _currentOperation.update { current ->
            current?.copy(
                status = if (success) OperationStatus.Completed else OperationStatus.Failed,
                completionMessage = message,
                progress = if (success) 1f else current.progress
            )
        }
        Logger.i(TAG, "completed success=$success before=${before?.summary()} message=${message ?: "none"}")
    }

    /**
     * Cancel the current operation.
     * 2026 Fix: Actually cancels the coroutine job, not just UI state.
     */
    fun cancel(reason: String = "unspecified") {
        val before = _currentOperation.value
        Logger.w(TAG, "cancel requested reason=$reason before=${before?.summary()} hasJob=${currentJob != null}")

        // Cancel the actual coroutine job first
        currentJob?.cancel()
        currentJob = null

        // Update UI state
        _currentOperation.update { current ->
            current?.copy(
                status = OperationStatus.Cancelled,
                completionMessage = "Operation cancelled"
            )
        }
        Logger.w(TAG, "cancelled reason=$reason after=${_currentOperation.value?.summary()}")
    }

    /**
     * Minimize the modal to a floating bubble.
     */
    fun minimize() {
        _isMinimized.value = true
        Logger.d(TAG, "minimized current=${_currentOperation.value?.summary()}")
    }

    /**
     * Maximize from bubble back to full modal.
     */
    fun maximize() {
        _isMinimized.value = false
        Logger.d(TAG, "maximized current=${_currentOperation.value?.summary()}")
    }

    /**
     * Dismiss/clear the operation (after completion or user dismissal).
     */
    fun dismiss() {
        Logger.d(TAG, "dismiss current=${_currentOperation.value?.summary()}")
        currentJob = null
        _currentOperation.value = null
        _logEntries.value = emptyList()
        _isMinimized.value = false
    }

    /**
     * Check if an operation is currently active.
     */
    fun isActive(): Boolean {
        return _currentOperation.value?.status == OperationStatus.Running
    }

    /**
     * Get estimated time remaining based on processing rate.
     * 2026 Fix: Guard against zero elapsed time to prevent divide-by-zero.
     */
    fun getEstimatedTimeRemaining(): Long? {
        val operation = _currentOperation.value ?: return null
        if (operation.processedItems == 0) return null

        val elapsed = currentTimeMillis() - operation.startTime
        // Guard against zero/negative elapsed time
        if (elapsed <= 0) return null

        val rate = operation.processedItems.toFloat() / elapsed.toFloat()
        val remaining = operation.totalItems - operation.processedItems

        return if (rate > 0) (remaining / rate).toLong() else null
    }
}

private fun BackgroundOperation.summary(): String {
    val percent = (progress * 100).toInt()
    return "id=$id type=$type status=$status processed=$processedItems/$totalItems percent=$percent"
}

/**
 * Represents a background operation with progress tracking.
 */
data class BackgroundOperation(
    val id: String = randomUUID(),
    val type: OperationType,
    val title: String,
    val totalItems: Int,
    val processedItems: Int = 0,
    val currentItem: String? = null,
    val progress: Float = 0f,
    val startTime: Long,
    val status: OperationStatus = OperationStatus.Running,
    val completionMessage: String? = null,
    val recommendRescan: Boolean = false
)

/**
 * Log entry for streaming operation progress.
 * 2026 Fix: Added unique id to prevent key collisions when multiple entries
 * have the same timestamp (within the same millisecond).
 */
data class OperationLogEntry(
    val id: String = randomUUID(),
    val timestamp: Long,
    val message: String,
    val isSuccess: Boolean = true
)

/**
 * Types of background operations.
 */
enum class OperationType(val displayName: String) {
    STANDARDIZE_FORMAT("Standardizing Formats"),
    DELETE_CONTACTS("Deleting Contacts"),
    MERGE_DUPLICATES("Merging Duplicates"),
    CONSOLIDATE_ACCOUNTS("Consolidating Accounts"),
    SCAN_CONTACTS("Scanning Contacts")
}

/**
 * Status of a background operation.
 */
enum class OperationStatus {
    Running,
    Completed,
    Failed,
    Cancelled
}

// Use platform-specific implementations from Platform.kt
internal fun currentTimeMillis(): Long = getPlatformTimeMillis()
internal fun randomUUID(): String = getPlatformUUID()
