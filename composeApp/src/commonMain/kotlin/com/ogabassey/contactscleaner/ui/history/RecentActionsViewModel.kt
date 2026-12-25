package com.ogabassey.contactscleaner.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

/**
 * Recent Actions (Undo History) ViewModel for Compose Multiplatform.
 *
 * 2026 KMP Best Practice: Platform-agnostic ViewModel with Koin DI.
 */
class RecentActionsViewModel(
    private val backupRepository: BackupRepository,
    private val contactRepository: ContactRepository
) : ViewModel() {

    val actions: StateFlow<List<Snapshot>> = backupRepository.getAllSnapshots()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _undoState = MutableStateFlow<UndoState>(UndoState.Idle)
    val undoState: StateFlow<UndoState> = _undoState.asStateFlow()

    private val _loadingSnapshotId = MutableStateFlow<Int?>(null)
    val loadingSnapshotId: StateFlow<Int?> = _loadingSnapshotId.asStateFlow()

    init {
        // Cleanup old snapshots on ViewModel init
        viewModelScope.launch {
            backupRepository.cleanupOldSnapshots()
        }
    }

    fun undoAction(snapshot: Snapshot, permanent: Boolean = false) {
        viewModelScope.launch {
            _loadingSnapshotId.value = snapshot.id
            _undoState.value = UndoState.Loading
            try {
                val result = com.ogabassey.contactscleaner.domain.usecase.UndoUseCase(
                    backupRepository, contactRepository
                ).undo(snapshot, permanent)
                if (result.isSuccess) {
                    // 2026 KMP Best Practice: Proactively refresh the scan summary so 
                    // the dashboard UI reflects the restored state immediately.
                    contactRepository.updateScanResultSummary()
                    _undoState.value = UndoState.Success(if (permanent) "Permanently deleted" else "Action undone")
                } else {
                    val reason = result.exceptionOrNull()?.message
                    _undoState.value = UndoState.Error(
                        reason ?: if (permanent) "Could not delete. Check permissions or changed cards." else "Could not undo. Scan again."
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _undoState.value = UndoState.Error(e.message ?: "Unknown error")
            } finally {
                _loadingSnapshotId.value = null
            }
        }
    }

    /**
     * Permanently deletes all TRASH snapshots in one pass and refreshes the provider cache once.
     */
    fun emptyAllTrash() {
        viewModelScope.launch {
            val trashSnapshots = actions.value.filter { it.actionType == "TRASH" }
            if (trashSnapshots.isEmpty()) return@launch

            _undoState.value = UndoState.Loading
            try {
                var deletedContacts = 0
                var deletedBatches = 0
                var failedBatches = 0

                com.ogabassey.contactscleaner.domain.usecase.UndoUseCase.mutationLock.withLock {
                    for (snapshot in trashSnapshots) {
                        val persisted = backupRepository.getSnapshotById(snapshot.id)
                        if (persisted != snapshot) continue
                        if (contactRepository.permanentlyDelete(snapshot)) {
                            backupRepository.clearLastSnapshot(snapshot.id)
                            deletedBatches++
                            deletedContacts += snapshot.contacts.size
                        } else {
                            failedBatches++
                        }
                    }
                    if (deletedBatches > 0) {
                        contactRepository.refreshAfterTrash()
                        contactRepository.updateScanResultSummary()
                    }
                }

                _undoState.value = when {
                    deletedBatches > 0 && failedBatches == 0 ->
                        UndoState.Success("Permanently deleted $deletedContacts contacts from Trash")
                    deletedBatches > 0 ->
                        UndoState.Success("Deleted $deletedContacts contacts ($failedBatches changed batch(es) kept for review)")
                    else ->
                        UndoState.Error("Could not empty Trash. Check permissions or changed cards.")
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _undoState.value = UndoState.Error(e.message ?: "Unknown error")
            }
        }
    }

    fun resetState() {
        _undoState.value = UndoState.Idle
    }
}

/**
 * State for undo operations.
 */
sealed interface UndoState {
    data object Idle : UndoState
    data object Loading : UndoState
    data class Success(val message: String) : UndoState
    data class Error(val message: String) : UndoState
}
