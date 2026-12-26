package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.db.dao.WhatsAppCacheDao
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.data.source.ContactsProviderSource
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryAssignmentOutcome
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.BusinessProfileEnrichmentOutcome
import com.ogabassey.contactscleaner.domain.model.CleanupDetails
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.ContactSaveOutcome
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.model.trashVersions
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import com.ogabassey.contactscleaner.platform.Logger
import com.ogabassey.contactscleaner.util.formatWithCommas
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class ContactRepositoryImpl constructor(
    contactDao: ContactDao,
    private val contactsProviderSource: ContactsProviderSource,
    junkDetector: JunkDetector,
    duplicateDetector: DuplicateDetector,
    formatDetector: FormatDetector,
    sensitiveDetector: SensitiveDataDetector,
    ignoredContactDao: IgnoredContactDao,
    scanResultProvider: ScanResultProvider,
    usageRepository: UsageRepository,
    backupRepository: BackupRepository,
    private val whatsAppCacheDao: WhatsAppCacheDao? = null
) : BaseContactRepository(
    contactDao = contactDao,
    junkDetector = junkDetector,
    duplicateDetector = duplicateDetector,
    formatDetector = formatDetector,
    sensitiveDetector = sensitiveDetector,
    ignoredContactDao = ignoredContactDao,
    scanResultProvider = scanResultProvider,
    usageRepository = usageRepository,
    backupRepository = backupRepository
) {

    private companion object {
        private const val WHATSAPP_CACHE_VALIDITY_MILLIS = 24L * 60L * 60L * 1000L
    }

    private data class WriteAheadMutationOutcome(
        val succeeded: Boolean,
        val anyCommitted: Boolean
    )

    private suspend fun getValidCachedWhatsAppResults(): Map<String, Boolean> {
        val dao = whatsAppCacheDao ?: return emptyMap()
        val meta = dao.getMeta() ?: return emptyMap()
        if (meta.syncInProgress || meta.lastFullSync <= 0L) return emptyMap()

        val now = System.currentTimeMillis()
        if (now - meta.lastFullSync >= WHATSAPP_CACHE_VALIDITY_MILLIS) return emptyMap()

        val freshResults = LinkedHashMap<String, Boolean>()
        for (entry in dao.getAllEntries()) {
            val freshnessTimestamp = if (entry.hasWhatsApp) {
                entry.lastSynced
            } else {
                entry.usyncVerifiedAt.takeIf { it > 0L } ?: entry.lastSynced
            }
            if (freshnessTimestamp > 0L && now - freshnessTimestamp < WHATSAPP_CACHE_VALIDITY_MILLIS) {
                freshResults[entry.normalizedNumber] = entry.hasWhatsApp
            }
        }
        return freshResults
    }

    private fun applyCachedWhatsAppResult(
        contact: LocalContact,
        cachedWhatsAppResults: Map<String, Boolean>
    ): LocalContact {
        return WhatsAppAccuracyMatcher.applyResults(
            contact = contact,
            results = cachedWhatsAppResults,
            normalizer = { formatDetector.normalizeToE164(it) },
            preserveExistingWhatsAppOnUnnormalizedLocal = true
        )
    }

    override suspend fun scanContacts(): Flow<ScanStatus> = flow {
        Logger.d(logTag, "Starting Streamed SQL Scan (Optimum Performance)...")

        // 2026 Best Practice: Accumulate contacts first, then atomic replace at end
        // This prevents data loss if operation fails partway through
        val allEntities = mutableListOf<LocalContact>()
        emit(ScanStatus.Progress(0.01f, "Initializing scan..."))

        // 2. Fetch Total Count for Progress
        var totalToProcess = 0
        try {
            val allIds = contactsProviderSource.getVerifiedContactIds()
            emit(ScanStatus.Progress(0.05f, "Fetching contact list..."))
            totalToProcess = allIds.size
        } catch (e: SecurityException) {
            Logger.e(logTag, "Permission denied when fetching contacts", e)
            emit(ScanStatus.Error("Permission denied. Please grant contacts permission."))
            return@flow
        } catch (e: IllegalStateException) {
            Logger.e(logTag, "ContentProvider unavailable", e)
            emit(ScanStatus.Error("Contacts provider unavailable. Please try again."))
            return@flow
        } catch (e: Exception) {
            Logger.e(logTag, "Failed to get contact count, using fallback", e)
            totalToProcess = 1000 // Fallback for progress calculation only
        }

        if (totalToProcess == 0) {
            contactDao.replaceAllContacts(emptyList())
            updateScanResultSummary()
            emit(ScanStatus.Success(ScanResult()))
            return@flow
        }

        // 3. Stream Process
        val ignoredIds = loadIgnoredIdsSet()
        val cachedWhatsAppResults = getValidCachedWhatsAppResults()
        var processedCount = 0

        val before = contactsProviderSource.trashTokens()
        contactsProviderSource.getContactsStreaming(batchSize = 2500)
            .collect { batchContacts ->
                // ⚡ Bolt Optimization: Single manual loop avoids intermediate ArrayList allocations
                for (i in batchContacts.indices) {
                    val entity = applyCachedWhatsAppResult(
                        contact = processContactToEntity(
                            contact = batchContacts[i],
                            ignoredIds = ignoredIds,
                            checkProviderNormalizedDiff = true
                        ),
                        cachedWhatsAppResults = cachedWhatsAppResults
                    )

                    if (isValidEntity(entity)) {
                        allEntities.add(entity)
                    } else {
                        Logger.w(logTag, "Filtered invalid contact: id=${entity.id}")
                    }
                }

                processedCount += batchContacts.size

                val syncProgress = 0.05f + (processedCount.toFloat() / totalToProcess.toFloat()) * 0.70f
                emit(ScanStatus.Progress(syncProgress.coerceAtMost(0.75f), "Processing contacts (${processedCount.formatWithCommas()})..."))
            }

        // 4. In-Memory Duplicate Detection
        emit(ScanStatus.Progress(0.76f, "Analyzing duplicates..."))

        val versions = ScanVersion(before, contactsProviderSource.trashTokens())
        val versioned = allEntities.map { it.copy(platformUid = versions[it.id]) }
        val finalEntities = ContactDuplicateMetadataResolver.apply(excludeTrash(versioned), duplicateDetector, ignoredIds)

        // 5. Atomic Replace: Delete old + Insert new in single transaction
        emit(ScanStatus.Progress(0.85f, "Saving contacts to database..."))
        contactDao.replaceAllContacts(finalEntities)

        emit(ScanStatus.Progress(0.95f, "Finalizing report..."))

        // 6. Build Result — use actual processed count, not the fallback estimate
        usageRepository.updateRawScannedCount(finalEntities.size)
        updateScanResultSummary()
        val finalResult = scanResultProvider.scanResult ?: ScanResult()

        emit(ScanStatus.Progress(1.0f))
        emit(ScanStatus.Success(finalResult))
    }.flowOn(Dispatchers.IO)

    private suspend fun excludeTrash(rows: List<LocalContact>): List<LocalContact> {
        val saved = trashVersions(trash())
        return rows.filterNot { row -> row.platformUid?.let { (row.id to it) in saved } == true }
    }

    override suspend fun permanentlyDelete(snapshot: Snapshot): Boolean {
        if (snapshot.actionType != "TRASH" || snapshot.contacts.isEmpty()) return false
        return contactsProviderSource.purge(snapshot.contacts)
    }

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = UndoUseCase.mutationLock.withLock {
        if (contactIds.isEmpty() || contactIds.distinct().size != contactIds.size) return false
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.size != contactIds.size) return false
        val tokens = contactsProviderSource.trashTokens(contactIds)
        if (tokens.size != contactIds.size) return false
        if (cards.any { it.platform_uid != tokens[it.id] }) return false
        val existing = trash().map { it.platform_uid }.toSet()
        if (cards.any { it.platform_uid in existing }) return false
        cards.chunked(TRASH_SNAPSHOT_BATCH_SIZE).forEach { batch ->
            backupRepository.performBackup(batch, "TRASH", "Trash • ${batch.size} cards still on device")
        }
        contactIds.chunked(SQLITE_ID_QUERY_BATCH_SIZE).forEach { contactDao.deleteContacts(it) }
        rebuildDuplicateMetadataFromLocalCache()
        return true
    }

    override suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus> = flow {
        val contacts = getContactsSnapshotByType(type)
        if (contacts.isEmpty()) {
            emit(CleanupStatus.Error("No contacts to move"))
            return@flow
        }

        val candidatesWithUid = contacts.filter { !it.platform_uid.isNullOrBlank() }
        val liveTokens = if (candidatesWithUid.isNotEmpty()) {
            contactsProviderSource.trashTokens(candidatesWithUid.map { it.id })
        } else {
            emptyMap()
        }
        val existingTrashedUids = trash().mapNotNull { it.platform_uid }.toSet()
        val selection = TrashCandidateFilter.filterAndroidCandidates(
            contacts = contacts,
            liveTokensById = liveTokens,
            existingTrashedUids = existingTrashedUids
        )
        val eligibleIds = selection.eligibleIds
        val skippedCount = selection.skippedCount
        if (eligibleIds.isEmpty()) {
            emit(CleanupStatus.Error("Could not move these cards to Trash. Check for linked multi-account cards and scan again."))
            return@flow
        }

        emit(CleanupStatus.Progress(0.2f, "Moving ${eligibleIds.size} contacts to Trash..."))
        if (deleteContactsByIds(eligibleIds)) {
            val suffix = if (skippedCount > 0) {
                " ($skippedCount linked multi-account ${if (skippedCount == 1) "card" else "cards"} skipped)"
            } else {
                ""
            }
            emit(CleanupStatus.Success("Moved ${eligibleIds.size} to Trash$suffix. Review in History."))
        } else {
            emit(CleanupStatus.Error("Could not move these cards to Trash. Check for linked cards and scan again."))
        }
    }

    override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean {
        val success = performProviderMerge(contactIds, customName)
        if (success) {
            return rebuildLocalCacheFromProvider()
        }
        return success
    }

    override suspend fun saveContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        return saveContactsDetailed(contacts).allSaved
    }

    override suspend fun saveContactsDetailed(contacts: List<Contact>): ContactSaveOutcome {
        if (contacts.isEmpty()) return ContactSaveOutcome(savedCount = 0, requestedCount = 0)
        val savedCount = contactsProviderSource.insertContactsBatchDetailed(contacts)
        if (savedCount > 0) {
            val rebuilt = rebuildLocalCacheFromProvider()
            if (!rebuilt) {
                Logger.w(logTag, "Inserted $savedCount Android contacts, but local cache rebuild returned false")
            }
        }
        return ContactSaveOutcome(
            savedCount = savedCount,
            requestedCount = contacts.size
        )
    }

    override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean {
        if (updates.isEmpty()) return true
        val outcome = UndoUseCase.mutationLock.withLock {
            performUpdateContactDisplayNamesLocked(updates)
        }
        if (!outcome.anyCommitted) return false
        val rebuilt = rebuildLocalCacheFromProvider()
        return outcome.succeeded && rebuilt
    }

    private suspend fun performUpdateContactDisplayNamesLocked(
        updates: Map<Long, String>
    ): WriteAheadMutationOutcome {
        val nonBlankUpdates = updates.mapValues { (_, v) -> v.trim() }
            .filterValues { it.isNotEmpty() }
        if (nonBlankUpdates.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }

        val beforeSnapshot = getContactsSnapshotByIds(nonBlankUpdates.keys.toList())
            .filterNot { WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(it.accountType) }
        if (beforeSnapshot.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }
        val editableUpdates = nonBlankUpdates.filterKeys { id -> beforeSnapshot.any { it.id == id } }

        val snapshotId = recordWriteAheadBackup(
            contacts = beforeSnapshot,
            actionType = "WHATSAPP_NAME_SYNC",
            description = "Updated ${beforeSnapshot.size} contacts with WhatsApp names"
        )

        var committedCount = 0
        val updated = try {
            contactsProviderSource.updateContactDisplayNames(editableUpdates) { count ->
                committedCount += count
            }
        } catch (e: CancellationException) {
            if (committedCount == 0) {
                rollbackWriteAheadBackup(snapshotId)
            }
            throw e
        } catch (e: Exception) {
            if (committedCount == 0) {
                rollbackWriteAheadBackup(snapshotId)
            }
            throw e
        }

        val anyCommitted = updated || committedCount > 0
        if (!anyCommitted) {
            rollbackWriteAheadBackup(snapshotId)
        }
        return WriteAheadMutationOutcome(succeeded = updated, anyCommitted = anyCommitted)
    }

    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty() || hasTrashedContacts(contacts)) return false

        val updates = contacts.associate { contact ->
            contact.id to contact.name?.trim()?.takeIf { it.isNotEmpty() }
        }
        val updated = contactsProviderSource.restoreContactDisplayNames(updates)
        return if (updated) rebuildLocalCacheFromProvider() else false
    }

    override suspend fun enrichContactsWithBusinessProfiles(
        enrichments: List<ContactBusinessEnrichment>
    ): Boolean {
        if (enrichments.isEmpty()) return true
        val outcome = enrichContactsWithBusinessProfilesDetailed(enrichments)
        if (outcome.errorMessage != null) {
            throw IllegalStateException(outcome.errorMessage)
        }
        return outcome.appliedContactIds.isNotEmpty()
    }

    override suspend fun enrichContactsWithBusinessProfilesDetailed(
        enrichments: List<ContactBusinessEnrichment>
    ): BusinessProfileEnrichmentOutcome {
        if (enrichments.isEmpty()) {
            return BusinessProfileEnrichmentOutcome(appliedContactIds = emptySet())
        }
        val beforeSnapshot = getContactsSnapshotByIds(enrichments.map { it.contactId })
        val outcome = contactsProviderSource.enrichContactsWithBusinessProfilesDetailed(enrichments)
        if (outcome.appliedContactIds.isNotEmpty()) {
            val modifiedBefore = beforeSnapshot.filter { it.id in outcome.appliedContactIds }
            if (modifiedBefore.isNotEmpty()) {
                recordBackupSafely(
                    contacts = modifiedBefore,
                    actionType = "BUSINESS_ENRICH",
                    description = "Enriched ${modifiedBefore.size} contacts with WhatsApp Business profiles"
                )
            }
            rebuildLocalCacheFromProvider()
        }
        return outcome
    }

    override suspend fun assignBusinessCategoryLabels(
        assignments: List<BusinessCategoryLabelAssignment>
    ): Int {
        if (assignments.isEmpty()) return 0
        val outcome = assignBusinessCategoryLabelsDetailed(assignments)
        return when {
            outcome.failed && outcome.confirmedAssignmentKeys.isEmpty() -> -1
            outcome.newlyAssignedContactCount > 0 -> outcome.newlyAssignedContactCount
            else -> 0
        }
    }

    override suspend fun assignBusinessCategoryLabelsDetailed(
        assignments: List<BusinessCategoryLabelAssignment>
    ): BusinessCategoryAssignmentOutcome {
        if (assignments.isEmpty()) {
            return BusinessCategoryAssignmentOutcome(newlyAssignedKeys = emptySet())
        }
        val outcome = contactsProviderSource.assignBusinessCategoryLabelsDetailed(assignments)
        if (outcome.newlyAssignedKeys.isNotEmpty()) {
            val assignedIds = outcome.newlyAssignedKeys
                .mapNotNull { it.substringBefore('|').toLongOrNull() }
                .distinct()
            val snapshot = getContactsSnapshotByIds(assignedIds)
            if (snapshot.isNotEmpty()) {
                recordBackupSafely(
                    contacts = snapshot,
                    actionType = "BUSINESS_LABELS",
                    description = "Assigned ${outcome.newlyAssignedContactCount} business contacts to category labels"
                )
            }
        }
        return outcome
    }

    override suspend fun pruneSecondaryNumbers(
        removalsByContactId: Map<Long, List<String>>
    ): Boolean {
        if (removalsByContactId.isEmpty()) return true
        val outcome = UndoUseCase.mutationLock.withLock {
            performPruneSecondaryNumbersLocked(removalsByContactId)
        }
        if (!outcome.anyCommitted) return false
        val rebuilt = rebuildLocalCacheFromProvider()
        return outcome.succeeded && rebuilt
    }

    private suspend fun performPruneSecondaryNumbersLocked(
        removalsByContactId: Map<Long, List<String>>
    ): WriteAheadMutationOutcome {
        val beforeSnapshot = getContactsSnapshotByIds(removalsByContactId.keys.toList())
            .filterNot { WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(it.accountType) }
        if (beforeSnapshot.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }
        val editableRemovals = removalsByContactId.filterKeys { id -> beforeSnapshot.any { it.id == id } }

        val snapshotId = recordWriteAheadBackup(
            contacts = beforeSnapshot,
            actionType = "PRUNE_NUMBERS",
            description = "Pruned inactive secondary numbers on ${beforeSnapshot.size} contacts"
        )

        var committedCount = 0
        val pruned = try {
            contactsProviderSource.pruneSecondaryNumbers(editableRemovals) { count ->
                committedCount += count
            }
        } catch (e: CancellationException) {
            if (committedCount == 0) {
                rollbackWriteAheadBackup(snapshotId)
            }
            throw e
        } catch (e: Exception) {
            if (committedCount == 0) {
                rollbackWriteAheadBackup(snapshotId)
            }
            throw e
        }

        val anyCommitted = pruned || committedCount > 0
        if (!anyCommitted) {
            rollbackWriteAheadBackup(snapshotId)
        }
        return WriteAheadMutationOutcome(succeeded = pruned, anyCommitted = anyCommitted)
    }

    override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty() || hasTrashedContacts(contacts)) return false

        val restored = contactsProviderSource.restoreContactNumbers(contacts)
        return if (restored) rebuildLocalCacheFromProvider() else false
    }

    private suspend fun hasTrashedContacts(contacts: List<Contact>): Boolean {
        val trashed = trash()
        if (trashed.isEmpty()) return false
        val trashedIds = trashed.mapTo(HashSet()) { it.id }
        val trashedRawIds = trashed.mapNotNullTo(HashSet()) { card ->
            card.platform_uid?.substringBefore(':')?.takeIf { it.isNotBlank() }
        }
        return contacts.any { card ->
            card.id in trashedIds ||
                (card.platform_uid?.substringBefore(':')?.let { it in trashedRawIds } == true)
        }
    }

    override suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus> = flow {
        val groups = getDuplicateGroups(type)
        if (groups.isEmpty()) {
            emit(CleanupStatus.Success("No duplicates found"))
            return@flow
        }

        var successCount = 0
        var skippedSyncedCount = 0
        var failedMergeableCount = 0
        groups.forEachIndexed { index, group ->
            val contacts = getContactsInGroup(group.groupKey, type)
            val mergeableContacts = DuplicateMergeCandidateFilter.mergeableContacts(contacts)
            if (contacts.size > 1 && mergeableContacts.size < 2) {
                skippedSyncedCount++
                Logger.i(
                    logTag,
                    "Skipping synced duplicate group during merge type=$type index=${index + 1}/${groups.size} contacts=${contacts.size} mergeable=${mergeableContacts.size}"
                )
            } else if (mergeableContacts.size > 1) {
                val ids = mergeableContacts.map { it.id }
                if (performProviderMerge(ids)) {
                    successCount++
                } else {
                    failedMergeableCount++
                    Logger.w(
                        logTag,
                        "Provider-backed duplicate merge failed type=$type index=${index + 1}/${groups.size} mergeable=${mergeableContacts.size}"
                    )
                }
            }
            val progress = (index + 1).toFloat() / groups.size.toFloat()
            emit(CleanupStatus.Progress(progress, "Merging group ${index + 1} of ${groups.size}"))
        }

        if (successCount > 0) {
            val cacheRebuilt = rebuildLocalCacheFromProvider()
            if (!cacheRebuilt) {
                emit(CleanupStatus.Error("Merged $successCount groups but failed to refresh local cache"))
                return@flow
            }
        } else {
            updateScanResultSummary()
        }

        emit(
            DuplicateMergeCompletion.status(
                totalGroups = groups.size,
                mergedGroups = successCount,
                skippedSyncedGroups = skippedSyncedCount,
                failedMergeableGroups = failedMergeableCount
            )
        )
    }

    override suspend fun standardizeFormat(ids: List<Long>): Boolean {
        if (ids.isEmpty()) return true
        val beforeContacts = ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getFormatIssueContactsByIds(it) }
            .associateBy { it.id }
        val result = standardizeFormatBatch(ids)
        if (result.updatedIds.isNotEmpty()) {
            val updatedDomainContacts = result.updatedIds.mapNotNull { beforeContacts[it]?.toDomainContact() }
            if (updatedDomainContacts.isNotEmpty()) {
                recordBackupSafely(
                    contacts = updatedDomainContacts,
                    actionType = "FORMAT",
                    description = "Standardized ${updatedDomainContacts.size} ${if (updatedDomainContacts.size == 1) "number" else "numbers"}"
                )
            }
            return rebuildLocalCacheFromProvider() && result.updatedIds.size == result.attemptedCount
        }
        return result.attemptedCount == 0
    }

    override suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus> = flow {
        val contactEntities = contactDao.getFormatIssueContactsSnapshot()
        if (contactEntities.isEmpty()) {
            emit(CleanupStatus.Success("No formatting issues found"))
            return@flow
        }

        val ids = contactEntities.map { it.id }
        var successCount = 0
        var processedCount = 0
        val total = ids.size
        val updatedContactIds = linkedSetOf<Long>()

        Logger.i(logTag, "standardizeAllFormatIssues started total=$total")

        // Pre-fetched contact names for streaming display without 999 SQLite variable limit
        val contactNames = contactEntities.associate { it.id to (it.displayName ?: "Unknown") }
        val recentItems = mutableListOf<String>()

        // Smaller batches (50) for fast visual feedback
        ids.chunked(50).forEachIndexed { batchIndex, batch ->
            try {
                val batchResult = standardizeFormatBatch(batch)
                if (batchResult.updatedIds.isNotEmpty()) {
                    successCount += batchResult.updatedIds.size
                    updatedContactIds.addAll(batchResult.updatedIds)

                    batchResult.updatedIds.forEach { id ->
                        val name = contactNames[id]
                        if (name != null) {
                            recentItems.add(0, "Updated: $name")
                            if (recentItems.size > 10) recentItems.removeAt(recentItems.lastIndex)
                        }
                    }
                }

                processedCount += batch.size
                val progress = processedCount.toFloat() / total.toFloat()
                val currentItem = batch.lastOrNull()?.let { contactNames[it] }

                Logger.d(
                    logTag,
                    "standardizeAllFormatIssues batch=${batchIndex + 1} processed=$processedCount/$total updated=${batchResult.updatedIds.size} successCount=$successCount attempted=${batchResult.attemptedCount}"
                )

                emit(
                    CleanupStatus.Progress(
                        progress = progress.coerceAtMost(1f),
                        message = "Standardizing: ${currentItem ?: "..."} [$processedCount of $total]",
                        details = CleanupDetails(
                            processed = processedCount,
                            total = total,
                            currentItem = currentItem,
                            recentItems = recentItems.toList()
                        )
                    )
                )
            } catch (e: CancellationException) {
                Logger.w(
                    logTag,
                    "standardizeAllFormatIssues cancelled batch=${batchIndex + 1} processed=$processedCount/$total successCount=$successCount reason=${e.message ?: "none"}"
                )
                throw e
            }
        }

        if (updatedContactIds.isNotEmpty()) {
            val updatedContacts = ArrayList<Contact>(updatedContactIds.size)
            for (i in contactEntities.indices) {
                val entity = contactEntities[i]
                if (updatedContactIds.contains(entity.id)) {
                    updatedContacts.add(entity.toDomainContact())
                }
            }
            if (updatedContacts.isNotEmpty()) {
                recordBackupSafely(
                    contacts = updatedContacts,
                    actionType = "FORMAT",
                    description = "Standardized ${updatedContacts.size} numbers"
                )
            }
        }

        if (successCount > 0) {
            val cacheRebuilt = rebuildLocalCacheFromProvider()
            if (!cacheRebuilt) {
                Logger.e(
                    logTag,
                    "standardizeAllFormatIssues cache rebuild failed successCount=$successCount total=$total"
                )
                emit(CleanupStatus.Error("Standardized $successCount contacts but failed to refresh local cache"))
                return@flow
            }
        } else {
            updateScanResultSummary()
        }

        val remainingCount = contactDao.countFormatIssues()
        val finalStatus = FormatStandardizationCompletion.status(
            total = total,
            remainingCount = remainingCount
        )

        when (finalStatus) {
            is CleanupStatus.Success -> Logger.i(
                logTag,
                "standardizeAllFormatIssues completed successCount=$successCount total=$total remaining=$remainingCount message=${finalStatus.message}"
            )
            is CleanupStatus.Error -> Logger.e(
                logTag,
                "standardizeAllFormatIssues failed successCount=$successCount total=$total remaining=$remainingCount"
            )
            is CleanupStatus.Partial -> Logger.w(
                logTag,
                "standardizeAllFormatIssues partial successCount=$successCount total=$total remaining=$remainingCount message=${finalStatus.message}"
            )
            is CleanupStatus.Progress -> Unit
        }

        emit(finalStatus)
    }

    private suspend fun performProviderMerge(contactIds: List<Long>, customName: String? = null): Boolean = UndoUseCase.mutationLock.withLock {
        if (!customName.isNullOrBlank()) return false
        if (contactIds.size !in 2..20) return false
        val cards = contactDao.getContactsByIds(contactIds)
        if (cards.any { it.duplicateType == null || it.matchingKey.isNullOrBlank() } ||
            cards.map { it.duplicateType to it.matchingKey }.distinct().size != 1
        ) return false
        val versions = cards.associate { it.id to (it.platformUid ?: return false) }
        if (versions.size != contactIds.size) return false
        return contactsProviderSource.linkContacts(contactIds, versions) { raw ->
            backupRepository.performBackup(
                raw.mapIndexed { index, id ->
                    Contact(id, cards.first { it.id == contactIds[index] }.displayName, emptyList(), normalizedNumber = null)
                },
                "LINK",
                "Android link • ${raw.size} source cards"
            )
        }
    }

    override suspend fun undoLink(snapshot: Snapshot): Boolean {
        if (snapshot.actionType != "LINK") return false
        if (!contactsProviderSource.unlinkContacts(snapshot.contacts.map { it.id })) return false
        return rebuildLocalCacheFromProvider()
    }

    override suspend fun rebuildLocalCacheFromProvider(): Boolean {
        try {
            var sawSuccess = false
            var sawError = false

            scanContacts().collect { status ->
                when (status) {
                    is ScanStatus.Success -> sawSuccess = true
                    is ScanStatus.Error -> {
                        sawError = true
                        Logger.e(logTag, "Failed to refresh local cache after provider write: ${status.message}")
                    }
                    else -> Unit
                }
            }

            return sawSuccess && !sawError
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(logTag, "Failed to refresh local cache after provider write", e)
            updateScanResultSummary()
            return false
        }
    }

    private suspend fun rebuildDuplicateMetadataFromLocalCache(): Boolean {
        return try {
            val ignoredIds = loadIgnoredIdsSet()
            val rebuiltContacts = ContactDuplicateMetadataResolver.apply(
                contactDao.getAllContacts(),
                duplicateDetector,
                ignoredIds
            )
            contactDao.replaceAllContacts(rebuiltContacts)
            updateScanResultSummary()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(logTag, "Failed to rebuild duplicate metadata after delete", e)
            rebuildLocalCacheFromProvider()
        }
    }

    override suspend fun recalculateWhatsAppCounts() = withContext(Dispatchers.Default) {
        reapplyCachedWhatsAppFlags()
        updateScanResultSummary()
    }

    private suspend fun reapplyCachedWhatsAppFlags(): Int = withContext(Dispatchers.Default) {
        val cachedWhatsAppResults = getValidCachedWhatsAppResults()
        if (cachedWhatsAppResults.isEmpty()) return@withContext 0

        var updatedCount = 0
        val batchSize = 500
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(batchSize, offset)
            if (batch.isEmpty()) break

            val updatedBatch = batch.map { contact ->
                applyCachedWhatsAppResult(contact, cachedWhatsAppResults)
            }.filterIndexed { index, updated -> updated.isWhatsApp != batch[index].isWhatsApp }

            if (updatedBatch.isNotEmpty()) {
                contactDao.insertContacts(updatedBatch)
                updatedCount += updatedBatch.size
            }

            offset += batchSize
        }

        updatedCount
    }

    override suspend fun clearWhatsAppFlags() {
        // Restore Android's native account-based WhatsApp flags after cloud accuracy is disconnected.
        rebuildLocalCacheFromProvider()
    }

    override suspend fun restoreContacts(contacts: List<Contact>): Boolean {
        val success = contactsProviderSource.restoreContacts(contacts)
        if (success) {
            return rebuildLocalCacheFromProvider()
        }
        return success
    }

    private data class FormatStandardizationResult(
        val updatedIds: List<Long>,
        val attemptedCount: Int
    )

    private suspend fun standardizeFormatBatch(ids: List<Long>): FormatStandardizationResult {
        if (ids.isEmpty()) return FormatStandardizationResult(updatedIds = emptyList(), attemptedCount = 0)

        val contacts = ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getFormatIssueContactsByIds(it) }
        if (contacts.isEmpty()) return FormatStandardizationResult(updatedIds = emptyList(), attemptedCount = 0)

        val updatedIds = contactsProviderSource.normalizeContactNumbers(contacts.map { it.id }) { rawNumber, providerNormalizedNumber ->
            FormatStandardizationTarget.resolve(
                rawNumber = rawNumber,
                providerNormalizedNumber = providerNormalizedNumber
            ) { candidate ->
                formatDetector.analyze(candidate)?.normalizedNumber
            }
        }

        return FormatStandardizationResult(
            updatedIds = updatedIds.toList(),
            attemptedCount = contacts.size
        )
    }

    override suspend fun refreshContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true

        try {
            val ids = contacts.map { it.id }
            val whatsAppIds = contactsProviderSource.getWhatsAppContactIds()
            val telegramIds = contactsProviderSource.getTelegramContactIds()

            // 1. Fetch fresh data from provider (abort without evicting Room rows on permission/provider failure)
            val before = contactsProviderSource.trashTokens(ids)
            val freshContacts = contactsProviderSource.getContactsSnapshotOrNull(ids, whatsAppIds, telegramIds)
                ?: return false
            val versions = ScanVersion(before, contactsProviderSource.trashTokens(ids))

            // 2. Process contacts using shared BaseContactRepository helper
            val ignoredIds = loadIgnoredIdsSet()
            val cachedWhatsAppResults = getValidCachedWhatsAppResults()

            // 3. Update DB
            val returnedIds = HashSet<Long>(freshContacts.size)
            val validatedEntities = ArrayList<LocalContact>(freshContacts.size)
            for (i in freshContacts.indices) {
                val contact = applyCachedWhatsAppResult(
                    contact = processContactToEntity(
                        contact = freshContacts[i],
                        ignoredIds = ignoredIds,
                        checkProviderNormalizedDiff = true
                    ),
                    cachedWhatsAppResults = cachedWhatsAppResults
                )
                returnedIds.add(contact.id)

                if (isValidEntity(contact)) {
                    validatedEntities.add(contact.copy(platformUid = versions[contact.id]))
                } else {
                    Logger.w(logTag, "Filtered invalid refreshed contact: id=${contact.id}")
                }
            }

            val idsSet = HashSet<Long>(ids)
            val existingContacts = contactDao.getAllContacts()
            val retainedContacts = ArrayList<LocalContact>(existingContacts.size)
            for (i in existingContacts.indices) {
                val contact = existingContacts[i]
                if (contact.id !in returnedIds && contact.id !in idsSet) {
                    retainedContacts.add(contact)
                }
            }
            val rebuiltContacts = ContactDuplicateMetadataResolver.apply(
                excludeTrash(retainedContacts + validatedEntities),
                duplicateDetector,
                ignoredIds
            )
            contactDao.replaceAllContacts(rebuiltContacts)

            // 4. Update Summary
            updateScanResultSummary()

            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(logTag, "Failed to refresh contacts", e)
            return false
        }
    }
}
