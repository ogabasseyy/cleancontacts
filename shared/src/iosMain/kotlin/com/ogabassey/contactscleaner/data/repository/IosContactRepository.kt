package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.data.source.IosContactsSource
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.CleanupDetails
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.model.groupedIds
import com.ogabassey.contactscleaner.domain.model.liveTrashCards
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.CacheSnapshot
import com.ogabassey.contactscleaner.domain.repository.Snapshot
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import com.ogabassey.contactscleaner.platform.Logger
import com.ogabassey.contactscleaner.util.formatWithCommas
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * iOS ContactRepository implementation using CNContactStore.
 *
 * 2026 KMP Best Practice: Platform-specific repository implementation extending [BaseContactRepository].
 */
class IosContactRepository(
    contactDao: ContactDao,
    private val contactsSource: IosContactsSource,
    junkDetector: JunkDetector,
    duplicateDetector: DuplicateDetector,
    formatDetector: FormatDetector,
    sensitiveDetector: SensitiveDataDetector,
    ignoredContactDao: IgnoredContactDao,
    scanResultProvider: ScanResultProvider,
    usageRepository: UsageRepository,
    backupRepository: BackupRepository,
    private val whatsAppRepository: WhatsAppDetectorRepository? = null,
    private val settings: Settings? = null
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

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"

        /** Returns true if the number is a candidate for format normalization. */
        fun isNormalizable(number: String): Boolean = BaseContactRepository.isNormalizable(number)
    }

    override val logTag: String = "IosContactRepository"
    override val defaultAccountLabel: String = "iOS"

    override suspend fun scanContacts(): Flow<ScanStatus> = flow {
        emit(ScanStatus.Progress(0.05f, "Loading contacts from device..."))
        emit(ScanStatus.Progress(0.10f, "Initializing scan..."))

        // Fetch all contacts from iOS excluding Trashed cards
        val hidden = trash().mapNotNull { it.platform_uid }.toSet()
        val contacts = contactsSource.getAllContacts().filterNot { it.platform_uid in hidden }
        val total = contacts.size

        if (total == 0) {
            contactDao.replaceAllContacts(emptyList())
            updateScanResultSummary()
            emit(ScanStatus.Success(ScanResult()))
            return@flow
        }

        emit(ScanStatus.Progress(0.15f, "Analyzing ${total.formatWithCommas()} contacts..."))
        usageRepository.updateRawScannedCount(total)

        // Load cached WhatsApp numbers using atomic cache snapshot
        var whatsAppPhoneNumbers = emptySet<String>()
        val deviceId = settings?.getStringOrNull(KEY_DEVICE_ID)
        if (deviceId != null && whatsAppRepository != null) {
            try {
                emit(ScanStatus.Progress(0.18f, "Loading WhatsApp cache..."))
                when (val snapshot = whatsAppRepository.getValidCacheSnapshot()) {
                    is CacheSnapshot.Valid -> {
                        whatsAppPhoneNumbers = snapshot.numbers
                        Logger.d("Logger", "📱 Using cached WhatsApp numbers: ${snapshot.numbers.size} (business: ${snapshot.businessCount})")
                    }
                    is CacheSnapshot.SyncInProgress -> {
                        Logger.d("Logger", "⏳ WhatsApp cache sync in progress, using empty set for now")
                    }
                    is CacheSnapshot.Invalid -> {
                        val status = whatsAppRepository.getSessionStatus(deviceId)
                        if (status.connected) {
                            Logger.e("Logger", "⚠️ WhatsApp cache empty/stale. Please sync WhatsApp contacts.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("Logger", "⚠️ Could not load WhatsApp cache: ${e.message}")
            }
        }
        emit(ScanStatus.Progress(0.20f, "Processing contacts..."))

        val ignoredIds = loadIgnoredIdsSet()
        val validatedContacts = withContext(Dispatchers.Default) {
            val resultList = ArrayList<LocalContact>(contacts.size)
            for (i in contacts.indices) {
                val entity = processContactToEntity(
                    contact = contacts[i],
                    ignoredIds = ignoredIds,
                    checkProviderNormalizedDiff = false,
                    whatsAppPhoneNumbers = whatsAppPhoneNumbers
                )
                if (!isValidEntity(entity)) {
                    Logger.e("Logger", "⚠️ Filtered invalid contact: id=${entity.id}")
                } else {
                    resultList.add(entity)
                }
            }
            resultList
        }

        emit(ScanStatus.Progress(0.70f, "Saving contacts to database..."))
        emit(ScanStatus.Progress(0.80f, "Analyzing duplicates..."))
        val finalContacts = withContext(Dispatchers.Default) {
            ContactDuplicateMetadataResolver.apply(validatedContacts, duplicateDetector, ignoredIds)
        }

        contactDao.replaceAllContacts(applyGroups(finalContacts))
        emit(ScanStatus.Progress(0.85f, "Contacts saved."))
        emit(ScanStatus.Progress(0.90f, "Calculating result statistics..."))

        updateScanResultSummary()
        val result = scanResultProvider.scanResult ?: ScanResult()

        emit(ScanStatus.Success(result))
    }

    override suspend fun permanentlyDelete(snapshot: Snapshot): Boolean {
        if (snapshot.actionType != "TRASH" || snapshot.contacts.isEmpty()) return false
        return contactsSource.deleteContacts(snapshot.contacts)
    }

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = UndoUseCase.mutationLock.withLock {
        if (contactIds.isEmpty() || contactIds.distinct().size != contactIds.size) return false
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.size != contactIds.size) return false
        if (cards.mapNotNull { it.platform_uid }.distinct().size != cards.size) return false
        val live = cards.chunked(200).flatMap { batch ->
            contactsSource.getContactsByUids(batch.mapNotNull { it.platform_uid })
        }
        val selected = liveTrashCards(cards, live) ?: return false
        val existing = trash().map { it.platform_uid }.toSet()
        if (selected.any { it.platform_uid in existing }) return false
        selected.chunked(TRASH_SNAPSHOT_BATCH_SIZE).forEach { batch ->
            backupRepository.performBackup(batch, "TRASH", "Trash • ${batch.size} cards still on device")
        }
        contactIds.chunked(SQLITE_ID_QUERY_BATCH_SIZE).forEach { contactDao.deleteContacts(it) }
        val ignoredIds = loadIgnoredIdsSet()
        val rebuilt = withContext(Dispatchers.Default) {
            ContactDuplicateMetadataResolver.apply(contactDao.getAllContacts(), duplicateDetector, ignoredIds)
        }
        contactDao.replaceAllContacts(applyGroups(rebuilt))
        updateScanResultSummary()
        return true
    }

    override suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus> = flow {
        val contacts = getContactsSnapshotByType(type)
        if (contacts.isEmpty()) {
            emit(CleanupStatus.Error("No contacts to move"))
            return@flow
        }

        val existingTrashedUids = trash().mapNotNull { it.platform_uid }.toSet()
        val candidateUids = contacts.mapNotNull { card ->
            card.platform_uid?.takeIf { it.isNotBlank() && it !in existingTrashedUids }
        }.distinct()
        val liveUids = candidateUids.chunked(200).flatMap { batch ->
            contactsSource.getContactsByUids(batch)
        }.mapNotNull { it.platform_uid }.toSet()

        val selection = TrashCandidateFilter.filterIosCandidates(
            contacts = contacts,
            liveUids = liveUids,
            existingTrashedUids = existingTrashedUids
        )
        val eligibleIds = selection.eligibleIds
        val skippedCount = selection.skippedCount
        if (eligibleIds.isEmpty()) {
            emit(CleanupStatus.Error("Could not move these cards to Trash. Check for linked cards and scan again."))
            return@flow
        }

        emit(CleanupStatus.Progress(0.2f, "Moving ${eligibleIds.size} contacts to Trash..."))
        if (deleteContactsByIds(eligibleIds)) {
            val suffix = if (skippedCount > 0) {
                " ($skippedCount linked/changed ${if (skippedCount == 1) "card" else "cards"} skipped)"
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
        return if (success) rebuildLocalCacheFromProvider() else false
    }

    override suspend fun saveContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        val success = contactsSource.restoreContacts(contacts)
        return if (success) rebuildLocalCacheFromProvider() else false
    }

    override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean {
        if (updates.isEmpty()) return true
        val entities = getEntitiesByIdsChunked(updates.keys)
        if (entities.isEmpty()) return false

        val uidToName = LinkedHashMap<String, String>()
        val beforeContacts = ArrayList<Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val newName = updates[entity.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            uidToName[uid] = newName
            beforeContacts.add(entity.toDomainContact())
        }
        if (uidToName.isEmpty()) return false

        recordBackupSafely(
            contacts = beforeContacts,
            actionType = "WHATSAPP_NAME_SYNC",
            description = "Updated ${uidToName.size} contacts with WhatsApp names"
        )
        val snapshotId = backupRepository.getLastSnapshot()
            ?.takeIf { it.actionType == "WHATSAPP_NAME_SYNC" }
            ?.id

        val updated = try {
            contactsSource.updateContactDisplayNames(uidToName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rollbackWriteAheadSnapshot("WHATSAPP_NAME_SYNC", snapshotId)
            throw e
        }

        if (updated) {
            return rebuildLocalCacheFromProvider()
        }
        rollbackWriteAheadSnapshot("WHATSAPP_NAME_SYNC", snapshotId)
        return false
    }

    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
        val trashed = trash()
        val trashedIds = trashed.mapTo(HashSet()) { it.id }
        val trashedUids = trashed.mapNotNullTo(HashSet()) { it.platform_uid }
        val activeContacts = contacts.filterNot { card ->
            card.id in trashedIds || (!card.platform_uid.isNullOrBlank() && card.platform_uid in trashedUids)
        }
        if (activeContacts.isEmpty()) return true

        val uidToName = LinkedHashMap<String, String?>()
        val fallbackIds = ArrayList<Long>()
        for (contact in activeContacts) {
            val name = contact.name?.trim()?.takeIf { it.isNotEmpty() }
            val uid = contact.platform_uid
            if (!uid.isNullOrBlank()) {
                uidToName[uid] = name
            } else {
                fallbackIds.add(contact.id)
            }
        }
        if (fallbackIds.isNotEmpty()) {
            val byId = activeContacts.associateBy { it.id }
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                if (uid in trashedUids || !byId.containsKey(entity.id)) continue
                val name = byId[entity.id]?.name?.trim()?.takeIf { it.isNotEmpty() }
                uidToName[uid] = name
            }
        }
        if (uidToName.isEmpty()) return false
        val updated = contactsSource.restoreContactDisplayNames(uidToName)
        return if (updated) rebuildLocalCacheFromProvider() else false
    }

    override suspend fun enrichContactsWithBusinessProfiles(
        enrichments: List<ContactBusinessEnrichment>
    ): Boolean {
        if (enrichments.isEmpty()) return true
        val entities = getEntitiesByIdsChunked(enrichments.map { it.contactId })
        if (entities.isEmpty()) return false

        val byId = enrichments.associateBy { it.contactId }
        val enrichmentsByUid = LinkedHashMap<String, ContactBusinessEnrichment>()
        val beforeContacts = ArrayList<Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val enrichment = byId[entity.id] ?: continue
            enrichmentsByUid[uid] = enrichment
            beforeContacts.add(entity.toDomainContact())
        }
        if (enrichmentsByUid.isEmpty()) return false

        val enriched = contactsSource.enrichContactsWithBusinessProfiles(enrichmentsByUid)
        if (enriched) {
            recordBackupSafely(
                contacts = beforeContacts,
                actionType = "BUSINESS_ENRICH",
                description = "Enriched ${enrichmentsByUid.size} contacts with WhatsApp Business profiles"
            )
            return rebuildLocalCacheFromProvider()
        }
        return false
    }

    override suspend fun assignBusinessCategoryLabels(
        assignments: List<BusinessCategoryLabelAssignment>
    ): Int {
        if (assignments.isEmpty()) return 0
        val entities = getEntitiesByIdsChunked(assignments.map { it.contactId }.distinct())
        if (entities.isEmpty()) return 0

        val uidByContactId = entities.mapNotNull { e -> e.platformUid?.let { e.id to it } }.toMap()
        val labelsByUid = LinkedHashMap<String, MutableSet<String>>()
        for (assignment in assignments) {
            val uid = uidByContactId[assignment.contactId] ?: continue
            labelsByUid.getOrPut(uid) { LinkedHashSet() }.add(assignment.categoryLabel)
        }
        if (labelsByUid.isEmpty()) return 0

        val assigned = contactsSource.assignBusinessCategoryLabels(labelsByUid)
        if (assigned > 0) {
            recordBackupSafely(
                contacts = entities.map { it.toDomainContact() },
                actionType = "BUSINESS_LABELS",
                description = "Assigned $assigned business contacts to category labels"
            )
        }
        return assigned
    }

    override suspend fun pruneSecondaryNumbers(
        removalsByContactId: Map<Long, List<String>>
    ): Boolean {
        if (removalsByContactId.isEmpty()) return true
        val entities = getEntitiesByIdsChunked(removalsByContactId.keys)
        if (entities.isEmpty()) return false

        val removalsByUid = LinkedHashMap<String, List<String>>()
        val beforeContacts = ArrayList<Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val removals = removalsByContactId[entity.id]?.takeIf { it.isNotEmpty() } ?: continue
            removalsByUid[uid] = removals
            beforeContacts.add(entity.toDomainContact())
        }
        if (removalsByUid.isEmpty()) return false

        recordBackupSafely(
            contacts = beforeContacts,
            actionType = "PRUNE_NUMBERS",
            description = "Pruned inactive secondary numbers on ${removalsByUid.size} contacts"
        )
        val snapshotId = backupRepository.getLastSnapshot()
            ?.takeIf { it.actionType == "PRUNE_NUMBERS" }
            ?.id

        val pruned = try {
            contactsSource.pruneSecondaryNumbers(removalsByUid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rollbackWriteAheadSnapshot("PRUNE_NUMBERS", snapshotId)
            throw e
        }

        if (pruned) {
            return rebuildLocalCacheFromProvider()
        }
        rollbackWriteAheadSnapshot("PRUNE_NUMBERS", snapshotId)
        return false
    }

    override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
        val trashed = trash()
        val trashedIds = trashed.mapTo(HashSet()) { it.id }
        val trashedUids = trashed.mapNotNullTo(HashSet()) { it.platform_uid }
        val activeContacts = contacts.filterNot { card ->
            card.id in trashedIds || (!card.platform_uid.isNullOrBlank() && card.platform_uid in trashedUids)
        }
        if (activeContacts.isEmpty()) return true

        val numbersByUid = LinkedHashMap<String, List<String>>()
        val fallbackIds = ArrayList<Long>()
        for (contact in activeContacts) {
            val uid = contact.platform_uid
            if (!uid.isNullOrBlank()) {
                numbersByUid[uid] = contact.numbers
            } else {
                fallbackIds.add(contact.id)
            }
        }
        if (fallbackIds.isNotEmpty()) {
            val byId = activeContacts.associateBy { it.id }
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                if (uid in trashedUids) continue
                val nums = byId[entity.id]?.numbers ?: continue
                numbersByUid[uid] = nums
            }
        }
        if (numbersByUid.isEmpty()) return false
        val restored = contactsSource.restoreContactNumbers(numbersByUid)
        return if (restored) rebuildLocalCacheFromProvider() else false
    }

    private suspend fun rollbackWriteAheadSnapshot(expectedActionType: String, snapshotId: Int?) {
        try {
            if (snapshotId != null) {
                backupRepository.clearLastSnapshot(snapshotId)
            } else {
                backupRepository.getLastSnapshot()?.let {
                    if (it.actionType == expectedActionType) {
                        backupRepository.clearLastSnapshot(it.id)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(logTag, "Failed to clear rolled-back $expectedActionType snapshot: ${e.message}")
        }
    }

    override suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus> = flow {
        emit(CleanupStatus.Progress(0f, "Finding duplicate groups..."))

        val groups = getDuplicateGroups(type)
        if (groups.isEmpty()) {
            emit(CleanupStatus.Success("No duplicate groups to merge"))
            return@flow
        }

        var merged = 0
        groups.forEachIndexed { index, group ->
            val progress = index.toFloat() / groups.size.toFloat()
            emit(CleanupStatus.Progress(progress, "Merging group ${index + 1}/${groups.size}..."))

            val contactsInGroup = getContactsInGroup(group.groupKey, type)
            if (contactsInGroup.size >= 2) {
                val success = performProviderMerge(contactsInGroup.map { it.id })
                if (success) merged++
            }
        }

        if (merged > 0) {
            rebuildLocalCacheFromProvider()
        } else {
            updateScanResultSummary()
        }

        if (merged == 0) emit(CleanupStatus.Error("No complete groups available. Scan again."))
        else emit(CleanupStatus.Success("Grouped $merged matches in Cleaner"))
    }

    override suspend fun standardizeFormat(ids: List<Long>): Boolean {
        if (ids.isEmpty()) return true
        var success = true
        val successfulEntities = mutableListOf<LocalContact>()
        val contacts = ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getFormatIssueContactsByIds(it) }

        for (entity in contacts) {
            val platformUid = entity.platformUid
            if (platformUid == null) {
                success = false
                continue
            }

            // Normalize ALL numbers on the contact, not just the first
            val updated = contactsSource.normalizeAllNumbers(platformUid) { rawNumber ->
                if (isNormalizable(rawNumber)) formatDetector.analyze(rawNumber)?.normalizedNumber else null
            }
            if (updated) {
                successfulEntities.add(entity)
            } else {
                success = false
            }
        }

        if (successfulEntities.isNotEmpty()) {
            val refreshed = refreshContacts(successfulEntities.map { it.toDomainContact() })
            if (!refreshed) {
                rebuildLocalCacheFromProvider()
            }
        }

        return success && successfulEntities.isNotEmpty()
    }

    override suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus> = flow {
        emit(CleanupStatus.Progress(0f, "Finding format issues..."))

        val formatIssues = contactDao.getFormatIssueContactsSnapshot()
        if (formatIssues.isEmpty()) {
            emit(CleanupStatus.Success("No format issues to fix"))
            return@flow
        }

        val total = formatIssues.size
        var successCount = 0
        var processedCount = 0
        val updatedContacts = ArrayList<Contact>()

        val contactNames = formatIssues.associate { it.id to (it.displayName ?: "Unknown") }
        val recentItems = mutableListOf<String>()

        // Process in batches of 25 for streaming progress on CNContactStore
        formatIssues.chunked(25).forEach { batch ->
            for (entity in batch) {
                val platformUid = entity.platformUid
                if (platformUid != null) {
                    val updated = contactsSource.normalizeAllNumbers(platformUid) { rawNumber ->
                        if (isNormalizable(rawNumber)) formatDetector.analyze(rawNumber)?.normalizedNumber else null
                    }
                    if (updated) {
                        updatedContacts.add(entity.toDomainContact())
                        successCount++

                        val name = contactNames[entity.id]
                        if (name != null) {
                            recentItems.add(0, "Updated: $name")
                            if (recentItems.size > 10) recentItems.removeLast()
                        }
                    }
                }
                processedCount++
            }

            val progress = processedCount.toFloat() / total.toFloat()
            val currentItem = batch.lastOrNull()?.let { contactNames[it.id] }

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
        }

        if (updatedContacts.isNotEmpty()) {
            recordBackupSafely(
                contacts = updatedContacts,
                actionType = "FORMAT",
                description = "Standardized ${updatedContacts.size} numbers"
            )
            val cacheRebuilt = rebuildLocalCacheFromProvider()
            if (!cacheRebuilt) {
                emit(CleanupStatus.Error("Standardized $successCount contacts but failed to refresh local cache"))
                return@flow
            }
        } else {
            updateScanResultSummary()
        }

        val remainingCount = contactDao.countFormatIssues().coerceIn(0, total)
        val resolvedCount = (total - remainingCount).coerceAtLeast(successCount.coerceAtMost(total))
        val completionStatus = when {
            remainingCount == 0 -> CleanupStatus.Success("Standardized $total phone numbers")
            resolvedCount > 0 -> CleanupStatus.Success("Standardized $resolvedCount contacts; $remainingCount need review")
            else -> CleanupStatus.Error("Could not update contacts")
        }
        emit(completionStatus)
    }

    override suspend fun refreshContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true

        return try {
            val uids = ArrayList<String>(contacts.size)
            val existingAccountInfo = HashMap<String, Pair<String?, String?>>(contacts.size)

            for (i in contacts.indices) {
                val contact = contacts[i]
                val platformUid = contact.platform_uid
                if (platformUid != null) {
                    uids.add(platformUid)
                    existingAccountInfo[platformUid] = Pair(contact.accountType, contact.accountName)
                }
            }
            if (uids.isEmpty()) return false

            val freshContacts = contactsSource.getContactsByUids(uids, existingAccountInfo)

            var whatsAppPhoneNumbers = emptySet<String>()
            if (whatsAppRepository != null && settings != null) {
                try {
                    val snapshot = whatsAppRepository.getValidCacheSnapshot()
                    if (snapshot is CacheSnapshot.Valid) {
                        whatsAppPhoneNumbers = snapshot.numbers
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.d("Logger", "Note: Could not load WhatsApp cache for refresh: ${e.message}")
                }
            }

            val ignoredIds = loadIgnoredIdsSet()
            val refreshedIds = HashSet<Long>(freshContacts.size)
            val validatedContacts = withContext(Dispatchers.Default) {
                val resultList = ArrayList<LocalContact>(freshContacts.size)
                for (i in freshContacts.indices) {
                    val entity = processContactToEntity(
                        contact = freshContacts[i],
                        ignoredIds = ignoredIds,
                        checkProviderNormalizedDiff = false,
                        whatsAppPhoneNumbers = whatsAppPhoneNumbers
                    )
                    if (entity.id > 0) {
                        refreshedIds.add(entity.id)
                    }
                    if (isValidEntity(entity)) {
                        resultList.add(entity)
                    }
                }
                resultList
            }

            val fetchedUids = freshContacts.mapNotNull { it.platform_uid }.toSet()
            val uidsSet = uids.toSet()
            val missingDbIds = HashSet<Long>()
            for (contact in contacts) {
                val uid = contact.platform_uid
                if (uid != null && uid in uidsSet && uid !in fetchedUids) {
                    missingDbIds.add(contact.id)
                }
            }

            val existingContacts = contactDao.getAllContacts()
            val retainedContacts = ArrayList<LocalContact>(existingContacts.size)
            for (contact in existingContacts) {
                if (contact.id !in missingDbIds && contact.id !in refreshedIds) {
                    retainedContacts.add(contact)
                }
            }
            val rebuiltContacts = withContext(Dispatchers.Default) {
                ContactDuplicateMetadataResolver.apply(retainedContacts + validatedContacts, duplicateDetector, ignoredIds)
            }
            contactDao.replaceAllContacts(applyGroups(rebuiltContacts))

            updateScanResultSummary()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error refreshing contacts: ${e.message}")
            false
        }
    }

    override suspend fun restoreContacts(contacts: List<Contact>): Boolean {
        val success = contactsSource.restoreContacts(contacts)
        if (success) {
            return rebuildLocalCacheFromProvider()
        }
        return false
    }

    private suspend fun performProviderMerge(contactIds: List<Long>, customName: String? = null): Boolean = UndoUseCase.mutationLock.withLock {
        if (!customName.isNullOrBlank() || contactIds.size < 2) return false
        val contacts = getEntitiesByIdsChunked(contactIds)
        val uids = contacts.mapNotNull { it.platformUid }.toSet()
        if (uids.size != contactIds.size || uids.any { it.isBlank() }) return false
        val live = uids.chunked(200).flatMap { batch ->
            contactsSource.getContactsByUids(batch)
        }
        if (live.mapNotNull { it.platform_uid }.toSet() != uids) return false
        val key = contacts.first().matchingKey ?: return false
        val type = contacts.first().duplicateType ?: return false
        if (contacts.any { it.matchingKey != key || it.duplicateType != type }) return false
        if (savedGroups().contains(uids)) return false
        backupRepository.performBackup(
            contacts.map {
                Contact(it.id, it.displayName, emptyList(), normalizedNumber = null, platform_uid = it.platformUid)
            },
            "GROUP",
            "Grouped ${uids.size} cards in Cleaner"
        )
        return true
    }

    private suspend fun savedGroups(exclude: Int? = null) =
        backupRepository.getAllSnapshots().first()
            .filter { it.actionType == "GROUP" && it.id != exclude }
            .map { group -> group.contacts.mapNotNull { it.platform_uid }.toSet() }

    private suspend fun applyGroups(rows: List<LocalContact>, exclude: Int? = null): List<LocalContact> {
        val groups = rows.filter { it.duplicateType != null }
            .groupBy { it.duplicateType to it.matchingKey }.values.map { group -> group.map { it.platformUid } }
        val hidden = groupedIds(savedGroups(exclude), groups)
        val trashed = trash().mapNotNull { it.platform_uid }.toSet()
        return rows.filterNot { it.platformUid in trashed }
            .map { if (it.platformUid in hidden) it.copy(duplicateType = null) else it }
    }

    override suspend fun undoLink(snapshot: Snapshot): Boolean {
        if (snapshot.actionType != "GROUP") return false
        val current = contactDao.getAllContacts()
        val ignoredIds = loadIgnoredIdsSet()
        val resolved = ContactDuplicateMetadataResolver.apply(current, duplicateDetector, ignoredIds)
        contactDao.replaceAllContacts(applyGroups(resolved, snapshot.id))
        updateScanResultSummary()
        return true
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
                        Logger.e("Logger", "Failed to refresh local cache after provider write: ${status.message}")
                    }
                    else -> Unit
                }
            }

            return sawSuccess && !sawError
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Failed to refresh local cache after provider write: ${e.message}")
            updateScanResultSummary()
            return false
        }
    }

    /**
     * Recalculate WhatsApp/Non-WhatsApp counts using cached WhatsApp numbers.
     * Processes contacts in batches to prevent OOM on large datasets (50k+).
     */
    override suspend fun recalculateWhatsAppCounts() = withContext(Dispatchers.Default) {
        if (whatsAppRepository == null) {
            Logger.e("Logger", "⚠️ WhatsApp repository not available for recalculation")
            return@withContext
        }

        try {
            val cachedNumbers = whatsAppRepository.getCachedNumbers()
            if (cachedNumbers.isEmpty()) {
                Logger.e("Logger", "⚠️ WhatsApp cache is empty, cannot recalculate")
                return@withContext
            }

            Logger.d("Logger", "📱 Recalculating WhatsApp flags using ${cachedNumbers.size} cached numbers...")

            val batchSize = 500
            val totalContacts = contactDao.countTotal()
            var offset = 0
            var totalUpdatedCount = 0

            while (offset < totalContacts) {
                val batch = contactDao.getContactsBatch(batchSize, offset)
                if (batch.isEmpty()) break

                val updatedContacts = ArrayList<LocalContact>(batch.size)
                for (i in batch.indices) {
                    val contact = batch[i]
                    val isOnWhatsApp = WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                        rawNumbers = contact.rawNumbers,
                        cachedNumbers = cachedNumbers,
                        normalizedNumber = contact.normalizedNumber,
                        normalizer = { formatDetector.normalizeToE164(it) }
                    )

                    if (contact.isWhatsApp != isOnWhatsApp) {
                        updatedContacts.add(contact.copy(isWhatsApp = isOnWhatsApp))
                    }
                }

                if (updatedContacts.isNotEmpty()) {
                    contactDao.insertContacts(updatedContacts)
                    totalUpdatedCount += updatedContacts.size
                }

                offset += batchSize
            }

            Logger.d("Logger", "✅ Updated WhatsApp flag for $totalUpdatedCount contacts (processed in batches of $batchSize)")
            updateScanResultSummary()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "❌ Failed to recalculate WhatsApp counts: ${e.message}")
        }
    }

    override suspend fun clearWhatsAppFlags() {
        // Restore iOS native container/label/IM-based WhatsApp flags after cloud accuracy is disconnected.
        rebuildLocalCacheFromProvider()
    }
}
