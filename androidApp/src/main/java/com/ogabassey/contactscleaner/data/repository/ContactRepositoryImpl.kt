package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.platform.Logger

import androidx.paging.PagingData
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.WhatsAppCacheDao
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import kotlinx.coroutines.sync.withLock
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.source.ContactsProviderSource
import com.ogabassey.contactscleaner.domain.model.CleanupDetails
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.model.CrossAccountContact
import com.ogabassey.contactscleaner.domain.model.AccountInstance
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.util.firstNonBlankSegment
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.ogabassey.contactscleaner.util.splitAndFilterNotBlank
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext

class ContactRepositoryImpl constructor(
    private val contactDao: ContactDao,
    private val contactsProviderSource: ContactsProviderSource,
    private val junkDetector: JunkDetector,
    private val duplicateDetector: DuplicateDetector,
    private val formatDetector: com.ogabassey.contactscleaner.data.detector.FormatDetector,
    private val sensitiveDetector: com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector,
    private val ignoredContactDao: com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao,
    private val scanResultProvider: com.ogabassey.contactscleaner.data.util.ScanResultProvider,
    private val usageRepository: com.ogabassey.contactscleaner.domain.repository.UsageRepository,
    private val backupRepository: com.ogabassey.contactscleaner.domain.repository.BackupRepository,
    private val whatsAppCacheDao: WhatsAppCacheDao? = null
) : ContactRepository {

    private companion object {
        private const val WHATSAPP_CACHE_VALIDITY_MILLIS = 24L * 60L * 60L * 1000L
        private const val SQLITE_ID_QUERY_BATCH_SIZE = 500
        private const val TRASH_SNAPSHOT_BATCH_SIZE = 100
    }

    private suspend fun recordBackupSafely(
        contacts: List<Contact>,
        actionType: String,
        description: String
    ) {
        if (contacts.isEmpty()) return

        try {
            backupRepository.performBackup(
                contacts = contacts,
                actionType = actionType,
                description = description
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("ContactRepository", "Backup failed after successful $actionType operation: ${e.message}")
        }
    }

    /**
     * 2026 Best Practice: Extract shared contact processing logic.
     * Processes a single contact through all detectors and builds a LocalContact entity.
     * Used by both scanContacts() and refreshContacts() to eliminate code duplication.
     *
     * @param contact The contact to process
     * @param ignoredIds Set of contact IDs that should skip sensitive/junk detection
     * @return LocalContact entity ready for database insertion
     */
    private fun processContactToEntity(
        contact: Contact,
        ignoredIds: Set<Long>
    ): LocalContact {
        val numbers = contact.numbers
        val primaryNumber = numbers.firstOrNull() ?: ""
        val trimmedPrimary = primaryNumber.trim()
        val isIgnored = ignoredIds.contains(contact.id)
        val regionIso = formatDetector.getDefaultRegionIso()

        // Run Sensitive Data Detection (Safety Net)
        var isSensitive = false
        var sensitiveDesc: String? = null

        if (!isIgnored) {
            // 1. Scan Name
            val nameMatch = sensitiveDetector.analyze(contact.name ?: "", regionIso)
            if (nameMatch != null) {
                isSensitive = true
                sensitiveDesc = nameMatch.description
            }

            // 2. Scan All Numbers (if not already found sensitive in name)
            if (!isSensitive) {
                for (num in contact.numbers) {
                    if (num.isNotBlank()) {
                        val match = sensitiveDetector.analyze(num, regionIso)
                        if (match != null) {
                            isSensitive = true
                            sensitiveDesc = match.description
                            break
                        }
                    }
                }
            }
        }

        // Run Junk Detection against the RAW primary number so INVALID_CHAR is not masked by
        // provider normalization, and skip when already protected by Sensitive Shield or Safe List.
        val junkType = if (!isIgnored && !isSensitive) {
            junkDetector.getJunkType(contact.name, primaryNumber)
        } else null

        // Format Issue Detection (Enhanced)
        var isFormatIssue = false
        var detectedNormalized: String? = contact.normalizedNumber

        // Format detection: Only for non-ignored, non-junk, non-sensitive contacts
        if (!isIgnored && junkType == null && !isSensitive && trimmedPrimary.isNotEmpty()) {
            val primaryFirstChar = trimmedPrimary[0]
            val hasIddDoubleZero = primaryFirstChar == '0' && trimmedPrimary.length > 1 && trimmedPrimary[1] == '0'

            // 1. Check if Provider already flagged it
            val normNum = contact.normalizedNumber?.trim()
            val normFirstChar = if (!normNum.isNullOrEmpty()) normNum[0] else null
            val hasBlockedPrefix = primaryFirstChar == '+' || primaryFirstChar == '*' || primaryFirstChar == '#' || hasIddDoubleZero
            val providerShowsIntl = normFirstChar == '+'
            val providerDiffersFromRaw = normNum != trimmedPrimary

            if (!hasBlockedPrefix &&
                providerShowsIntl &&
                providerDiffersFromRaw
            ) {
                isFormatIssue = true
            }

            // 2. If not flagged yet, run Advanced "Missing Plus" Check
            if (!isFormatIssue && !hasBlockedPrefix) {
                val issue = formatDetector.analyze(trimmedPrimary)
                if (issue != null) {
                    isFormatIssue = true
                    detectedNormalized = issue.normalizedNumber
                }
            }
        }

        if (!isIgnored && junkType == null && !isSensitive && !isFormatIssue) {
            contact.numbers.forEach { number ->
                if (isFormatIssue) return@forEach

                val trimmed = number.trim()
                val firstChar = trimmed.firstOrNull()
                val hasIddDoubleZero = firstChar == '0' && trimmed.length > 1 && trimmed[1] == '0'
                val hasBlockedPrefix = firstChar == '+' || firstChar == '*' || firstChar == '#' || hasIddDoubleZero
                if (trimmed.isNotEmpty() && !hasBlockedPrefix) {
                    formatDetector.analyze(trimmed)?.let { issue ->
                        isFormatIssue = true
                        detectedNormalized = issue.normalizedNumber
                    }
                }
            }
        }

        return LocalContact(
            id = contact.id,
            displayName = contact.name,
            normalizedNumber = detectedNormalized,
            rawNumbers = contact.numbers.joinToString(","),
            rawEmails = contact.emails.joinToString(","),
            isWhatsApp = contact.isWhatsApp,
            isTelegram = contact.isTelegram,
            accountType = contact.accountType,
            accountName = contact.accountName,
            isJunk = junkType != null && !isSensitive, // Sensitive takes precedence over Junk
            junkType = junkType?.name,
            duplicateType = null,
            isFormatIssue = isFormatIssue,
            detectedRegion = if (isFormatIssue && detectedNormalized != null) formatDetector.getRegionCode(detectedNormalized) else null,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDesc,
            lastSynced = System.currentTimeMillis()
        )
    }

    private suspend fun getValidCachedWhatsAppResults(): Map<String, Boolean> {
        val dao = whatsAppCacheDao ?: return emptyMap()
        val meta = dao.getMeta() ?: return emptyMap()
        if (meta.syncInProgress || meta.lastFullSync <= 0L) return emptyMap()

        val cacheAgeMillis = System.currentTimeMillis() - meta.lastFullSync
        if (cacheAgeMillis >= WHATSAPP_CACHE_VALIDITY_MILLIS) return emptyMap()

        return dao.getAllEntries().associate { entry ->
            entry.normalizedNumber to entry.hasWhatsApp
        }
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

    override fun getContactsFlow(type: ContactType): Flow<List<Contact>> {
        return flow {
            val contacts = getContactsSnapshotByType(type)
            emit(contacts)
        }
    }

    override suspend fun scanContacts(): Flow<ScanStatus> = flow {
        Logger.d("ContactRepository", "Starting Streamed SQL Scan (Optimum Performance)...")

        // 2026 Best Practice: Accumulate contacts first, then atomic replace at end
        // This prevents data loss if operation fails partway through
        val allEntities = mutableListOf<LocalContact>()
        emit(ScanStatus.Progress(0.01f, "Initializing scan..."))

        // 2. Fetch Total Count for Progress
        // 2026 Best Practice: Handle specific exceptions and surface failures
        var totalToProcess = 0
        try {
             val allIds = contactsProviderSource.getVerifiedContactIds()
             emit(ScanStatus.Progress(0.05f, "Fetching contact list..."))
             totalToProcess = allIds.size
        } catch (e: SecurityException) {
            // Missing contacts permission
            Logger.e("ContactRepository", "Permission denied when fetching contacts", e)
            emit(ScanStatus.Error("Permission denied. Please grant contacts permission."))
            return@flow
        } catch (e: IllegalStateException) {
            // ContentProvider unavailable
            Logger.e("ContactRepository", "ContentProvider unavailable", e)
            emit(ScanStatus.Error("Contacts provider unavailable. Please try again."))
            return@flow
        } catch (e: Exception) {
            // Log unexpected errors but continue with fallback
            Logger.e("ContactRepository", "Failed to get contact count, using fallback", e)
            totalToProcess = 1000 // Fallback for progress calculation only
        }

        if (totalToProcess == 0) {
            contactDao.replaceAllContacts(emptyList())
            updateScanResultSummary()
            emit(ScanStatus.Success(ScanResult()))
            return@flow
        }

        // 3. Stream Process
        val ignoredIdsStrings = ignoredContactDao.getAllIds()
        val ignoredIds = HashSet<Long>(ignoredIdsStrings.size)
        for (i in ignoredIdsStrings.indices) {
            val parsed = ignoredIdsStrings[i].toLongOrNull()
            if (parsed != null) ignoredIds.add(parsed)
        }
        val cachedWhatsAppResults = getValidCachedWhatsAppResults()
        var processedCount = 0

        val before = contactsProviderSource.trashTokens()
        contactsProviderSource.getContactsStreaming(batchSize = 2500)
            .collect { batchContacts ->
                // ⚡ Bolt Optimization: Replace multiple passes (.map + .addAll + .filter)
                // with a single manual loop to eliminate intermediate ArrayList allocations
                // and minimize garbage collection overhead during large contact scans.
                for (i in batchContacts.indices) {
                    val contact = batchContacts[i]
                    val entity = applyCachedWhatsAppResult(
                        contact = processContactToEntity(contact, ignoredIds),
                        cachedWhatsAppResults = cachedWhatsAppResults
                    )

                    val isValid = entity.id > 0 &&
                        (entity.displayName?.length ?: 0) <= 1000 && // Prevent excessively long names
                        entity.rawNumbers.length <= 10000 && // Reasonable limit for multiple numbers
                        entity.rawEmails.length <= 10000

                    if (isValid) {
                        allEntities.add(entity)
                    } else {
                        Logger.w("ContactRepository", "Filtered invalid contact: id=${entity.id}")
                    }
                }

                processedCount += batchContacts.size

                val syncProgress = 0.05f + (processedCount.toFloat() / totalToProcess.toFloat()) * 0.70f
                emit(ScanStatus.Progress(syncProgress.coerceAtMost(0.75f), "Processing contacts (${processedCount.formatWithCommas()})..."))
            }

        // 4. In-Memory Duplicate Detection (⚡ Bolt Optimization: Combine with initial insert)
        emit(ScanStatus.Progress(0.76f, "Analyzing duplicates..."))

        val versions = ScanVersion(before, contactsProviderSource.trashTokens())
        val versioned = allEntities.map { it.copy(platformUid = versions[it.id]) }
        val finalEntities = ContactDuplicateMetadataResolver.apply(excludeTrash(versioned), duplicateDetector, ignoredIds)

        // 5. Atomic Replace: Delete old + Insert new in single transaction
        emit(ScanStatus.Progress(0.85f, "Saving contacts to database..."))
        contactDao.replaceAllContacts(finalEntities)


        emit(ScanStatus.Progress(0.95f, "Finalizing report..."))

        // 5. Build Result — use actual processed count, not the fallback estimate
        usageRepository.updateRawScannedCount(finalEntities.size)
        updateScanResultSummary()
        val finalResult = scanResultProvider.scanResult ?: ScanResult()

        emit(ScanStatus.Progress(1.0f))
        emit(ScanStatus.Success(finalResult))
    }.flowOn(Dispatchers.IO)

    override suspend fun deleteContacts(contacts: List<Contact>): Result<Unit> =
        if (deleteContactsByIds(contacts.map { it.id })) Result.success(Unit)
        else Result.failure(IllegalStateException("Could not move to Trash. Scan again."))

    private suspend fun excludeTrash(rows: List<LocalContact>): List<LocalContact> {
        val saved = com.ogabassey.contactscleaner.domain.model.trashVersions(trash())
        return rows.filterNot { row -> row.platformUid?.let { (row.id to it) in saved } == true }
    }

    private suspend fun trash() = backupRepository.getAllSnapshots().first()
        .filter { it.actionType == "TRASH" }.flatMap { it.contacts }

    override suspend fun refreshAfterTrash() = rebuildLocalCacheFromProvider()

    override suspend fun permanentlyDelete(snapshot: com.ogabassey.contactscleaner.domain.repository.Snapshot): Boolean {
        if (snapshot.actionType != "TRASH" || snapshot.contacts.isEmpty()) return false
        return contactsProviderSource.purge(snapshot.contacts)
    }

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = UndoUseCase.mutationLock.withLock {
        if (contactIds.isEmpty() || contactIds.distinct().size != contactIds.size) return false
        val cards = contactIds.chunked(SQLITE_ID_QUERY_BATCH_SIZE).flatMap { getContactsSnapshotByIds(it) }
        if (cards.size != contactIds.size) return false
        val tokens = contactsProviderSource.trashTokens(contactIds)
        if (tokens.size != contactIds.size) return false
        if (cards.any { it.platform_uid != tokens[it.id] }) return false
        val selected = cards
        val existing = trash().map { it.platform_uid }.toSet()
        if (selected.any { it.platform_uid in existing }) return false
        selected.chunked(TRASH_SNAPSHOT_BATCH_SIZE).forEach { batch ->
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

    private fun LocalContact.toDomain() = Contact(
        platform_uid = platformUid,
        id = id,
        name = displayName,
        numbers = rawNumbers.splitAndFilterNotBlank(','),
        emails = rawEmails.splitAndFilterNotBlank(','),
        normalizedNumber = normalizedNumber,
        isWhatsApp = isWhatsApp,
        isTelegram = isTelegram,
        isJunk = isJunk,
        junkType = junkType?.let { runCatching { com.ogabassey.contactscleaner.domain.model.JunkType.valueOf(it) }.getOrNull() },
        duplicateType = duplicateType?.let { runCatching { com.ogabassey.contactscleaner.domain.model.DuplicateType.valueOf(it) }.getOrNull() },
        matchingKey = matchingKey,
        accountType = accountType,
        accountName = accountName,
        isSensitive = isSensitive,
        sensitiveDescription = sensitiveDescription,
        formatIssue = null // Default for now
    )

    override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean {
        val success = performProviderMerge(contactIds, customName)
        if (success) {
            return rebuildLocalCacheFromProvider()
        }
        return success
    }
    // 2026 Best Practice: Implement saveContacts by delegating to batched platform insert
    override suspend fun saveContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        val success = if (contacts.size > 25) {
            contactsProviderSource.insertContactsBatch(contacts)
        } else {
            contactsProviderSource.restoreContacts(contacts)
        }
        if (success) {
            return rebuildLocalCacheFromProvider()
        }
        return success
    }

    override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean {
        if (updates.isEmpty()) return true
        val beforeSnapshot = getContactsSnapshotByIds(updates.keys.toList())
        val updated = contactsProviderSource.updateContactDisplayNames(updates)
        if (updated) {
            recordBackupSafely(
                contacts = beforeSnapshot,
                actionType = "WHATSAPP_NAME_SYNC",
                description = "Updated ${beforeSnapshot.size} contacts with WhatsApp names"
            )
            return rebuildLocalCacheFromProvider()
        }
        return false
    }

    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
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
        val beforeSnapshot = getContactsSnapshotByIds(enrichments.map { it.contactId })
        val enriched = contactsProviderSource.enrichContactsWithBusinessProfiles(enrichments)
        if (enriched) {
            if (beforeSnapshot.isNotEmpty()) {
                recordBackupSafely(
                    contacts = beforeSnapshot,
                    actionType = "BUSINESS_ENRICH",
                    description = "Enriched ${beforeSnapshot.size} contacts with WhatsApp Business profiles"
                )
            }
            return rebuildLocalCacheFromProvider()
        }
        return false
    }

    override suspend fun assignBusinessCategoryLabels(
        assignments: List<BusinessCategoryLabelAssignment>
    ): Int {
        if (assignments.isEmpty()) return 0
        val assignedCount = contactsProviderSource.assignBusinessCategoryLabels(assignments)
        if (assignedCount > 0) {
            val snapshot = getContactsSnapshotByIds(assignments.map { it.contactId }.distinct())
            if (snapshot.isNotEmpty()) {
                recordBackupSafely(
                    contacts = snapshot,
                    actionType = "BUSINESS_LABELS",
                    description = "Assigned $assignedCount business contacts to category labels"
                )
            }
        }
        return assignedCount
    }

    override suspend fun pruneSecondaryNumbers(
        removalsByContactId: Map<Long, List<String>>
    ): Boolean {
        if (removalsByContactId.isEmpty()) return true
        val beforeSnapshot = getContactsSnapshotByIds(removalsByContactId.keys.toList())
        if (beforeSnapshot.isEmpty()) return false
        val pruned = contactsProviderSource.pruneSecondaryNumbers(removalsByContactId)
        if (pruned) {
            recordBackupSafely(
                contacts = beforeSnapshot,
                actionType = "PRUNE_NUMBERS",
                description = "Pruned inactive secondary numbers on ${beforeSnapshot.size} contacts"
            )
            return rebuildLocalCacheFromProvider()
        }
        return false
    }

    override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
        val restored = contactsProviderSource.restoreContactNumbers(contacts)
        return if (restored) rebuildLocalCacheFromProvider() else false
    }

    override suspend fun getDuplicateGroups(type: ContactType): List<com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary> {
        return when(type) {
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberGroups()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailGroups()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameGroups()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameGroups()
            else -> emptyList()
        }
    }

    override suspend fun getAccountGroups(): List<com.ogabassey.contactscleaner.domain.model.AccountGroupSummary> {
        return contactDao.getAccountGroups()
    }

    override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> {
        val entities = when(type) {
            ContactType.DUP_NUMBER -> contactDao.getContactsByNumberKey(key)
            ContactType.DUP_EMAIL -> contactDao.getContactsByEmailKey(key)
            ContactType.DUP_NAME -> contactDao.getContactsByNameKey(key)
            ContactType.DUP_SIMILAR_NAME -> contactDao.getContactsBySimilarNameKey(key)
            else -> emptyList()
        }
        return entities.map { it.toDomain() }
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
                    "ContactRepository",
                    "Skipping synced duplicate group during merge type=$type index=${index + 1}/${groups.size} contacts=${contacts.size} mergeable=${mergeableContacts.size}"
                )
            } else if (mergeableContacts.size > 1) {
                val ids = mergeableContacts.map { it.id }
                if (performProviderMerge(ids)) {
                    successCount++
                } else {
                    failedMergeableCount++
                    Logger.w(
                        "ContactRepository",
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
        val result = standardizeFormatBatch(ids)
        if (result.updatedIds.isNotEmpty()) {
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

        Logger.i("ContactRepository", "standardizeAllFormatIssues started total=$total")

        // Pre-fetched contact names for streaming display without 999 SQLite variable limit
        val contactNames = contactEntities.associate { it.id to (it.displayName ?: "Unknown") }

        // Track recent items for streaming log
        val recentItems = mutableListOf<String>()

        // 2026 Optimization: Smaller batches (50) for 10x faster visual feedback
        // Previously used 500 which caused "stuck at 0%" perception
        ids.chunked(50).forEachIndexed { batchIndex, batch ->
            try {
                val batchResult = standardizeFormatBatch(batch)
                if (batchResult.updatedIds.isNotEmpty()) {
                    successCount += batchResult.updatedIds.size
                    updatedContactIds.addAll(batchResult.updatedIds)

                    // Add batch items to recent list for streaming display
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
                    "ContactRepository",
                    "standardizeAllFormatIssues batch=${batchIndex + 1} processed=$processedCount/$total updated=${batchResult.updatedIds.size} successCount=$successCount attempted=${batchResult.attemptedCount}"
                )

                emit(CleanupStatus.Progress(
                    progress = progress.coerceAtMost(1f),
                    message = "Standardizing: ${currentItem ?: "..."} [$processedCount of $total]",
                    details = CleanupDetails(
                        processed = processedCount,
                        total = total,
                        currentItem = currentItem,
                        recentItems = recentItems.toList()
                    )
                ))
            } catch (e: CancellationException) {
                Logger.w(
                    "ContactRepository",
                    "standardizeAllFormatIssues cancelled batch=${batchIndex + 1} processed=$processedCount/$total successCount=$successCount reason=${e.message ?: "none"}"
                )
                throw e
            }
        }

        if (updatedContactIds.isNotEmpty()) {
            // ⚡ Bolt Optimization: Replace chained mapping sequence with single-pass indexed loop.
            val updatedContacts = ArrayList<Contact>(updatedContactIds.size)
            for (i in contactEntities.indices) {
                val entity = contactEntities[i]
                if (updatedContactIds.contains(entity.id)) {
                    updatedContacts.add(entity.toDomain())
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
                    "ContactRepository",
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
                "ContactRepository",
                "standardizeAllFormatIssues completed successCount=$successCount total=$total remaining=$remainingCount message=${finalStatus.message}"
            )
            is CleanupStatus.Error -> Logger.e(
                "ContactRepository",
                "standardizeAllFormatIssues failed successCount=$successCount total=$total remaining=$remainingCount"
            )
            is CleanupStatus.Partial -> Logger.w(
                "ContactRepository",
                "standardizeAllFormatIssues partial successCount=$successCount total=$total remaining=$remainingCount message=${finalStatus.message}"
            )
            is CleanupStatus.Progress -> Unit
        }

        emit(finalStatus)
    }

    override suspend fun getContactsAllSnapshot(): List<Contact> = withContext(Dispatchers.IO) {
        contactDao.getAllContacts().map { it.toDomain() }
    }

    override suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getContactsByIds(it) }
            .map { it.toDomain() }
    }

    override suspend fun getContactsSnapshotByType(type: ContactType): List<Contact> = withContext(Dispatchers.IO) {
        val entities = when (type) {
            ContactType.ALL -> contactDao.getAllContacts()
            ContactType.WHATSAPP -> contactDao.getWhatsAppContactsSnapshot()
            ContactType.TELEGRAM -> contactDao.getTelegramContactsSnapshot()
            ContactType.NON_WHATSAPP -> contactDao.getNonWhatsAppContactsSnapshot()
            ContactType.JUNK -> contactDao.getJunkContactsSnapshot()
            ContactType.JUNK_SUSPICIOUS -> emptyList()
            ContactType.DUPLICATE -> contactDao.getDuplicateContactsSnapshot()
            ContactType.FORMAT_ISSUE -> contactDao.getFormatIssueContactsSnapshot()
            ContactType.SENSITIVE -> contactDao.getSensitiveContactsSnapshot()
            // Granular Duplicates
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberContactsSnapshot()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailContactsSnapshot()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameContactsSnapshot()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameContactsSnapshot()
            ContactType.DUP_CROSS_ACCOUNT -> contactDao.getCrossAccountContactsSnapshot()
            // Granular Junk
            ContactType.JUNK_NO_NAME -> contactDao.getNoNameContactsSnapshot()
            ContactType.JUNK_NO_NUMBER -> contactDao.getNoNumberContactsSnapshot()
            ContactType.JUNK_INVALID_CHAR -> contactDao.getInvalidCharContactsSnapshot()
            ContactType.JUNK_LONG_NUMBER -> contactDao.getLongNumberContactsSnapshot()
            ContactType.JUNK_SHORT_NUMBER -> contactDao.getShortNumberContactsSnapshot()
            ContactType.JUNK_REPETITIVE -> contactDao.getRepetitiveNumberContactsSnapshot()
            ContactType.JUNK_SYMBOL -> contactDao.getSymbolNameContactsSnapshot()
            ContactType.JUNK_NUMERICAL_NAME -> contactDao.getNumericalNameContactsSnapshot()
            ContactType.JUNK_EMOJI_NAME -> contactDao.getEmojiNameContactsSnapshot()
            ContactType.JUNK_FANCY_FONT -> contactDao.getFancyFontNameContactsSnapshot()
            // V3
            ContactType.ACCOUNT -> contactDao.getAllContacts() // Default fallback for accounts
        }

        // ⚡ Bolt Optimization: Replace multiple passes (.map + .sortedBy) with single pass and in-place sort
        val domainContacts = ArrayList<Contact>(entities.size)
        for (i in entities.indices) {
            domainContacts.add(entities[i].toDomain())
        }
        domainContacts.sortBy { it.name ?: "" }
        domainContacts
    }

    override suspend fun updateScanResultSummary() = withContext(Dispatchers.IO) {
        Logger.d("ContactRepository", "Updating ScanResult Summary from DB (optimized single query)...")

        // 2026 Best Practice: Use consolidated getScanStats() query instead of 23 separate queries
        val stats = contactDao.getScanStats()

        if (stats.total == 0) {
            scanResultProvider.scanResult = null
            return@withContext
        }

        val result = ScanResult(
            total = stats.total,
            rawCount = usageRepository.rawScannedCount.first(),
            whatsAppCount = stats.whatsAppCount,
            telegramCount = stats.telegramCount,
            nonWhatsAppCount = stats.nonWhatsAppCount,
            junkCount = stats.junkCount,
            duplicateCount = stats.duplicateCount,
            noNameCount = stats.noNameCount,
            noNumberCount = stats.noNumberCount,
            emailDuplicateCount = stats.duplicateEmailCount,
            numberDuplicateCount = stats.duplicateNumberCount,
            nameDuplicateCount = stats.duplicateNameCount,
            accountCount = stats.accountCount,
            similarNameCount = stats.similarNameCount,
            invalidCharCount = stats.invalidCharCount,
            longNumberCount = stats.longNumberCount,
            shortNumberCount = stats.shortNumberCount,
            repetitiveNumberCount = stats.repetitiveNumberCount,
            symbolNameCount = stats.symbolNameCount,
            numericalNameCount = stats.numericalNameCount,
            emojiNameCount = stats.emojiNameCount,
            fancyFontCount = stats.fancyFontCount,
            formatIssueCount = stats.formatIssueCount,
            sensitiveCount = stats.sensitiveCount,
            crossAccountDuplicateCount = stats.crossAccountCount
        )
        scanResultProvider.scanResult = result
    }

    private suspend fun performProviderMerge(contactIds: List<Long>, customName: String? = null): Boolean = UndoUseCase.mutationLock.withLock {
        if (!customName.isNullOrBlank()) return false
        if (contactIds.size !in 2..20) return false
        val cards = contactDao.getContactsByIds(contactIds)
        if (cards.any { it.duplicateType == null || it.matchingKey.isNullOrBlank() } ||
            cards.map { it.duplicateType to it.matchingKey }.distinct().size != 1) return false
        val versions = cards.associate { it.id to (it.platformUid ?: return false) }
        if (versions.size != contactIds.size) return false
        return contactsProviderSource.linkContacts(contactIds, versions) { raw ->
            backupRepository.performBackup(
                raw.mapIndexed { index, id -> Contact(id, cards.first { it.id == contactIds[index] }.displayName, emptyList(), normalizedNumber = null) },
                "LINK", "Android link • ${raw.size} source cards"
            )
        }
    }

    override suspend fun undoLink(snapshot: com.ogabassey.contactscleaner.domain.repository.Snapshot): Boolean {
        if (snapshot.actionType != "LINK") return false
        if (!contactsProviderSource.unlinkContacts(snapshot.contacts.map { it.id })) return false
        return rebuildLocalCacheFromProvider()
    }

    private suspend fun rebuildLocalCacheFromProvider(): Boolean {
        try {
            var sawSuccess = false
            var sawError = false

            scanContacts().collect { status ->
                when (status) {
                    is ScanStatus.Success -> sawSuccess = true
                    is ScanStatus.Error -> {
                        sawError = true
                        Logger.e("ContactRepository", "Failed to refresh local cache after provider write: ${status.message}")
                    }
                    else -> Unit
                }
            }

            return sawSuccess && !sawError
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactRepository", "Failed to refresh local cache after provider write", e)
            updateScanResultSummary()
            return false
        }
    }

    private suspend fun rebuildDuplicateMetadataFromLocalCache(): Boolean {
        return try {
            val ignoredIds = ignoredContactDao.getAllIds().mapNotNull { it.toLongOrNull() }.toSet()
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
            Logger.e("ContactRepository", "Failed to rebuild duplicate metadata after delete", e)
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

    override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String> = withContext(Dispatchers.Default) {
        val numbers = LinkedHashSet<String>()
        val batchSize = 1000
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(batchSize, offset)
            if (batch.isEmpty()) break
            numbers.addAll(
                WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(batch) { raw ->
                    formatDetector.normalizeToE164(raw)
                }
            )
            offset += batchSize
        }

        numbers.toList()
    }

    override suspend fun getDeltaPhoneNumbersForWhatsAppAccuracy(
        alreadyVerifiedDigits: Set<String>
    ): List<String> = withContext(Dispatchers.Default) {
        val numbers = LinkedHashSet<String>()
        val batchSize = 1000
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(batchSize, offset)
            if (batch.isEmpty()) break
            numbers.addAll(
                WhatsAppAccuracyMatcher.extractDeltaPhoneNumbersForFastCheck(
                    contacts = batch,
                    alreadyVerifiedDigits = alreadyVerifiedDigits
                ) { raw ->
                    formatDetector.normalizeToE164(raw)
                }
            )
            offset += batchSize
        }

        numbers.toList()
    }

    override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>): Int = withContext(Dispatchers.Default) {
        val normalizedResults = WhatsAppAccuracyMatcher.normalizeResults(results)
        if (normalizedResults.isEmpty()) return@withContext 0

        var updatedCount = 0
        val batchSize = 500
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(batchSize, offset)
            if (batch.isEmpty()) break

            val updatedBatch = WhatsAppAccuracyMatcher
                .applyResults(
                    contacts = batch,
                    results = normalizedResults,
                    normalizer = { formatDetector.normalizeToE164(it) },
                    preserveExistingWhatsAppOnUnnormalizedLocal = true
                )
                .filterIndexed { index, updated -> updated.isWhatsApp != batch[index].isWhatsApp }

            if (updatedBatch.isNotEmpty()) {
                contactDao.insertContacts(updatedBatch)
                updatedCount += updatedBatch.size
            }

            offset += batchSize
        }

        updateScanResultSummary()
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

    override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean {
        val longId = id.toLongOrNull() ?: return false
        ignoredContactDao.insert(com.ogabassey.contactscleaner.data.db.entity.IgnoredContact(id, displayName, reason, System.currentTimeMillis()))
        contactDao.clearAllIssueFlagsForIgnored(longId)
        updateScanResultSummary()
        return true
    }

    override suspend fun unignoreContact(id: String): Boolean {
        ignoredContactDao.delete(id)
        return rebuildLocalCacheFromProvider()
    }

    override fun getIgnoredContacts(): Flow<List<com.ogabassey.contactscleaner.data.db.entity.IgnoredContact>> {
        return ignoredContactDao.getAll()
    }

    override fun getAccountCount(): Flow<Int> = flow {
        emit(contactDao.countAccounts())
    }.flowOn(Dispatchers.IO)

    /**
     * Get all contacts that exist in multiple accounts, grouped by matching key.
     */
    override suspend fun getCrossAccountContacts(): List<CrossAccountContact> {
        val allInstances = contactDao.getCrossAccountContactsSnapshot()

        // ⚡ Bolt Optimization: Replace multiple passes (.groupBy.filter.mapNotNull.sortedBy)
        // with a single-pass loop into a LinkedHashMap to eliminate intermediate allocations.
        val groups = LinkedHashMap<String, MutableList<com.ogabassey.contactscleaner.data.db.entity.LocalContact>>()
        for (instance in allInstances) {
            val key = instance.matchingKey
            if (!key.isNullOrBlank()) {
                groups.getOrPut(key) { ArrayList() }.add(instance)
            }
        }

        val result = ArrayList<CrossAccountContact>(groups.size)
        for ((key, instances) in groups) {
            if (instances.isNotEmpty()) {
                val first = instances.first()

                val accounts = ArrayList<AccountInstance>(instances.size)
                for (instance in instances) {
                    accounts.add(
                        AccountInstance(
                            contactId = instance.id,
                            accountType = instance.accountType,
                            accountName = instance.accountName,
                            displayLabel = getAccountDisplayLabel(instance.accountType, instance.accountName)
                        )
                    )
                }

                result.add(
                    CrossAccountContact(
                        name = first.displayName,
                        matchingKey = key,
                        primaryNumber = first.rawNumbers.firstNonBlankSegment(','),
                        primaryEmail = first.rawEmails.firstNonBlankSegment(','),
                        accounts = accounts
                    )
                )
            }
        }

        result.sortBy { it.name ?: "" }
        return result
    }

    /**
     * Get all instances of a contact across accounts by matching key.
     */
    override suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact> {
        return contactDao.getContactInstancesByMatchingKey(matchingKey).map { it.toDomain() }
    }

    /**
     * Consolidate a contact to a single account by deleting it from all other accounts.
     * @param matchingKey The matching key of the contact to consolidate
     * @param keepAccountType The account type to keep (e.g., "com.google")
     * @param keepAccountName The account name to keep (e.g., "user@gmail.com")
     * @return True if successful
     */
    override suspend fun consolidateContactToAccount(
        matchingKey: String,
        keepAccountType: String?,
        keepAccountName: String?
    ): Boolean {
        val instances = contactDao.getContactInstancesByMatchingKey(matchingKey)
        if (instances.size < 2) return false

        // Find IDs to delete (all except the one to keep)
        val keep = instances.filter { it.accountType == keepAccountType && it.accountName == keepAccountName }
        if (keep.isEmpty()) return false
        return deleteContactsByIds(instances.filterNot { it in keep }.map { it.id })
    }

    override suspend fun consolidateContactsToAccount(
        matchingKeys: List<String>,
        keepAccountType: String?,
        keepAccountName: String?
    ): Flow<CleanupStatus> = flow {
        val distinctKeys = matchingKeys.distinct()
        if (distinctKeys.isEmpty()) {
            emit(CleanupStatus.Success("No contacts to consolidate"))
            return@flow
        }

        val allRemovableIds = LinkedHashSet<Long>()
        var eligibleGroupCount = 0

        distinctKeys.forEachIndexed { index, key ->
            val instances = contactDao.getContactInstancesByMatchingKey(key)
            if (instances.size >= 2) {
                val keep = instances.filter { it.accountType == keepAccountType && it.accountName == keepAccountName }
                if (keep.isNotEmpty()) {
                    val removable = instances.filterNot { it in keep }.map { it.id }
                    if (removable.isNotEmpty()) {
                        allRemovableIds.addAll(removable)
                        eligibleGroupCount++
                    }
                }
            }
            val progress = ((index + 1).toFloat() / distinctKeys.size.toFloat()) * 0.5f
            emit(CleanupStatus.Progress(progress, "Inspecting ${index + 1} of ${distinctKeys.size}"))
        }

        if (allRemovableIds.isEmpty()) {
            updateScanResultSummary()
            emit(CleanupStatus.Error("No eligible copies found for the selected account"))
            return@flow
        }

        emit(CleanupStatus.Progress(0.75f, "Consolidating $eligibleGroupCount contacts..."))
        val moved = deleteContactsByIds(allRemovableIds.toList())
        updateScanResultSummary()

        when {
            !moved -> emit(CleanupStatus.Error("Failed to consolidate contacts. Check for linked cards and scan again."))
            eligibleGroupCount == distinctKeys.size -> emit(CleanupStatus.Success("Consolidated $eligibleGroupCount contacts successfully"))
            else -> emit(CleanupStatus.Partial("Consolidated $eligibleGroupCount of ${distinctKeys.size} contacts"))
        }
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

            // 1. Fetch fresh data from provider
            val before = contactsProviderSource.trashTokens(ids)
            val freshContacts = contactsProviderSource.getContactsSnapshot(ids, whatsAppIds, telegramIds)
            val versions = ScanVersion(before, contactsProviderSource.trashTokens(ids))

            // 2. Process contacts using extracted helper (2026 Best Practice: DRY)
            val ignoredIdsStrings = ignoredContactDao.getAllIds()
            val ignoredIds = HashSet<Long>(ignoredIdsStrings.size)
            for (i in ignoredIdsStrings.indices) {
                val parsed = ignoredIdsStrings[i].toLongOrNull()
                if (parsed != null) ignoredIds.add(parsed)
            }
            val cachedWhatsAppResults = getValidCachedWhatsAppResults()

            // 3. Update DB
            // First check if any contacts were NOT returned (deleted externally)
            val returnedIds = HashSet<Long>(freshContacts.size)
            val validatedEntities = ArrayList<LocalContact>(freshContacts.size)
            for (i in freshContacts.indices) {
                val contact = applyCachedWhatsAppResult(
                    contact = processContactToEntity(freshContacts[i], ignoredIds),
                    cachedWhatsAppResults = cachedWhatsAppResults
                )
                returnedIds.add(contact.id)

                val isValid = contact.id > 0 &&
                    (contact.displayName?.length ?: 0) <= 1000 &&
                    contact.rawNumbers.length <= 10000 &&
                    contact.rawEmails.length <= 10000
                if (isValid) {
                    validatedEntities.add(contact.copy(platformUid = versions[contact.id]))
                } else {
                    Logger.w("ContactRepository", "Filtered invalid refreshed contact: id=${contact.id}")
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
            Logger.e("ContactRepository", "Failed to refresh contacts", e)
            return false
        }
    }

    private fun getAccountDisplayLabel(accountType: String?, accountName: String? = null): String {
        return when {
            accountType == null || accountType.isEmpty() -> "Local"
            accountType.contains("google", ignoreCase = true) -> {
                // Show actual email address for Gmail accounts to distinguish between multiple accounts
                accountName?.takeIf { it.contains("@") } ?: "Gmail"
            }
            accountType.contains("icloud", ignoreCase = true) -> "iCloud"
            accountType.contains("exchange", ignoreCase = true) -> "Exchange"
            accountType.contains("yahoo", ignoreCase = true) -> "Yahoo"
            accountType.contains("outlook", ignoreCase = true) -> "Outlook"
            else -> accountType.substringAfterLast(".").replaceFirstChar { it.uppercase() }
        }
    }
}
