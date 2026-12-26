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

    private data class WriteAheadMutationOutcome(
        val succeeded: Boolean,
        val anyCommitted: Boolean
    )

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

    private suspend fun migrateLegacyIgnoredContactIds(contacts: List<Contact>) {
        if (contacts.isEmpty()) return
        val existingIgnored = ignoredContactDao.getAll().first()
        if (existingIgnored.isEmpty()) return

        val ignoredById = existingIgnored.associateBy { it.id }
        val migratedOldIds = HashSet<String>()
        for (i in contacts.indices) {
            val uid = contacts[i].platform_uid ?: continue
            if (uid.isBlank()) continue
            val oldId = IosContactsSource.legacyIosContactId(uid).toString()
            if (!migratedOldIds.add(oldId)) continue
            val oldRow = ignoredById[oldId] ?: continue
            val newId = IosContactsSource.stableContactId(uid).toString()
            if (newId != oldId) {
                ignoredContactDao.insert(oldRow.copy(id = newId))
                ignoredContactDao.delete(oldRow.id)
            }
        }
    }

    private suspend fun resolveAccuracyResultsFromValidSnapshot(
        snapshot: CacheSnapshot.Valid
    ): Map<String, Boolean> {
        val rawResults = whatsAppRepository?.getCachedAccuracyResults().orEmpty()
        val effectiveResults = if (rawResults.isNotEmpty()) {
            rawResults
        } else {
            snapshot.numbers.associateWith { true }
        }
        return WhatsAppAccuracyMatcher.normalizeResults(effectiveResults)
    }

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

        // Load cached WhatsApp accuracy results gated on atomic cache snapshot
        var cachedWhatsAppResults = emptyMap<String, Boolean>()
        val deviceId = settings?.getStringOrNull(KEY_DEVICE_ID)
        if (whatsAppRepository != null) {
            try {
                emit(ScanStatus.Progress(0.18f, "Loading WhatsApp cache..."))
                when (val snapshot = whatsAppRepository.getValidCacheSnapshot()) {
                    is CacheSnapshot.Valid -> {
                        cachedWhatsAppResults = resolveAccuracyResultsFromValidSnapshot(snapshot)
                        Logger.d(
                            "Logger",
                            "📱 Using cached WhatsApp accuracy results: ${cachedWhatsAppResults.size} (business: ${snapshot.businessCount})"
                        )
                    }
                    is CacheSnapshot.SyncInProgress -> {
                        Logger.d("Logger", "⏳ WhatsApp cache sync in progress, using native flags for now")
                    }
                    is CacheSnapshot.Invalid -> {
                        if (deviceId != null) {
                            val status = whatsAppRepository.getSessionStatus(deviceId)
                            if (status.connected) {
                                Logger.e("Logger", "⚠️ WhatsApp cache empty/stale. Please sync WhatsApp contacts.")
                            }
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

        migrateLegacyIgnoredContactIds(contacts)
        val ignoredIds = loadIgnoredIdsSet()
        val validatedContacts = withContext(Dispatchers.Default) {
            val resultList = ArrayList<LocalContact>(contacts.size)
            for (i in contacts.indices) {
                val entity = applyCachedWhatsAppResult(
                    contact = processContactToEntity(
                        contact = contacts[i],
                        ignoredIds = ignoredIds,
                        checkProviderNormalizedDiff = false
                    ),
                    cachedWhatsAppResults = cachedWhatsAppResults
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
        val live = ArrayList<Contact>(cards.size)
        for (batch in cards.chunked(200)) {
            val fetched = contactsSource.getContactsByUidsOrNull(batch.mapNotNull { it.platform_uid })
                ?: return false
            live.addAll(fetched)
        }
        val liveByUid = live.associateBy { it.platform_uid }
        val idsToDelete = LinkedHashSet<Long>(contactIds)
        val normalizedCards = cards.map { card ->
            val uid = card.platform_uid
            val current = if (uid != null) liveByUid[uid] else null
            if (uid != null &&
                current != null &&
                card.id == IosContactsSource.legacyIosContactId(uid) &&
                current.id == IosContactsSource.stableContactId(uid)
            ) {
                idsToDelete.add(current.id)
                card.copy(id = current.id)
            } else {
                card
            }
        }
        val selected = liveTrashCards(normalizedCards, live) ?: return false
        val existing = trash().map { it.platform_uid }.toSet()
        if (selected.any { it.platform_uid in existing }) return false
        selected.chunked(TRASH_SNAPSHOT_BATCH_SIZE).forEach { batch ->
            backupRepository.performBackup(batch, "TRASH", "Trash • ${batch.size} cards still on device")
        }
        idsToDelete.toList().chunked(SQLITE_ID_QUERY_BATCH_SIZE).forEach { contactDao.deleteContacts(it) }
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
        return saveContactsDetailed(contacts).allSaved
    }

    override suspend fun saveContactsDetailed(contacts: List<Contact>): ContactSaveOutcome {
        if (contacts.isEmpty()) return ContactSaveOutcome(savedCount = 0, requestedCount = 0)
        val savedCount = contactsSource.insertContactsDetailed(contacts)
        if (savedCount > 0) {
            val rebuilt = rebuildLocalCacheFromProvider()
            if (!rebuilt) {
                Logger.w(logTag, "Inserted $savedCount iOS contacts, but local cache rebuild returned false")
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
        val entities = getEntitiesByIdsChunked(updates.keys)
        if (entities.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }

        val uidToName = LinkedHashMap<String, String>()
        val beforeContacts = ArrayList<Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val newName = updates[entity.id]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            uidToName[uid] = newName
            beforeContacts.add(entity.toDomainContact())
        }
        if (uidToName.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }

        val snapshotId = recordWriteAheadBackup(
            contacts = beforeContacts,
            actionType = "WHATSAPP_NAME_SYNC",
            description = "Updated ${uidToName.size} contacts with WhatsApp names"
        )

        var committedCount = 0
        val updated = try {
            contactsSource.updateContactDisplayNames(uidToName) { count ->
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

    private suspend fun hasTrashedContacts(contacts: List<Contact>): Boolean {
        val trashed = trash()
        if (trashed.isEmpty()) return false
        val trashedIds = HashSet<Long>(trashed.size * 2)
        val trashedUids = HashSet<String>(trashed.size)
        for (card in trashed) {
            trashedIds.add(card.id)
            val uid = card.platform_uid?.takeIf { it.isNotBlank() }
            if (uid != null) {
                trashedUids.add(uid)
                trashedIds.add(IosContactsSource.stableContactId(uid))
                trashedIds.add(IosContactsSource.legacyIosContactId(uid))
            }
        }
        return contacts.any { card ->
            card.id in trashedIds ||
                (!card.platform_uid.isNullOrBlank() && card.platform_uid in trashedUids)
        }
    }

    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty() || hasTrashedContacts(contacts)) return false

        val uidToName = LinkedHashMap<String, String?>()
        val fallbackIds = ArrayList<Long>()
        for (contact in contacts) {
            val name = contact.name?.trim()?.takeIf { it.isNotEmpty() }
            val uid = contact.platform_uid
            if (!uid.isNullOrBlank()) {
                uidToName[uid] = name
            } else {
                fallbackIds.add(contact.id)
            }
        }
        if (fallbackIds.isNotEmpty()) {
            val byId = contacts.associateBy { it.id }
            val resolvedFallbackIds = HashSet<Long>()
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                if (!byId.containsKey(entity.id)) continue
                val name = byId[entity.id]?.name?.trim()?.takeIf { it.isNotEmpty() }
                uidToName[uid] = name
                resolvedFallbackIds.add(entity.id)
            }
            if (fallbackIds.any { it !in resolvedFallbackIds }) return false
        }
        if (uidToName.isEmpty()) return false
        val updated = contactsSource.restoreContactDisplayNames(uidToName)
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
        val entities = getEntitiesByIdsChunked(enrichments.map { it.contactId })
        if (entities.isEmpty()) {
            return BusinessProfileEnrichmentOutcome(
                appliedContactIds = emptySet(),
                errorMessage = "Selected contacts could not be found in local cache"
            )
        }

        val byId = enrichments.associateBy { it.contactId }
        val enrichmentsByUid = LinkedHashMap<String, ContactBusinessEnrichment>()
        val contactIdByUid = LinkedHashMap<String, Long>()
        val beforeContactsByUid = LinkedHashMap<String, Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val enrichment = byId[entity.id] ?: continue
            enrichmentsByUid[uid] = enrichment
            contactIdByUid[uid] = entity.id
            beforeContactsByUid[uid] = entity.toDomainContact()
        }
        if (enrichmentsByUid.isEmpty()) {
            return BusinessProfileEnrichmentOutcome(
                appliedContactIds = emptySet(),
                errorMessage = "Selected contacts have no writable device identifier"
            )
        }

        val sourceOutcome = contactsSource.enrichContactsWithBusinessProfilesDetailed(enrichmentsByUid)
        val appliedIds = sourceOutcome.appliedUids.mapNotNullTo(LinkedHashSet()) { contactIdByUid[it] }
        val alreadySatisfiedIds = sourceOutcome.alreadySatisfiedUids.mapNotNullTo(LinkedHashSet()) { contactIdByUid[it] }
        val missingEntityCount = enrichments.map { it.contactId }.distinct().size - enrichmentsByUid.size
        val combinedError = when {
            sourceOutcome.errorMessage != null -> sourceOutcome.errorMessage
            missingEntityCount > 0 -> "Could not enrich $missingEntityCount selected contacts"
            else -> null
        }

        if (appliedIds.isNotEmpty()) {
            val modifiedBefore = sourceOutcome.appliedUids.mapNotNull { beforeContactsByUid[it] }
            recordBackupSafely(
                contacts = modifiedBefore,
                actionType = "BUSINESS_ENRICH",
                description = "Enriched ${appliedIds.size} contacts with WhatsApp Business profiles"
            )
            rebuildLocalCacheFromProvider()
        }

        return BusinessProfileEnrichmentOutcome(
            appliedContactIds = appliedIds,
            alreadySatisfiedContactIds = alreadySatisfiedIds,
            errorMessage = combinedError
        )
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
        val entities = getEntitiesByIdsChunked(assignments.map { it.contactId }.distinct())
        if (entities.isEmpty()) {
            return BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = emptySet(),
                failed = true
            )
        }

        val entityById = entities.associateBy { it.id }
        val labelsByUid = LinkedHashMap<String, MutableSet<String>>()
        val contactIdsByUid = LinkedHashMap<String, MutableList<Long>>()
        for (assignment in assignments) {
            val uid = entityById[assignment.contactId]?.platformUid ?: continue
            labelsByUid.getOrPut(uid) { LinkedHashSet() }.add(assignment.categoryLabel)
            val idsForUid = contactIdsByUid.getOrPut(uid) { ArrayList() }
            if (assignment.contactId !in idsForUid) {
                idsForUid.add(assignment.contactId)
            }
        }
        if (labelsByUid.isEmpty()) {
            return BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = emptySet(),
                failed = true
            )
        }

        val sourceOutcome = contactsSource.assignBusinessCategoryLabelsDetailed(labelsByUid)
        val newlyAssignedKeys = LinkedHashSet<String>()
        val newlyAssignedContactIds = LinkedHashSet<Long>()
        for ((uid, labels) in sourceOutcome.newlyAssignedUidsToLabels) {
            val contactIds = contactIdsByUid[uid].orEmpty()
            for (contactId in contactIds) {
                newlyAssignedContactIds.add(contactId)
                for (label in labels) {
                    newlyAssignedKeys.add("$contactId|$label")
                }
            }
        }

        val alreadyAssignedKeys = LinkedHashSet<String>()
        for ((uid, labels) in sourceOutcome.alreadyAssignedUidsToLabels) {
            val contactIds = contactIdsByUid[uid].orEmpty()
            for (contactId in contactIds) {
                for (label in labels) {
                    alreadyAssignedKeys.add("$contactId|$label")
                }
            }
        }

        if (newlyAssignedContactIds.isNotEmpty()) {
            val backupContacts = newlyAssignedContactIds.mapNotNull { entityById[it]?.toDomainContact() }
            recordBackupSafely(
                contacts = backupContacts,
                actionType = "BUSINESS_LABELS",
                description = "Assigned ${newlyAssignedContactIds.size} business contacts to category labels"
            )
        }

        return BusinessCategoryAssignmentOutcome(
            newlyAssignedKeys = newlyAssignedKeys,
            alreadyAssignedKeys = alreadyAssignedKeys,
            newlyAssignedContactCount = newlyAssignedContactIds.size,
            failed = sourceOutcome.failed
        )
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
        val entities = getEntitiesByIdsChunked(removalsByContactId.keys)
        if (entities.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }

        val removalsByUid = LinkedHashMap<String, List<String>>()
        val beforeContacts = ArrayList<Contact>()
        for (entity in entities) {
            val uid = entity.platformUid ?: continue
            val removals = removalsByContactId[entity.id]?.takeIf { it.isNotEmpty() } ?: continue
            removalsByUid[uid] = removals
            beforeContacts.add(entity.toDomainContact())
        }
        if (removalsByUid.isEmpty()) {
            return WriteAheadMutationOutcome(succeeded = false, anyCommitted = false)
        }

        val snapshotId = recordWriteAheadBackup(
            contacts = beforeContacts,
            actionType = "PRUNE_NUMBERS",
            description = "Pruned inactive secondary numbers on ${removalsByUid.size} contacts"
        )

        var committedCount = 0
        val pruned = try {
            contactsSource.pruneSecondaryNumbers(removalsByUid) { count ->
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

        val numbersByUid = LinkedHashMap<String, List<String>>()
        val fallbackIds = ArrayList<Long>()
        for (contact in contacts) {
            val uid = contact.platform_uid
            if (!uid.isNullOrBlank()) {
                numbersByUid[uid] = contact.numbers
            } else {
                fallbackIds.add(contact.id)
            }
        }
        if (fallbackIds.isNotEmpty()) {
            val byId = contacts.associateBy { it.id }
            val resolvedFallbackIds = HashSet<Long>()
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                val nums = byId[entity.id]?.numbers ?: continue
                numbersByUid[uid] = nums
                resolvedFallbackIds.add(entity.id)
            }
            if (fallbackIds.any { it !in resolvedFallbackIds }) return false
        }
        if (numbersByUid.isEmpty()) return false
        val restored = contactsSource.restoreContactNumbers(numbersByUid)
        return if (restored) rebuildLocalCacheFromProvider() else false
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
        else emit(CleanupStatus.Success("Grouped $merged ${if (merged == 1) "match" else "matches"} in Cleaner"))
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
            recordBackupSafely(
                contacts = formatHistoryEntries(successfulEntities.map { it.id }),
                actionType = "FORMAT",
                description = "Standardized ${successfulEntities.size} ${if (successfulEntities.size == 1) "number" else "numbers"}"
            )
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
                contacts = formatHistoryEntries(updatedContacts.map { it.id }),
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

            val freshContacts = contactsSource.getContactsByUidsOrNull(uids, existingAccountInfo)
                ?: return false

            var cachedWhatsAppResults = emptyMap<String, Boolean>()
            if (whatsAppRepository != null) {
                try {
                    val snapshot = whatsAppRepository.getValidCacheSnapshot()
                    if (snapshot is CacheSnapshot.Valid) {
                        cachedWhatsAppResults = resolveAccuracyResultsFromValidSnapshot(snapshot)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.d("Logger", "Note: Could not load WhatsApp cache for refresh: ${e.message}")
                }
            }

            migrateLegacyIgnoredContactIds(contacts + freshContacts)
            val ignoredIds = loadIgnoredIdsSet()
            val refreshedIds = HashSet<Long>(freshContacts.size)
            val validatedContacts = withContext(Dispatchers.Default) {
                val resultList = ArrayList<LocalContact>(freshContacts.size)
                for (i in freshContacts.indices) {
                    val entity = applyCachedWhatsAppResult(
                        contact = processContactToEntity(
                            contact = freshContacts[i],
                            ignoredIds = ignoredIds,
                            checkProviderNormalizedDiff = false
                        ),
                        cachedWhatsAppResults = cachedWhatsAppResults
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
        if (contacts.isEmpty()) return true
        val savedCount = contactsSource.insertContactsDetailed(contacts)
        val rebuilt = if (savedCount > 0) rebuildLocalCacheFromProvider() else false
        return savedCount == contacts.size && rebuilt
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
            .map {
                if (it.platformUid in hidden) {
                    it.copy(
                        duplicateType = null,
                        matchingKey = null
                    )
                } else {
                    it
                }
            }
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
            val snapshot = whatsAppRepository.getValidCacheSnapshot()
            if (snapshot !is CacheSnapshot.Valid) {
                Logger.d("Logger", "⚠️ WhatsApp cache snapshot is not valid ($snapshot), skipping recalculation")
                return@withContext
            }

            val cachedResults = resolveAccuracyResultsFromValidSnapshot(snapshot)
            if (cachedResults.isEmpty()) {
                Logger.e("Logger", "⚠️ WhatsApp cache is empty, cannot recalculate")
                return@withContext
            }

            Logger.d("Logger", "📱 Recalculating WhatsApp flags using ${cachedResults.size} cached accuracy entries...")

            val batchSize = 500
            val totalContacts = contactDao.countTotal()
            var offset = 0
            var totalUpdatedCount = 0

            while (offset < totalContacts) {
                val batch = contactDao.getContactsBatch(batchSize, offset)
                if (batch.isEmpty()) break

                val updatedContacts = ArrayList<LocalContact>()
                for (i in batch.indices) {
                    val contact = batch[i]
                    val updated = applyCachedWhatsAppResult(contact, cachedResults)
                    if (updated.isWhatsApp != contact.isWhatsApp) {
                        updatedContacts.add(updated)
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
