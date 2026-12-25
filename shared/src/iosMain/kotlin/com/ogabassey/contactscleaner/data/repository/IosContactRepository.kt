
package com.ogabassey.contactscleaner.data.repository
import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.firstNonBlankSegment
import com.ogabassey.contactscleaner.util.splitAndFilterNotBlank


import com.ogabassey.contactscleaner.platform.Logger

import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.db.dao.ScanStats
import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import kotlinx.coroutines.sync.withLock
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.data.source.IosContactsSource
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.*
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.domain.repository.CacheSnapshot
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.russhwolf.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import com.ogabassey.contactscleaner.util.formatWithCommas


/**
 * iOS ContactRepository implementation using CNContactStore.
 *
 * 2026 KMP Best Practice: Platform-specific repository implementation.
 */
class IosContactRepository(
    private val contactDao: ContactDao,
    private val contactsSource: IosContactsSource,
    private val junkDetector: JunkDetector,
    private val duplicateDetector: DuplicateDetector,
    private val formatDetector: FormatDetector,
    private val sensitiveDetector: SensitiveDataDetector,
    private val ignoredContactDao: IgnoredContactDao,
    private val scanResultProvider: ScanResultProvider,
    private val usageRepository: UsageRepository,
    private val backupRepository: BackupRepository,
    private val whatsAppRepository: WhatsAppDetectorRepository? = null,
    private val settings: Settings? = null
) : ContactRepository {

    companion object {
        private const val KEY_DEVICE_ID = "whatsapp_device_id"
        private const val SQLITE_ID_QUERY_BATCH_SIZE = 500
        private const val TRASH_SNAPSHOT_BATCH_SIZE = 100

        /** Returns true if the number is a candidate for format normalization. */
        fun isNormalizable(number: String): Boolean {
            // ⚡ Bolt Optimization: Use primitive Char checks instead of startsWith to avoid allocations
            if (number.isBlank()) return false
            val trimmed = number.trim()
            if (trimmed.length < 7) return false
            val firstChar = trimmed[0]
            if (firstChar == '+' || firstChar == '*' || firstChar == '#') return false
            if (firstChar == '0' && trimmed.length > 1 && trimmed[1] == '0') return false
            return true
        }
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
            Logger.w("IosContactRepository", "Backup failed after successful $actionType operation: ${e.message}")
        }
    }

    private suspend fun getEntitiesByIdsChunked(ids: Collection<Long>): List<LocalContact> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getContactsByIds(it) }
    }

    /**
     * 2026 Best Practice: Extract shared contact processing logic.
     * Processes a single contact through all detectors and builds a LocalContact entity.
     * Used by both scanContacts() and refreshContacts() to eliminate code duplication.
     *
     * @param contact The contact to process
     * @param ignoredIds Set of contact IDs that should skip sensitive/junk detection
     * @param whatsAppPhoneNumbers Set of WhatsApp phone numbers for matching
     * @return LocalContact entity ready for database insertion
     */
    private fun processContactToEntity(
        contact: Contact,
        ignoredIds: Set<Long>,
        whatsAppPhoneNumbers: Set<String> = emptySet()
    ): LocalContact {
        val primaryNumber = contact.numbers.firstOrNull() ?: ""
        val isIgnored = ignoredIds.contains(contact.id)
        val regionIso = formatDetector.getDefaultRegionIso()

        // Sensitive detection
        var isSensitive = false
        var sensitiveDesc: String? = null

        if (!isIgnored) {
            // 1. Scan Name
            contact.name?.let { name ->
                sensitiveDetector.analyze(name, regionIso)?.let {
                    isSensitive = true
                    sensitiveDesc = it.description
                }
            }

            // 2. Scan All Numbers (if not already found sensitive in name)
            if (!isSensitive) {
                contact.numbers.forEach { num ->
                    if (!isSensitive) {
                        sensitiveDetector.analyze(num, regionIso)?.let {
                            isSensitive = true
                            sensitiveDesc = it.description
                        }
                    }
                }
            }
        }

        // Junk detection against raw primaryNumber so INVALID_CHAR is not masked by normalization
        val junkType = if (!isIgnored && !isSensitive) {
            junkDetector.getJunkType(contact.name, primaryNumber)
        } else null

        // Format issue detection — exit on first normalizable issue found
        var isFormatIssue = false
        var detectedNormalized = contact.normalizedNumber

        if (!isIgnored && junkType == null && !isSensitive) {
            for (number in contact.numbers) {
                if (isNormalizable(number)) {
                    formatDetector.analyze(number)?.let { issue ->
                        isFormatIssue = true
                        detectedNormalized = issue.normalizedNumber
                    }
                }
                if (isFormatIssue) break
            }
        }

        // Check if contact is on WhatsApp by comparing E.164 and raw numbers
        val isOnWhatsApp = if (whatsAppPhoneNumbers.isNotEmpty()) {
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = contact.numbers.joinToString(","),
                cachedNumbers = whatsAppPhoneNumbers,
                normalizedNumber = detectedNormalized,
                normalizer = { formatDetector.normalizeToE164(it) }
            )
        } else {
            contact.isWhatsApp
        }

        return LocalContact(
            id = contact.id,
            displayName = contact.name,
            normalizedNumber = detectedNormalized,
            rawNumbers = contact.numbers.joinToString(","),
            rawEmails = contact.emails.joinToString(","),
            isWhatsApp = isOnWhatsApp,
            isTelegram = contact.isTelegram,
            accountType = contact.accountType,
            accountName = contact.accountName,
            isJunk = junkType != null && !isSensitive,
            junkType = junkType?.name,
            duplicateType = null,
            isFormatIssue = isFormatIssue,
            detectedRegion = if (isFormatIssue && detectedNormalized != null) formatDetector.getRegionCode(detectedNormalized) else null,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDesc,
            matchingKey = detectedNormalized ?: contact.emails.firstOrNull() ?: contact.name,
            platformUid = contact.platform_uid,
            lastSynced = Clock.System.now().toEpochMilliseconds()
        )
    }

    override suspend fun scanContacts(): Flow<ScanStatus> = flow {
        emit(ScanStatus.Progress(0.05f, "Loading contacts from device..."))

        // 2026 Best Practice: Don't delete early - use atomic replace at end
        emit(ScanStatus.Progress(0.10f, "Initializing scan..."))

        // 2. Fetch all contacts from iOS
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

        // 3. Load cached WhatsApp numbers for comparison (2026 Best Practice: Use atomic cache snapshot)
        var whatsAppPhoneNumbers = emptySet<String>()
        val deviceId = settings?.getStringOrNull(KEY_DEVICE_ID)
        if (deviceId != null && whatsAppRepository != null) {
            try {
                emit(ScanStatus.Progress(0.18f, "Loading WhatsApp cache..."))

                // 2026 Best Practice: Use atomic snapshot to prevent race condition
                // between validity check and data retrieval
                when (val snapshot = whatsAppRepository.getValidCacheSnapshot()) {
                    is CacheSnapshot.Valid -> {
                        whatsAppPhoneNumbers = snapshot.numbers
                        Logger.d("Logger", "📱 Using cached WhatsApp numbers: ${snapshot.numbers.size} (business: ${snapshot.businessCount})")
                    }
                    is CacheSnapshot.SyncInProgress -> {
                        Logger.d("Logger", "⏳ WhatsApp cache sync in progress, using empty set for now")
                    }
                    is CacheSnapshot.Invalid -> {
                        // Cache not valid - check if session is connected
                        val status = whatsAppRepository.getSessionStatus(deviceId)
                        if (status.connected) {
                            // Session connected but cache empty/stale - user should trigger sync
                            Logger.e("Logger", "⚠️ WhatsApp cache empty/stale. Please sync WhatsApp contacts.")
                        }
                    }
                }
            } catch (e: CancellationException) {
                // 2026 Best Practice: Always rethrow CancellationException for proper flow cancellation
                throw e
            } catch (e: Exception) {
                Logger.e("Logger", "⚠️ Could not load WhatsApp cache: ${e.message}")
            }
        }
        emit(ScanStatus.Progress(0.20f, "Processing contacts..."))

        // 4. Get ignored contacts
        val ignoredIdsStrings = ignoredContactDao.getAllIds()
        val ignoredIds = HashSet<Long>(ignoredIdsStrings.size)
        for (i in ignoredIdsStrings.indices) {
            val parsed = ignoredIdsStrings[i].toLongOrNull()
            if (parsed != null) ignoredIds.add(parsed)
        }

        // 5. Process each contact - 2026 Best Practice: Use extracted helper for consistency
        val validatedContacts = withContext(Dispatchers.Default) {
            val resultList = ArrayList<LocalContact>(contacts.size)
            for (i in contacts.indices) {
                val entity = processContactToEntity(contacts[i], ignoredIds, whatsAppPhoneNumbers)
                val isValid = entity.id > 0 &&
                    (entity.displayName?.length ?: 0) <= 1000 && // Prevent excessively long names
                    entity.rawNumbers.length <= 10000 && // Reasonable limit for multiple numbers
                    entity.rawEmails.length <= 10000
                if (!isValid) {
                    Logger.e("Logger", "⚠️ Filtered invalid contact: id=${entity.id}")
                } else {
                    resultList.add(entity)
                }
            }
            resultList
        }

        // 5. Atomic replace: Delete old + Insert new in single transaction
        // 2026 Best Practice: Prevents data loss if operation fails
        emit(ScanStatus.Progress(0.70f, "Saving contacts to database..."))

        emit(ScanStatus.Progress(0.80f, "Analyzing duplicates..."))
        val finalContacts = withContext(Dispatchers.Default) {
            ContactDuplicateMetadataResolver.apply(validatedContacts, duplicateDetector, ignoredIds)
        }

        contactDao.replaceAllContacts(applyGroups(finalContacts))
        emit(ScanStatus.Progress(0.85f, "Contacts saved."))

        emit(ScanStatus.Progress(0.90f, "Calculating result statistics..."))

        // 7. Fetch all counts from database using consolidated query (2026 Performance Optimization)
        val stats = contactDao.getScanStats()

        // 8. Update scan result provider with all counts
        // 2026 Best Practice: Use stats.total from DB for consistency with other DB-derived counts
        val result = ScanResult(
            total = stats.total,
            rawCount = total,  // Keep raw device count for reference
            whatsAppCount = stats.whatsAppCount,
            telegramCount = stats.telegramCount,
            junkCount = stats.junkCount,
            duplicateCount = stats.duplicateCount,
            formatIssueCount = stats.formatIssueCount,
            sensitiveCount = stats.sensitiveCount,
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
            nonWhatsAppCount = stats.nonWhatsAppCount,
            crossAccountDuplicateCount = stats.crossAccountCount
        )
        scanResultProvider.scanResult = result

        emit(ScanStatus.Success(result))
    }

    override suspend fun deleteContacts(contacts: List<Contact>): Result<Unit> =
        if (deleteContactsByIds(contacts.map { it.id })) Result.success(Unit)
        else Result.failure(IllegalStateException("Could not move to Trash. Scan again."))

    private suspend fun trash() = backupRepository.getAllSnapshots().first()
        .filter { it.actionType == "TRASH" }.flatMap { it.contacts }

    override suspend fun refreshAfterTrash() = rebuildLocalCacheFromProvider()

    override suspend fun permanentlyDelete(snapshot: com.ogabassey.contactscleaner.domain.repository.Snapshot): Boolean {
        if (snapshot.actionType != "TRASH" || snapshot.contacts.isEmpty()) return false
        return contactsSource.deleteContacts(snapshot.contacts)
    }

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean = UndoUseCase.mutationLock.withLock {
        if (contactIds.isEmpty() || contactIds.distinct().size != contactIds.size) return false
        val cards = contactIds.chunked(SQLITE_ID_QUERY_BATCH_SIZE).flatMap { getContactsSnapshotByIds(it) }
        if (cards.size != contactIds.size) return false
        if (cards.mapNotNull { it.platform_uid }.distinct().size != cards.size) return false
        val live = cards.chunked(200).flatMap { batch ->
            contactsSource.getContactsByUids(batch.mapNotNull { it.platform_uid })
        }
        val selected = com.ogabassey.contactscleaner.domain.model.liveTrashCards(cards, live) ?: return false
        val existing = trash().map { it.platform_uid }.toSet()
        if (selected.any { it.platform_uid in existing }) return false
        selected.chunked(TRASH_SNAPSHOT_BATCH_SIZE).forEach { batch ->
            backupRepository.performBackup(batch, "TRASH", "Trash • ${batch.size} cards still on device")
        }
        contactIds.chunked(SQLITE_ID_QUERY_BATCH_SIZE).forEach { contactDao.deleteContacts(it) }
        val ignoredIds = ignoredContactDao.getAllIds().mapNotNull { it.toLongOrNull() }.toSet()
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
        if (success) {
            rebuildLocalCacheFromProvider()
        }
        return success
    }

    override suspend fun saveContacts(contacts: List<Contact>): Boolean {
        val success = contactsSource.restoreContacts(contacts)
        if (success) {
            rebuildLocalCacheFromProvider()
        }
        return success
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
            beforeContacts.add(entity.toContact())
        }
        if (uidToName.isEmpty()) return false

        val updated = contactsSource.updateContactDisplayNames(uidToName)
        if (updated) {
            recordBackupSafely(
                contacts = beforeContacts,
                actionType = "WHATSAPP_NAME_SYNC",
                description = "Updated ${uidToName.size} contacts with WhatsApp names"
            )
            rebuildLocalCacheFromProvider()
        }
        return updated
    }

    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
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
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                if (!byId.containsKey(entity.id)) continue
                val name = byId[entity.id]?.name?.trim()?.takeIf { it.isNotEmpty() }
                uidToName[uid] = name
            }
        }
        if (uidToName.isEmpty()) return false
        val updated = contactsSource.restoreContactDisplayNames(uidToName)
        if (updated) {
            rebuildLocalCacheFromProvider()
        }
        return updated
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
            beforeContacts.add(entity.toContact())
        }
        if (enrichmentsByUid.isEmpty()) return false

        val enriched = contactsSource.enrichContactsWithBusinessProfiles(enrichmentsByUid)
        if (enriched) {
            recordBackupSafely(
                contacts = beforeContacts,
                actionType = "BUSINESS_ENRICH",
                description = "Enriched ${enrichmentsByUid.size} contacts with WhatsApp Business profiles"
            )
            rebuildLocalCacheFromProvider()
        }
        return enriched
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
                contacts = entities.map { it.toContact() },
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
            beforeContacts.add(entity.toContact())
        }
        if (removalsByUid.isEmpty()) return false

        val pruned = contactsSource.pruneSecondaryNumbers(removalsByUid)
        if (pruned) {
            recordBackupSafely(
                contacts = beforeContacts,
                actionType = "PRUNE_NUMBERS",
                description = "Pruned inactive secondary numbers on ${removalsByUid.size} contacts"
            )
            rebuildLocalCacheFromProvider()
        }
        return pruned
    }

    override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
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
            for (entity in getEntitiesByIdsChunked(fallbackIds)) {
                val uid = entity.platformUid ?: continue
                val nums = byId[entity.id]?.numbers ?: continue
                numbersByUid[uid] = nums
            }
        }
        if (numbersByUid.isEmpty()) return false
        val restored = contactsSource.restoreContactNumbers(numbersByUid)
        if (restored) {
            rebuildLocalCacheFromProvider()
        }
        return restored
    }

    override suspend fun getDuplicateGroups(type: ContactType): List<DuplicateGroupSummary> {
        return when (type) {
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberGroups()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailGroups()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameGroups()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameGroups()
            else -> emptyList()
        }
    }

    override suspend fun getAccountGroups(): List<AccountGroupSummary> {
        return contactDao.getAccountGroups()
    }

    override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> {
        return when (type) {
            ContactType.DUP_NUMBER -> contactDao.getContactsByNumberKey(key)
            ContactType.DUP_EMAIL -> contactDao.getContactsByEmailKey(key)
            ContactType.DUP_NAME -> contactDao.getContactsByNameKey(key)
            ContactType.DUP_SIMILAR_NAME -> contactDao.getContactsBySimilarNameKey(key)
            else -> emptyList()
        }.map { it.toContact() }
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
            val progress = (index.toFloat() / groups.size.toFloat())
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
            val refreshed = refreshContacts(successfulEntities.map { it.toContact() })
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

        // Pre-fetch contact names for streaming display
        val contactNames = formatIssues.associate { it.id to (it.displayName ?: "Unknown") }

        // Track recent items for streaming log
        val recentItems = mutableListOf<String>()

        // 2026 Optimization: Process in batches of 25 for streaming progress
        // iOS CNContactStore is slower per-contact, so smaller batches give better feedback
        formatIssues.chunked(25).forEach { batch ->
            for (entity in batch) {
                val platformUid = entity.platformUid
                if (platformUid != null) {
                    val updated = contactsSource.normalizeAllNumbers(platformUid) { rawNumber ->
                        if (isNormalizable(rawNumber)) formatDetector.analyze(rawNumber)?.normalizedNumber else null
                    }
                    if (updated) {
                        updatedContacts.add(entity.toContact())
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

    override suspend fun getContactsAllSnapshot(): List<Contact> {
        return contactDao.getAllContacts().map { it.toContact() }
    }

    override suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact> {
        if (ids.isEmpty()) return emptyList()
        return getEntitiesByIdsChunked(ids).map { it.toContact() }
    }

    override suspend fun getContactsSnapshotByType(type: ContactType): List<Contact> {
        val entities = when (type) {
            ContactType.ALL -> contactDao.getAllContacts()
            ContactType.JUNK -> contactDao.getJunkContactsSnapshot()
            ContactType.DUPLICATE -> contactDao.getDuplicateContactsSnapshot()
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberContactsSnapshot()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailContactsSnapshot()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameContactsSnapshot()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameContactsSnapshot()
            ContactType.DUP_CROSS_ACCOUNT -> contactDao.getCrossAccountContactsSnapshot()
            ContactType.FORMAT_ISSUE -> contactDao.getFormatIssueContactsSnapshot()
            ContactType.SENSITIVE -> contactDao.getSensitiveContactsSnapshot()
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
            ContactType.WHATSAPP -> contactDao.getWhatsAppContactsSnapshot()
            ContactType.TELEGRAM -> contactDao.getTelegramContactsSnapshot()
            ContactType.NON_WHATSAPP -> contactDao.getNonWhatsAppContactsSnapshot()
            ContactType.ACCOUNT -> contactDao.getAllContacts()
            ContactType.JUNK_SUSPICIOUS -> emptyList()
        }

        // ⚡ Bolt Optimization: Unify mapping operation to improve readability and DRY
        return entities.map { it.toContact() }
    }

    override suspend fun refreshContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true

        return try {
            // Collect UIDs and preserve existing account metadata in one pass.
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

            // 2. Fetch fresh data from source with preserved account info
            val freshContacts = contactsSource.getContactsByUids(uids, existingAccountInfo)

            // 3. Load cached WhatsApp numbers if available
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

            // 4. Process contacts using extracted helper
            val ignoredIdsStrings = ignoredContactDao.getAllIds()
            val ignoredIds = HashSet<Long>(ignoredIdsStrings.size)
            for (i in ignoredIdsStrings.indices) {
                val parsed = ignoredIdsStrings[i].toLongOrNull()
                if (parsed != null) ignoredIds.add(parsed)
            }
            val refreshedIds = HashSet<Long>(freshContacts.size)
            val validatedContacts = withContext(Dispatchers.Default) {
                val resultList = ArrayList<LocalContact>(freshContacts.size)
                for (i in freshContacts.indices) {
                    val entity = processContactToEntity(freshContacts[i], ignoredIds, whatsAppPhoneNumbers)
                    if (entity.id > 0) {
                        refreshedIds.add(entity.id)
                    }
                    val isValid = entity.id > 0 &&
                        (entity.displayName?.length ?: 0) <= 1000 &&
                        entity.rawNumbers.length <= 10000 &&
                        entity.rawEmails.length <= 10000
                    if (isValid) {
                        resultList.add(entity)
                    }
                }
                resultList
            }

            // 4. Update DB
             // IDs that were requested but returned might be missing (deleted externally)
            // Since we use UIDs to fetch, if one is missing from `freshContacts`, it implies it's gone from device.
            // But `freshContacts` returns new objects.
            
            // Map fetched UIDs
            val fetchedUids = freshContacts.mapNotNull { it.platform_uid }.toSet()
            // Identify which of certain UIDs were NOT found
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

            // 5. Update Summary
            updateScanResultSummary()
            true
        } catch (e: CancellationException) {
            // 2026 Best Practice: Preserve coroutine cancellation semantics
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

    override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean {
        val ignored = IgnoredContact(
            id = id,
            displayName = displayName,
            reason = reason,
            timestamp = Clock.System.now().toEpochMilliseconds()
        )
        ignoredContactDao.insert(ignored)
        id.toLongOrNull()?.let { longId ->
            contactDao.clearAllIssueFlagsForIgnored(longId)
        }
        // Update scan result to reflect ignored contact
        updateScanResultSummary()
        return true
    }

    override suspend fun unignoreContact(id: String): Boolean {
        ignoredContactDao.delete(id)
        return rebuildLocalCacheFromProvider()
    }

    override fun getIgnoredContacts(): Flow<List<IgnoredContact>> {
        return ignoredContactDao.getAll()
    }

    override fun getContactsFlow(type: ContactType): Flow<List<Contact>> = flow {
        emit(getContactsSnapshotByType(type))
    }

    override fun getAccountCount(): Flow<Int> = flow {
        emit(contactDao.countAccounts())
    }

    override suspend fun updateScanResultSummary() {
        // 2026 Best Practice: Use consolidated getScanStats() query instead of 23+ separate queries
        val stats = contactDao.getScanStats()
        val rawCount = usageRepository.rawScannedCount.first()

        if (stats.total == 0) {
            scanResultProvider.scanResult = null
            return
        }

        scanResultProvider.scanResult = ScanResult(
            total = stats.total,
            rawCount = rawCount,
            whatsAppCount = stats.whatsAppCount,
            telegramCount = stats.telegramCount,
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
            crossAccountDuplicateCount = stats.crossAccountCount,
            nonWhatsAppCount = stats.nonWhatsAppCount
        )
    }

    private suspend fun performProviderMerge(contactIds: List<Long>, customName: String? = null): Boolean = UndoUseCase.mutationLock.withLock {
        if (!customName.isNullOrBlank() || contactIds.size < 2) return false
        val contacts = contactDao.getContactsByIds(contactIds)
        val uids = contacts.mapNotNull { it.platformUid }.toSet()
        if (uids.size != contactIds.size || uids.any { it.isBlank() }) return false
        val live = contactsSource.getContactsByUids(uids.toList())
        if (live.mapNotNull { it.platform_uid }.toSet() != uids) return false
        val key = contacts.first().matchingKey ?: return false
        val type = contacts.first().duplicateType ?: return false
        if (contacts.any { it.matchingKey != key || it.duplicateType != type }) return false
        if (savedGroups().contains(uids)) return false
        backupRepository.performBackup(contacts.map {
            Contact(it.id, it.displayName, emptyList(), normalizedNumber = null, platform_uid = it.platformUid)
        }, "GROUP", "Grouped ${uids.size} cards in Cleaner")
        return true
    }

    private suspend fun savedGroups(exclude: Int? = null) =
        backupRepository.getAllSnapshots().first()
            .filter { it.actionType == "GROUP" && it.id != exclude }
            .map { group -> group.contacts.mapNotNull { it.platform_uid }.toSet() }

    private suspend fun applyGroups(rows: List<LocalContact>, exclude: Int? = null): List<LocalContact> {
        val groups = rows.filter { it.duplicateType != null }
            .groupBy { it.duplicateType to it.matchingKey }.values.map { group -> group.map { it.platformUid } }
        val hidden = com.ogabassey.contactscleaner.domain.model.groupedIds(savedGroups(exclude), groups)
        val trashed = trash().mapNotNull { it.platform_uid }.toSet()
        return rows.filterNot { it.platformUid in trashed }.map { if (it.platformUid in hidden) it.copy(duplicateType = null) else it }
    }

    override suspend fun undoLink(snapshot: com.ogabassey.contactscleaner.domain.repository.Snapshot): Boolean {
        if (snapshot.actionType != "GROUP") return false
        val current = contactDao.getAllContacts()
        val ignoredIds = ignoredContactDao.getAllIds().mapNotNull { it.toLongOrNull() }.toSet()
        val resolved = ContactDuplicateMetadataResolver.apply(current, duplicateDetector, ignoredIds)
        contactDao.replaceAllContacts(applyGroups(resolved, snapshot.id))
        updateScanResultSummary()
        return true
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
     * Called after WhatsApp sync completes to update contact flags in the database.
     *
     * 2026 Best Practice: Process contacts in batches to prevent OOM on large datasets (50k+).
     */
    override suspend fun recalculateWhatsAppCounts() = withContext(Dispatchers.Default) {
        if (whatsAppRepository == null) {
            Logger.e("Logger", "⚠️ WhatsApp repository not available for recalculation")
            return@withContext
        }

        try {
            // Get cached WhatsApp numbers
            val cachedNumbers = whatsAppRepository.getCachedNumbers()
            if (cachedNumbers.isEmpty()) {
                Logger.e("Logger", "⚠️ WhatsApp cache is empty, cannot recalculate")
                return@withContext
            }

            Logger.d("Logger", "📱 Recalculating WhatsApp flags using ${cachedNumbers.size} cached numbers...")

            // 2026 Best Practice: Process in batches to prevent OOM on 50k+ contacts
            val batchSize = 500
            val totalContacts = contactDao.countTotal()
            var offset = 0
            var totalUpdatedCount = 0

            while (offset < totalContacts) {
                // Fetch batch
                val batch = contactDao.getContactsBatch(batchSize, offset)
                if (batch.isEmpty()) break

                // Process batch
                val updatedContacts = ArrayList<LocalContact>(batch.size)
                for (i in batch.indices) {
                    val contact = batch[i]
                    val isOnWhatsApp = WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                        rawNumbers = contact.rawNumbers,
                        cachedNumbers = cachedNumbers,
                        normalizedNumber = contact.normalizedNumber,
                        normalizer = { formatDetector.normalizeToE164(it) }
                    )

                    // Only update if flag changed
                    if (contact.isWhatsApp != isOnWhatsApp) {
                        updatedContacts.add(contact.copy(isWhatsApp = isOnWhatsApp))
                    }
                }

                // Update batch
                if (updatedContacts.isNotEmpty()) {
                    contactDao.insertContacts(updatedContacts)
                    totalUpdatedCount += updatedContacts.size
                }

                offset += batchSize
            }

            Logger.d("Logger", "✅ Updated WhatsApp flag for $totalUpdatedCount contacts (processed in batches of $batchSize)")

            // Refresh scan result summary
            updateScanResultSummary()
        } catch (e: CancellationException) {
            // 2026 Best Practice: Always rethrow CancellationException for cooperative cancellation
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "❌ Failed to recalculate WhatsApp counts: ${e.message}")
        }
    }

    override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String> {
        return withContext(Dispatchers.Default) {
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
        if (results.isEmpty()) return@withContext 0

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
        val updatedCount = contactDao.clearWhatsAppFlags()
        Logger.d("Logger", "📱 Cleared WhatsApp flag for $updatedCount contacts after disconnect")
        updateScanResultSummary()
    }

    // --- Cross-Account Duplicates ---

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

    override suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact> {
        return contactDao.getContactInstancesByMatchingKey(matchingKey).map { it.toContact() }
    }

    override suspend fun consolidateContactToAccount(
        matchingKey: String,
        keepAccountType: String?,
        keepAccountName: String?
    ): Boolean {
        // Public API: always refresh summary after consolidation
        return consolidateContactToAccountInternal(matchingKey, keepAccountType, keepAccountName, refreshSummary = true)
    }

    /**
     * Internal implementation with optional summary refresh.
     * 2026 Best Practice: Avoid redundant summary refreshes in batch operations.
     */
    private suspend fun consolidateContactToAccountInternal(
        matchingKey: String,
        keepAccountType: String?,
        keepAccountName: String?,
        refreshSummary: Boolean
    ): Boolean {
        val instances = contactDao.getContactInstancesByMatchingKey(matchingKey)
        if (instances.size < 2) return false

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
            emit(CleanupStatus.Error("No eligible copies to move"))
            return@flow
        }

        emit(CleanupStatus.Progress(0.75f, "Consolidating $eligibleGroupCount contacts..."))
        val moved = deleteContactsByIds(allRemovableIds.toList())
        updateScanResultSummary()

        when {
            !moved -> emit(CleanupStatus.Error("Failed to consolidate contacts. Scan again."))
            eligibleGroupCount == distinctKeys.size -> emit(CleanupStatus.Success("Moved copies of $eligibleGroupCount contacts to Trash"))
            else -> emit(CleanupStatus.Partial("Moved copies of $eligibleGroupCount of ${distinctKeys.size} contacts to Trash"))
        }
    }

    private fun getAccountDisplayLabel(accountType: String?, accountName: String? = null): String {
        return when {
            accountType == null || accountType.isEmpty() -> "iOS"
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

    private fun LocalContact.toContact(): Contact {
        return Contact(
            id = id,
            name = displayName,
            numbers = rawNumbers.splitAndFilterNotBlank(','),
            emails = rawEmails.splitAndFilterNotBlank(','),
            normalizedNumber = normalizedNumber,
            isWhatsApp = isWhatsApp,
            isTelegram = isTelegram,
            isJunk = isJunk,
            junkType = junkType?.let { runCatching { JunkType.valueOf(it) }.getOrNull() },
            duplicateType = duplicateType?.let { runCatching { DuplicateType.valueOf(it) }.getOrNull() },
            accountType = accountType,
            accountName = accountName,
            platform_uid = platformUid,
            matchingKey = matchingKey,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDescription,
            formatIssue = if (isFormatIssue && normalizedNumber != null) {
                FormatIssue(normalizedNumber, 0, detectedRegion ?: "", "")
            } else null
        )
    }

    private fun Contact.toLocal(): LocalContact {
        return LocalContact(
            id = id,
            displayName = name,
            normalizedNumber = normalizedNumber,
            rawNumbers = numbers.joinToString(","),
            rawEmails = emails.joinToString(","),
            isWhatsApp = isWhatsApp,
            isTelegram = isTelegram,
            accountType = accountType,
            accountName = accountName,
            isJunk = isJunk,
            junkType = junkType?.name,
            duplicateType = duplicateType?.name,
            isFormatIssue = formatIssue != null,
            detectedRegion = formatIssue?.regionCode,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDescription,
            matchingKey = matchingKey,
            platformUid = platform_uid,
            lastSynced = Clock.System.now().toEpochMilliseconds()
        )
    }
}
