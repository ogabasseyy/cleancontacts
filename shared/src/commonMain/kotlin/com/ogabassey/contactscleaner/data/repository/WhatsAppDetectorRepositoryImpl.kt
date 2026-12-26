package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.SessionStatus
import com.ogabassey.contactscleaner.data.api.WhatsAppContactsResponse
import com.ogabassey.contactscleaner.data.api.WhatsAppDetectorApi
import com.ogabassey.contactscleaner.data.db.dao.WhatsAppCacheDao
import com.ogabassey.contactscleaner.data.db.entity.WhatsAppCacheEntry
import com.ogabassey.contactscleaner.data.db.entity.WhatsAppCacheMeta
import com.ogabassey.contactscleaner.domain.repository.WhatsAppCheckProgress
import com.ogabassey.contactscleaner.domain.repository.WhatsAppDetectorRepository
import com.ogabassey.contactscleaner.domain.repository.WhatsAppSyncProgress
import com.ogabassey.contactscleaner.util.extractDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/**
 * Implementation of WhatsAppDetectorRepository using the VPS-hosted Baileys service.
 *
 * 2026 Best Practice: Repository pattern with clean API abstraction.
 * Multi-Session Support: Each user gets their own isolated WhatsApp session.
 * Local Caching: WhatsApp contacts are cached locally for instant lookups.
 */
class WhatsAppDetectorRepositoryImpl(
    private val api: WhatsAppDetectorApi,
    private val cacheDao: WhatsAppCacheDao? = null
) : WhatsAppDetectorRepository {

    private val syncMutex = Mutex()

    companion object {
        private const val CACHE_VALIDITY_HOURS = 24
        private const val CACHE_VALIDITY_MILLIS = CACHE_VALIDITY_HOURS * 60L * 60L * 1000L
        // Keep sync pages within WhatsAppDetectorApi pagination validation.
        private const val PAGE_SIZE = 1000
    }

    override suspend fun isServiceAvailable(): Boolean {
        val health = api.checkHealth()
        return health.status == "ok"
    }

    override suspend fun getSessionStatus(userId: String): SessionStatus {
        return api.getSessionStatus(userId)
    }

    override suspend fun requestPairingCode(userId: String, phoneNumber: String): String? {
        val response = api.requestPairingCode(userId, phoneNumber)
        return if (response.success) response.code else null
    }

    override suspend fun disconnect(userId: String): Boolean {
        val response = api.disconnect(userId)
        return response.success
    }

    override suspend fun checkNumbers(userId: String, numbers: List<String>): Map<String, Boolean> {
        if (numbers.isEmpty()) return emptyMap()

        val response = api.checkNumbers(userId, numbers)
        if (!response.success) return emptyMap()

        return response.results.associate { it.number to it.hasWhatsApp }
    }

    override fun checkNumbersBatch(userId: String, numbers: List<String>, batchSize: Int): Flow<WhatsAppCheckProgress> = flow {
        if (numbers.isEmpty()) {
            emit(WhatsAppCheckProgress.Complete(emptyMap(), 0))
            return@flow
        }

        // 2026 Speed Optimization: 1,000-number batches with 200ms inter-batch pacing
        // (each USync HTTP round-trip already takes ~400-600ms, keeping safe ~700ms cadence without 35s of idle sleep)
        val effectiveBatchSize = batchSize.coerceIn(10, 1000)
        val delayMs = 200L
        val allResults = mutableMapOf<String, Boolean>()
        var whatsappCount = 0

        val batches = numbers.chunked(effectiveBatchSize)
        var checkedCount = 0

        for (batch in batches) {
            val response = api.checkNumbers(userId, batch)

            if (!response.success) {
                emit(WhatsAppCheckProgress.Error(response.error ?: "Failed to check numbers"))
                return@flow
            }

            val batchMap = LinkedHashMap<String, Boolean>(response.results.size)
            for (result in response.results) {
                allResults[result.number] = result.hasWhatsApp
                batchMap[result.number] = result.hasWhatsApp
                if (result.hasWhatsApp) whatsappCount++
            }

            checkedCount += batch.size
            emit(WhatsAppCheckProgress.InProgress(
                checked = checkedCount,
                total = numbers.size,
                whatsappCount = whatsappCount,
                latestBatchResults = batchMap
            ))

            // Rate limiting between batches
            if (checkedCount < numbers.size) {
                delay(delayMs)
            }
        }

        emit(WhatsAppCheckProgress.Complete(allResults, whatsappCount))
    }.flowOn(Dispatchers.Default)

    /**
     * Get all WhatsApp contacts with business detection.
     * Privacy-compliant: No contacts are sent TO the server.
     */
    override suspend fun getContacts(userId: String): WhatsAppContactsResponse {
        return api.getContacts(userId)
    }

    override suspend fun getAllContacts(userId: String): WhatsAppContactsResponse = withContext(Dispatchers.Default) {
        var offset = 0
        var totalCount = 0
        var hasMore = true
        val allContacts = ArrayList<com.ogabassey.contactscleaner.data.api.WhatsAppContact>()
        val seenPhoneDigits = HashSet<String>()
        val seenJids = HashSet<String>()

        while (hasMore) {
            val response = api.getContacts(userId, limit = PAGE_SIZE, offset = offset)
            if (!response.success) {
                return@withContext response
            }

            if (offset == 0) {
                totalCount = response.total
            }

            for (contact in response.contacts) {
                val digits = contact.phoneNumber.extractDigits()
                val jid = contact.jid.trim()
                val isDuplicate = (digits.isNotEmpty() && digits in seenPhoneDigits) ||
                    (jid.isNotEmpty() && jid in seenJids) ||
                    (digits.isEmpty() && jid.isEmpty())
                if (!isDuplicate) {
                    if (digits.isNotEmpty()) seenPhoneDigits.add(digits)
                    if (jid.isNotEmpty()) seenJids.add(jid)
                    allContacts.add(contact)
                }
            }

            offset += PAGE_SIZE
            hasMore = response.contacts.size == PAGE_SIZE && (totalCount <= 0 || offset < totalCount)
        }

        val businessCount = allContacts.count { it.isBusiness }
        val personalCount = allContacts.size - businessCount
        WhatsAppContactsResponse(
            success = true,
            userId = userId,
            total = allContacts.size,
            businessCount = businessCount,
            personalCount = personalCount,
            contacts = allContacts
        )
    }

    // ============================================
    // WhatsApp Cache Implementation
    // ============================================

    /**
     * Sync all WhatsApp contacts to local cache.
     * Fetches contacts in pages of 1,000 until all are retrieved, serialized via [syncMutex]
     * and preserving non-expired USync accuracy verifications.
     */
    override fun syncAllContactsToCache(userId: String): Flow<WhatsAppSyncProgress> = flow {
        if (cacheDao == null) {
            emit(WhatsAppSyncProgress.Error("Cache not available"))
            return@flow
        }

        syncMutex.withLock {
            try {
                // Mark sync as in progress
                cacheDao.setSyncInProgress(true)

                // 2026 Best Practice: Don't delete early - use atomic replace at end
                var offset = 0
                var totalCount = 0
                var hasMore = true
                val freshEntriesByDigits = LinkedHashMap<String, WhatsAppCacheEntry>()

                // Fetch all contacts paginated
                while (hasMore) {
                    val response = api.getContacts(userId, limit = PAGE_SIZE, offset = offset)

                    if (!response.success) {
                        emit(WhatsAppSyncProgress.Error(response.error ?: "Failed to fetch contacts"))
                        return@withLock
                    }

                    // Update total from first response
                    if (offset == 0) {
                        totalCount = response.total
                    }

                    // Convert contacts to cache entries
                    val pageNow = Clock.System.now().toEpochMilliseconds()
                    for (i in response.contacts.indices) {
                        val contact = response.contacts[i]
                        val digits = contact.phoneNumber.extractDigits()
                        if (digits.isEmpty()) continue
                        val existingFresh = freshEntriesByDigits[digits]
                        freshEntriesByDigits[digits] = WhatsAppCacheEntry(
                            normalizedNumber = digits,
                            hasWhatsApp = true,
                            isBusiness = contact.isBusiness || (existingFresh?.isBusiness == true),
                            lastSynced = pageNow
                        )
                    }

                    val pageBusinessCount = freshEntriesByDigits.values.count { it.isBusiness }
                    val pagePersonalCount = freshEntriesByDigits.size - pageBusinessCount

                    // Emit progress
                    emit(WhatsAppSyncProgress.InProgress(
                        synced = freshEntriesByDigits.size,
                        total = totalCount,
                        businessCount = pageBusinessCount,
                        personalCount = pagePersonalCount
                    ))

                    // Check if we have more pages
                    offset += PAGE_SIZE
                    hasMore = response.contacts.size == PAGE_SIZE && (totalCount <= 0 || offset < totalCount)

                    // Small delay between pages to avoid overwhelming the server
                    if (hasMore) {
                        delay(100)
                    }
                }

                val now = Clock.System.now().toEpochMilliseconds()

                // Merge non-expired USync accuracy entries:
                // 1. Preserve fresh entries not present in Baileys /contacts.
                // 2. Preserve fresh USync deactivation entries (hasWhatsApp == false) over historical /contacts rows.
                // 3. Preserve original USync verification timestamps (usyncVerifiedAt) without letting /contacts
                //    syncs renew USync freshness beyond 24h from the actual USync check.
                for (existing in cacheDao.getAllEntries()) {
                    val digits = existing.normalizedNumber
                    if (digits.isEmpty()) continue

                    val isEntryFresh = isFreshTimestamp(existing.lastSynced, now)
                    val verifiedAt = effectiveUsyncVerifiedAt(existing)
                    val isUsyncFresh = isFreshTimestamp(verifiedAt, now)
                    val syncedFromContacts = freshEntriesByDigits[digits]

                    if (!existing.hasWhatsApp) {
                        if (isUsyncFresh) {
                            freshEntriesByDigits[digits] = existing.copy(
                                lastSynced = verifiedAt,
                                usyncVerifiedAt = verifiedAt
                            )
                        }
                    } else if (syncedFromContacts != null) {
                        if (isEntryFresh || isUsyncFresh) {
                            freshEntriesByDigits[digits] = syncedFromContacts.copy(
                                isBusiness = syncedFromContacts.isBusiness || (isEntryFresh && existing.isBusiness),
                                usyncVerifiedAt = if (isUsyncFresh) verifiedAt else 0L
                            )
                        }
                    } else if (isEntryFresh) {
                        freshEntriesByDigits[digits] = existing.copy(
                            usyncVerifiedAt = if (isUsyncFresh) verifiedAt else 0L
                        )
                    }
                }

                val allEntries = freshEntriesByDigits.values.toList()
                val businessCount = allEntries.count { it.hasWhatsApp && it.isBusiness }
                val personalCount = allEntries.count { it.hasWhatsApp && !it.isBusiness }
                val totalPositiveCount = businessCount + personalCount

                // 2026 Best Practice: Atomic replace - delete old + insert new in single transaction
                // Prevents cache loss if operation fails partway through
                val meta = WhatsAppCacheMeta(
                    key = "sync_status",
                    lastFullSync = now,
                    totalCount = totalPositiveCount,
                    businessCount = businessCount,
                    personalCount = personalCount,
                    syncInProgress = false
                )
                cacheDao.replaceAllEntries(allEntries, meta)

                emit(WhatsAppSyncProgress.Complete(
                    totalCount = totalPositiveCount,
                    businessCount = businessCount,
                    personalCount = personalCount
                ))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(WhatsAppSyncProgress.Error(e.message ?: "Sync failed"))
            } finally {
                withContext(NonCancellable) {
                    cacheDao.setSyncInProgress(false)
                }
            }
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun getCachedNumbers(): Set<String> {
        return cacheDao?.getAllNumbers()?.toSet() ?: emptySet()
    }

    private fun effectiveUsyncVerifiedAt(entry: WhatsAppCacheEntry): Long = when {
        entry.usyncVerifiedAt > 0L -> entry.usyncVerifiedAt
        !entry.hasWhatsApp && entry.lastSynced > 0L -> entry.lastSynced
        else -> 0L
    }

    private fun isFreshTimestamp(timestamp: Long, now: Long): Boolean =
        timestamp > 0L && now - timestamp < CACHE_VALIDITY_MILLIS

    override suspend fun getCachedAccuracyResults(): Map<String, Boolean> {
        val entries = cacheDao?.getAllEntries() ?: return emptyMap()
        val now = Clock.System.now().toEpochMilliseconds()
        val freshResults = LinkedHashMap<String, Boolean>(entries.size)
        for (entry in entries) {
            val freshnessTimestamp = if (entry.hasWhatsApp) {
                entry.lastSynced
            } else {
                effectiveUsyncVerifiedAt(entry)
            }
            if (isFreshTimestamp(freshnessTimestamp, now)) {
                freshResults[entry.normalizedNumber] = entry.hasWhatsApp
            }
        }
        return freshResults
    }

    override suspend fun getVerifiedAccuracyNumbers(): Set<String> {
        val entries = cacheDao?.getAllEntries() ?: return emptySet()
        val now = Clock.System.now().toEpochMilliseconds()
        val verified = LinkedHashSet<String>()
        for (entry in entries) {
            if (isFreshTimestamp(effectiveUsyncVerifiedAt(entry), now)) {
                verified.add(entry.normalizedNumber)
            }
        }
        return verified
    }

    override suspend fun getCachedBusinessNumbers(): Set<String> {
        return cacheDao?.getBusinessNumbers()?.toSet() ?: emptySet()
    }

    override suspend fun isNumberCached(normalizedNumber: String): Boolean {
        return cacheDao?.hasNumber(normalizedNumber) ?: false
    }

    override suspend fun getCacheMeta(): WhatsAppCacheMeta? {
        return cacheDao?.getMeta()
    }

    override fun getCacheMetaFlow(): Flow<WhatsAppCacheMeta?> {
        return cacheDao?.getMetaFlow() ?: flow { emit(null) }
    }

    override suspend fun isCacheValid(): Boolean {
        val meta = cacheDao?.getMeta() ?: return false
        if (meta.syncInProgress) return false

        val now = Clock.System.now().toEpochMilliseconds()
        val hoursSinceSync = (now - meta.lastFullSync) / (1000 * 60 * 60)
        return hoursSinceSync < CACHE_VALIDITY_HOURS
    }

    /**
     * 2026 Best Practice: Atomic cache snapshot retrieval.
     * Gets validity and data in single transaction to prevent race conditions.
     */
    override suspend fun getValidCacheSnapshot(): com.ogabassey.contactscleaner.domain.repository.CacheSnapshot {
        val dao = cacheDao ?: return com.ogabassey.contactscleaner.domain.repository.CacheSnapshot.Invalid

        // 2026 Fix: Use transactional method to prevent race condition
        val (meta, numbers) = dao.getMetaAndNumbersAtomic()
            ?: return com.ogabassey.contactscleaner.domain.repository.CacheSnapshot.Invalid

        // Check if sync is in progress
        if (meta.syncInProgress) {
            return com.ogabassey.contactscleaner.domain.repository.CacheSnapshot.SyncInProgress
        }

        // Check cache age
        val now = Clock.System.now().toEpochMilliseconds()
        val hoursSinceSync = (now - meta.lastFullSync) / (1000 * 60 * 60)
        if (hoursSinceSync >= CACHE_VALIDITY_HOURS) {
            return com.ogabassey.contactscleaner.domain.repository.CacheSnapshot.Invalid
        }

        // Cache is valid and data was fetched atomically
        return com.ogabassey.contactscleaner.domain.repository.CacheSnapshot.Valid(
            numbers = numbers.toSet(),
            businessCount = meta.businessCount,
            personalCount = meta.personalCount
        )
    }

    override suspend fun clearCache() {
        syncMutex.withLock {
            // 2026 Fix: Clear both cache entries AND metadata for complete reset
            cacheDao?.clearAllWithMeta()
        }
    }

    override suspend fun replaceCacheWithDetectedNumbers(numbers: Set<String>) {
        replaceCacheWithAccuracyResults(numbers.associateWith { true })
    }

    override suspend fun replaceCacheWithAccuracyResults(results: Map<String, Boolean>) = withContext(Dispatchers.Default) {
        val dao = cacheDao ?: return@withContext
        syncMutex.withLock {
            val now = Clock.System.now().toEpochMilliseconds()
            val existingEntries = dao.getAllEntries()
            val existingBusinessNumbers = dao.getBusinessNumbers().toSet()
            val normalizedResults = LinkedHashMap<String, Boolean>()
            for ((number, hasWhatsApp) in results) {
                val normalizedNumber = number.extractDigits()
                if (normalizedNumber.length in 8..15) {
                    normalizedResults[normalizedNumber] = hasWhatsApp
                }
            }

            // Retain non-expired session entries (such as unsaved WhatsApp business/personal chats)
            // whose numbers were not part of the audited local address-book phone numbers.
            val mergedByDigits = LinkedHashMap<String, WhatsAppCacheEntry>(
                existingEntries.size + normalizedResults.size
            )
            for (existing in existingEntries) {
                val digits = existing.normalizedNumber
                val freshnessTimestamp = if (existing.hasWhatsApp) {
                    existing.lastSynced
                } else {
                    effectiveUsyncVerifiedAt(existing)
                }
                if (digits.isNotEmpty() &&
                    digits !in normalizedResults &&
                    isFreshTimestamp(freshnessTimestamp, now)
                ) {
                    val verifiedAt = effectiveUsyncVerifiedAt(existing)
                    mergedByDigits[digits] = existing.copy(
                        usyncVerifiedAt = if (isFreshTimestamp(verifiedAt, now)) verifiedAt else 0L
                    )
                }
            }

            for ((number, hasWhatsApp) in normalizedResults) {
                val existing = mergedByDigits[number]
                mergedByDigits[number] = WhatsAppCacheEntry(
                    normalizedNumber = number,
                    hasWhatsApp = hasWhatsApp,
                    isBusiness = hasWhatsApp && (existing?.isBusiness == true || number in existingBusinessNumbers),
                    lastSynced = now,
                    usyncVerifiedAt = now
                )
            }

            val entries = mergedByDigits.values.toList()
            val businessCount = entries.count { it.hasWhatsApp && it.isBusiness }
            val personalCount = entries.count { it.hasWhatsApp && !it.isBusiness }
            val meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = now,
                totalCount = businessCount + personalCount,
                businessCount = businessCount,
                personalCount = personalCount,
                syncInProgress = false
            )
            dao.replaceAllEntries(entries, meta)
        }
    }

    override suspend fun mergeCacheWithAccuracyResults(results: Map<String, Boolean>) = withContext(Dispatchers.Default) {
        val dao = cacheDao ?: return@withContext
        if (results.isEmpty()) return@withContext
        syncMutex.withLock {
            val now = Clock.System.now().toEpochMilliseconds()
            val existingMeta = dao.getMeta()
            val existingBusinessNumbers = dao.getBusinessNumbers().toSet()

            val mergedByDigits = LinkedHashMap<String, WhatsAppCacheEntry>()
            for (existing in dao.getAllEntries()) {
                val freshnessTimestamp = if (existing.hasWhatsApp) {
                    existing.lastSynced
                } else {
                    effectiveUsyncVerifiedAt(existing)
                }
                if (isFreshTimestamp(freshnessTimestamp, now)) {
                    val verifiedAt = effectiveUsyncVerifiedAt(existing)
                    mergedByDigits[existing.normalizedNumber] = existing.copy(
                        usyncVerifiedAt = if (isFreshTimestamp(verifiedAt, now)) verifiedAt else 0L
                    )
                }
            }

            for ((number, hasWhatsApp) in results) {
                val normalizedNumber = number.extractDigits()
                if (normalizedNumber.length in 8..15) {
                    val existing = mergedByDigits[normalizedNumber]
                    mergedByDigits[normalizedNumber] = WhatsAppCacheEntry(
                        normalizedNumber = normalizedNumber,
                        hasWhatsApp = hasWhatsApp,
                        isBusiness = hasWhatsApp && (existing?.isBusiness == true || normalizedNumber in existingBusinessNumbers),
                        lastSynced = now,
                        usyncVerifiedAt = now
                    )
                }
            }

            val entries = mergedByDigits.values.toList()
            val businessCount = entries.count { it.hasWhatsApp && it.isBusiness }
            val personalCount = entries.count { it.hasWhatsApp && !it.isBusiness }
            val preservedLastFullSync = existingMeta?.lastFullSync
                ?.takeIf { it > 0L && now - it < CACHE_VALIDITY_MILLIS }
                ?: now
            val meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = preservedLastFullSync,
                totalCount = businessCount + personalCount,
                businessCount = businessCount,
                personalCount = personalCount,
                syncInProgress = false
            )
            dao.replaceAllEntries(entries, meta)
        }
    }
}
