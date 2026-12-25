package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.PairingEvent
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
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

    companion object {
        private const val CACHE_VALIDITY_HOURS = 24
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

    /**
     * Connect via WebSocket for real-time pairing events.
     * Provides instant notifications instead of polling.
     */
    override fun connectForPairing(userId: String, phoneNumber: String): Flow<PairingEvent> {
        return api.connectForPairing(userId, phoneNumber)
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
        val seenNumbers = HashSet<String>()

        while (hasMore) {
            val response = api.getContacts(userId, limit = PAGE_SIZE, offset = offset)
            if (!response.success) {
                if (allContacts.isEmpty()) {
                    return@withContext response
                } else {
                    break
                }
            }

            if (offset == 0) {
                totalCount = response.total
            }

            for (contact in response.contacts) {
                val dedupeKey = contact.phoneNumber.extractDigits().ifEmpty { contact.jid }
                if (seenNumbers.add(dedupeKey)) {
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
     * Fetches contacts in pages of 500 until all are retrieved.
     */
    override fun syncAllContactsToCache(userId: String): Flow<WhatsAppSyncProgress> = flow {
        if (cacheDao == null) {
            emit(WhatsAppSyncProgress.Error("Cache not available"))
            return@flow
        }

        try {
            // Mark sync as in progress
            cacheDao.setSyncInProgress(true)

            // 2026 Best Practice: Don't delete early - use atomic replace at end
            var offset = 0
            var totalCount = 0
            var businessCount = 0
            var personalCount = 0
            var hasMore = true
            val allEntries = mutableListOf<WhatsAppCacheEntry>()

            // Fetch all contacts paginated
            while (hasMore) {
                val response = api.getContacts(userId, limit = PAGE_SIZE, offset = offset)

                if (!response.success) {
                    emit(WhatsAppSyncProgress.Error(response.error ?: "Failed to fetch contacts"))
                    cacheDao.setSyncInProgress(false)
                    return@flow
                }

                // Update total from first response
                if (offset == 0) {
                    totalCount = response.total
                }

                // Convert contacts to cache entries
                val now = Clock.System.now().toEpochMilliseconds()
                for (i in response.contacts.indices) {
                    val contact = response.contacts[i]
                    allEntries.add(
                        WhatsAppCacheEntry(
                            normalizedNumber = contact.phoneNumber.extractDigits(),
                            isBusiness = contact.isBusiness,
                            lastSynced = now
                        )
                    )
                    if (contact.isBusiness) businessCount++ else personalCount++
                }

                // Emit progress
                emit(WhatsAppSyncProgress.InProgress(
                    synced = allEntries.size,
                    total = totalCount,
                    businessCount = businessCount,
                    personalCount = personalCount
                ))

                // Check if we have more pages
                offset += PAGE_SIZE
                hasMore = response.contacts.size == PAGE_SIZE && offset < totalCount

                // Small delay between pages to avoid overwhelming the server
                if (hasMore) {
                    delay(100)
                }
            }

            // 2026 Best Practice: Atomic replace - delete old + insert new in single transaction
            // Prevents cache loss if operation fails partway through
            val meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = Clock.System.now().toEpochMilliseconds(),
                totalCount = allEntries.size,
                businessCount = businessCount,
                personalCount = personalCount,
                syncInProgress = false
            )
            cacheDao.replaceAllEntries(allEntries, meta)

            emit(WhatsAppSyncProgress.Complete(
                totalCount = allEntries.size,
                businessCount = businessCount,
                personalCount = personalCount
            ))
        } catch (e: CancellationException) {
            // 2026 Best Practice: Always re-throw CancellationException
            cacheDao.setSyncInProgress(false)
            throw e
        } catch (e: Exception) {
            cacheDao.setSyncInProgress(false)
            emit(WhatsAppSyncProgress.Error(e.message ?: "Sync failed"))
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun getCachedNumbers(): Set<String> {
        return cacheDao?.getAllNumbers()?.toSet() ?: emptySet()
    }

    override suspend fun getCachedAccuracyResults(): Map<String, Boolean> {
        return cacheDao?.getAllEntries()?.associate { it.normalizedNumber to it.hasWhatsApp } ?: emptyMap()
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
        // 2026 Fix: Clear both cache entries AND metadata for complete reset
        cacheDao?.clearAllWithMeta()
    }

    override suspend fun replaceCacheWithDetectedNumbers(numbers: Set<String>) {
        replaceCacheWithAccuracyResults(numbers.associateWith { true })
    }

    override suspend fun replaceCacheWithAccuracyResults(results: Map<String, Boolean>) = withContext(Dispatchers.Default) {
        val dao = cacheDao ?: return@withContext
        val now = Clock.System.now().toEpochMilliseconds()
        val existingBusinessNumbers = dao.getBusinessNumbers().toSet()
        val normalizedResults = LinkedHashMap<String, Boolean>()
        for ((number, hasWhatsApp) in results) {
            val normalizedNumber = number.extractDigits()
            if (normalizedNumber.length in 8..15) {
                normalizedResults[normalizedNumber] = hasWhatsApp
            }
        }
        val entries = normalizedResults.map { (number, hasWhatsApp) ->
            WhatsAppCacheEntry(
                normalizedNumber = number,
                hasWhatsApp = hasWhatsApp,
                isBusiness = hasWhatsApp && number in existingBusinessNumbers,
                lastSynced = now
            )
        }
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

    override suspend fun mergeCacheWithAccuracyResults(results: Map<String, Boolean>) = withContext(Dispatchers.Default) {
        val dao = cacheDao ?: return@withContext
        if (results.isEmpty()) return@withContext
        val now = Clock.System.now().toEpochMilliseconds()

        val mergedByDigits = LinkedHashMap<String, WhatsAppCacheEntry>()
        for (existing in dao.getAllEntries()) {
            mergedByDigits[existing.normalizedNumber] = existing
        }

        for ((number, hasWhatsApp) in results) {
            val normalizedNumber = number.extractDigits()
            if (normalizedNumber.length in 8..15) {
                val existing = mergedByDigits[normalizedNumber]
                mergedByDigits[normalizedNumber] = WhatsAppCacheEntry(
                    normalizedNumber = normalizedNumber,
                    hasWhatsApp = hasWhatsApp,
                    isBusiness = hasWhatsApp && (existing?.isBusiness == true),
                    lastSynced = now
                )
            }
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
