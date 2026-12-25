package com.ogabassey.contactscleaner.domain.usecase

import com.ogabassey.contactscleaner.domain.repository.Snapshot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository

class UndoUseCase(
    private val backupRepository: BackupRepository,
    private val contactRepository: ContactRepository
) {
    private suspend fun getLatestUndoableSnapshot(): Snapshot? {
        val last = backupRepository.getLastSnapshot()
        if (last != null && last.actionType in UNDOABLE_ACTION_TYPES) {
            return last
        }
        return backupRepository.getAllSnapshots().first().firstOrNull {
            it.actionType in UNDOABLE_ACTION_TYPES
        }
    }

    suspend fun undoLastAction(): Result<String> {
        val snapshot = getLatestUndoableSnapshot() ?: return Result.failure(Exception("Nothing to undo"))
        return undo(snapshot)
    }

    companion object {
        val mutationLock = Mutex()
        val UNDOABLE_ACTION_TYPES = setOf(
            "LINK",
            "GROUP",
            "TRASH",
            "DELETE",
            "CONSOLIDATE",
            "WHATSAPP_NAME_SYNC",
            "PRUNE_NUMBERS"
        )
    }

    suspend fun hasPendingUndoFor(snapshot: Snapshot) =
        snapshot.actionType in UNDOABLE_ACTION_TYPES &&
            backupRepository.getSnapshotById(snapshot.id) == snapshot

    suspend fun undo(snapshot: Snapshot, permanent: Boolean = false): Result<String> = mutationLock.withLock {
        return try {
            require(hasPendingUndoFor(snapshot)) { "History has changed" }
            require(!permanent || snapshot.actionType == "TRASH")
            val success = when (snapshot.actionType) {
                "TRASH" -> !permanent || contactRepository.permanentlyDelete(snapshot)
                "GROUP", "LINK" -> contactRepository.undoLink(snapshot)
                "DELETE", "CONSOLIDATE" -> contactRepository.restoreContacts(snapshot.contacts)
                "WHATSAPP_NAME_SYNC" -> contactRepository.restoreContactNames(snapshot.contacts)
                "PRUNE_NUMBERS" -> contactRepository.restoreContactNumbers(snapshot.contacts)
                else -> false
            }
            if (success) {
                backupRepository.clearLastSnapshot(snapshot.id)
                if (snapshot.actionType == "TRASH" && !contactRepository.refreshAfterTrash()) {
                    Result.failure(Exception("Trash updated. Scan again to refresh results."))
                } else Result.success(snapshot.description)
            } else {
                Result.failure(Exception("Failed to restore contacts"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
    
    suspend fun hasPendingUndo(): Boolean {
        return getLatestUndoableSnapshot()?.let { hasPendingUndoFor(it) } == true
    }
}
