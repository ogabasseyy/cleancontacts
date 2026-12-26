package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.BusinessProfile
import com.ogabassey.contactscleaner.data.api.SessionStatus
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.api.WhatsAppContactsResponse
import com.ogabassey.contactscleaner.data.api.WhatsAppDetectorApi
import com.ogabassey.contactscleaner.data.db.dao.WhatsAppCacheDao
import com.ogabassey.contactscleaner.data.db.entity.WhatsAppCacheEntry
import com.ogabassey.contactscleaner.data.db.entity.WhatsAppCacheMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock

class WhatsAppDetectorRepositoryImplTest {
    @Test
    fun replaceCacheWithAccuracyResultsStoresPositiveAndNegativeResults() = runBlocking {
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                WhatsAppCacheEntry(
                    normalizedNumber = "2348011111111",
                    hasWhatsApp = true,
                    isBusiness = true,
                    lastSynced = 1L
                )
            )
        )
        val repository = WhatsAppDetectorRepositoryImpl(
            api = WhatsAppDetectorApi(baseUrl = "https://api.example.test", apiKey = "test"),
            cacheDao = dao
        )

        repository.replaceCacheWithAccuracyResults(
            mapOf(
                "+234 801 111 1111" to true,
                "+234 802 222 2222" to false,
                "+234 803 333 3333" to true
            )
        )

        assertEquals(
            mapOf(
                "2348011111111" to true,
                "2348022222222" to false,
                "2348033333333" to true
            ),
            dao.entries.associate { it.normalizedNumber to it.hasWhatsApp }
        )
        assertEquals(setOf("2348011111111", "2348033333333"), dao.getAllNumbers().toSet())
        assertEquals(setOf("2348011111111"), dao.getBusinessNumbers().toSet())
        assertEquals(
            WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = dao.meta.lastFullSync,
                totalCount = 2,
                businessCount = 1,
                personalCount = 1,
                syncInProgress = false
            ),
            dao.meta
        )
    }

    @Test
    fun getAllContactsFailsClosedOnMidStreamPageFailureAndDeduplicatesByPhoneAndJid() = runBlocking {
        val page1 = (1..1000).map { idx ->
            WhatsAppContact(
                jid = "234800000${idx.toString().padStart(4, '0')}@s.whatsapp.net",
                phoneNumber = "+234800000${idx.toString().padStart(4, '0')}",
                pushName = "User $idx"
            )
        }
        val failingSecondPageApi = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                return if (offset == 0) {
                    WhatsAppContactsResponse(success = true, total = 1500, contacts = page1)
                } else {
                    WhatsAppContactsResponse(success = false, error = "Upstream timeout")
                }
            }
        }
        val failingRepo = WhatsAppDetectorRepositoryImpl(api = failingSecondPageApi)
        val failedResponse = failingRepo.getAllContacts("user_1")
        assertFalse(failedResponse.success)
        assertEquals("Upstream timeout", failedResponse.error)

        val dedupeApi = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                return WhatsAppContactsResponse(
                    success = true,
                    total = 4,
                    contacts = listOf(
                        WhatsAppContact(jid = "2348011111111@s.whatsapp.net", phoneNumber = "+234 801 111 1111", pushName = "Ada"),
                        // Same phone digits with @lid JID -> deduplicated
                        WhatsAppContact(jid = "998877@lid", phoneNumber = "+2348011111111", pushName = "Ada LID"),
                        // LID-only contact + duplicate JID -> kept once
                        WhatsAppContact(jid = "554433@lid", phoneNumber = "", pushName = "LID User"),
                        WhatsAppContact(jid = "554433@lid", phoneNumber = "", pushName = "LID User Duplicate")
                    )
                )
            }
        }
        val dedupeRepo = WhatsAppDetectorRepositoryImpl(api = dedupeApi)
        val okResponse = dedupeRepo.getAllContacts("user_1")
        assertTrue(okResponse.success)
        assertEquals(2, okResponse.contacts.size)
    }

    @Test
    fun syncAllContactsToCachePreservesFreshUsyncEntriesAndResetsInProgressOnCancellation() = runBlocking {
        val now = Clock.System.now().toEpochMilliseconds()
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                WhatsAppCacheEntry(
                    normalizedNumber = "2348022222222",
                    hasWhatsApp = true,
                    isBusiness = false,
                    lastSynced = now - 60_000L
                ),
                WhatsAppCacheEntry(
                    normalizedNumber = "2348033333333",
                    hasWhatsApp = false,
                    isBusiness = false,
                    lastSynced = now - 60_000L
                ),
                WhatsAppCacheEntry(
                    normalizedNumber = "2348044444444",
                    hasWhatsApp = true,
                    isBusiness = false,
                    lastSynced = now - (26L * 60L * 60L * 1000L) // Expired (>24h)
                )
            )
        )
        val okApi = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                return WhatsAppContactsResponse(
                    success = true,
                    total = 1,
                    contacts = listOf(
                        WhatsAppContact(
                            jid = "2348011111111@s.whatsapp.net",
                            phoneNumber = "+2348011111111",
                            isBusiness = true
                        )
                    )
                )
            }
        }
        val repository = WhatsAppDetectorRepositoryImpl(api = okApi, cacheDao = dao)
        repository.syncAllContactsToCache("user_1").collect()

        assertEquals(
            mapOf(
                "2348011111111" to true,
                "2348022222222" to true,
                "2348033333333" to false
            ),
            repository.getCachedAccuracyResults()
        )
        assertFalse(dao.meta.syncInProgress)

        val cancellingApi = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                throw CancellationException("Cancelled mid-sync")
            }
        }
        val cancellingRepo = WhatsAppDetectorRepositoryImpl(api = cancellingApi, cacheDao = dao)
        assertFailsWith<CancellationException> {
            cancellingRepo.syncAllContactsToCache("user_1").collect()
        }
        assertFalse(dao.meta.syncInProgress)
    }

    @Test
    fun mergeCacheWithAccuracyResultsPreservesExistingLastFullSyncAndFiltersExpiredEntries() = runBlocking {
        val now = Clock.System.now().toEpochMilliseconds()
        val originalFullSync = now - 3_600_000L
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                WhatsAppCacheEntry(
                    normalizedNumber = "2348011111111",
                    hasWhatsApp = true,
                    isBusiness = true,
                    lastSynced = originalFullSync
                ),
                WhatsAppCacheEntry(
                    normalizedNumber = "2348099999999",
                    hasWhatsApp = true,
                    isBusiness = false,
                    lastSynced = now - (30L * 60L * 60L * 1000L)
                )
            ),
            meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = originalFullSync,
                totalCount = 2,
                businessCount = 1,
                personalCount = 1,
                syncInProgress = false
            )
        )
        val repository = WhatsAppDetectorRepositoryImpl(
            api = WhatsAppDetectorApi(baseUrl = "https://api.example.test", apiKey = "test"),
            cacheDao = dao
        )

        repository.mergeCacheWithAccuracyResults(
            mapOf("+234 802 222 2222" to false)
        )

        assertEquals(originalFullSync, dao.meta.lastFullSync)
        assertEquals(
            mapOf(
                "2348011111111" to true,
                "2348022222222" to false
            ),
            repository.getCachedAccuracyResults()
        )
    }

    @Test
    fun mergeCacheWithAccuracyResultsRenewsExpiredLastFullSync() = runBlocking {
        val now = Clock.System.now().toEpochMilliseconds()
        val expiredFullSync = now - (25L * 60L * 60L * 1000L)
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                WhatsAppCacheEntry(
                    normalizedNumber = "2348011111111",
                    hasWhatsApp = true,
                    isBusiness = true,
                    lastSynced = expiredFullSync
                )
            ),
            meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = expiredFullSync,
                totalCount = 1,
                businessCount = 1,
                personalCount = 0,
                syncInProgress = false
            )
        )
        val repository = WhatsAppDetectorRepositoryImpl(
            api = WhatsAppDetectorApi(baseUrl = "https://api.example.test", apiKey = "test"),
            cacheDao = dao
        )

        assertFalse(repository.isCacheValid())
        repository.mergeCacheWithAccuracyResults(
            mapOf("+234 802 222 2222" to true)
        )

        assertTrue(dao.meta.lastFullSync >= now)
        assertTrue(repository.isCacheValid())
        assertEquals(mapOf("2348022222222" to true), repository.getCachedAccuracyResults())
    }

    @Test
    fun syncAllContactsToCachePreservesFreshNegativeUsyncDeactivationOverHistoricalChat() = runBlocking {
        val now = Clock.System.now().toEpochMilliseconds()
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                // Fresh USync verification confirmed this number deactivated WhatsApp
                WhatsAppCacheEntry(
                    normalizedNumber = "2348055555555",
                    hasWhatsApp = false,
                    isBusiness = false,
                    lastSynced = now - 60_000L
                )
            )
        )
        // Baileys /contacts still lists an old historical chat JID for 2348055555555
        val apiWithStaleHistoricalChat = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                return WhatsAppContactsResponse(
                    success = true,
                    total = 2,
                    contacts = listOf(
                        WhatsAppContact(
                            jid = "2348055555555@s.whatsapp.net",
                            phoneNumber = "+2348055555555",
                            isBusiness = false
                        ),
                        WhatsAppContact(
                            jid = "2348066666666@s.whatsapp.net",
                            phoneNumber = "+2348066666666",
                            isBusiness = true
                        )
                    )
                )
            }
        }
        val repository = WhatsAppDetectorRepositoryImpl(api = apiWithStaleHistoricalChat, cacheDao = dao)
        repository.syncAllContactsToCache("user_1").collect()

        assertEquals(
            mapOf(
                "2348055555555" to false,
                "2348066666666" to true
            ),
            repository.getCachedAccuracyResults()
        )
        assertEquals(setOf("2348066666666"), dao.getAllNumbers().toSet())
        assertEquals(1, dao.meta.totalCount)
        assertEquals(1, dao.meta.businessCount)
        assertEquals(0, dao.meta.personalCount)
    }

    @Test
    fun replaceCacheWithAccuracyResultsPreservesFreshUnsavedSessionContactsAndCounts() = runBlocking {
        val now = Clock.System.now().toEpochMilliseconds()
        val dao = FakeWhatsAppCacheDao(
            entries = listOf(
                // Unsaved WhatsApp Business chat (not in device address book)
                WhatsAppCacheEntry(
                    normalizedNumber = "2348091111111",
                    hasWhatsApp = true,
                    isBusiness = true,
                    lastSynced = now - 60_000L
                ),
                // Unsaved WhatsApp Personal chat (not in device address book)
                WhatsAppCacheEntry(
                    normalizedNumber = "2348092222222",
                    hasWhatsApp = true,
                    isBusiness = false,
                    lastSynced = now - 60_000L
                ),
                // Saved contact that will be audited via USync below
                WhatsAppCacheEntry(
                    normalizedNumber = "2348011111111",
                    hasWhatsApp = true,
                    isBusiness = true,
                    lastSynced = now - 60_000L
                ),
                // Expired unsaved entry (>24h) -> should be evicted
                WhatsAppCacheEntry(
                    normalizedNumber = "2348099999999",
                    hasWhatsApp = true,
                    isBusiness = false,
                    lastSynced = now - (30L * 60L * 60L * 1000L)
                )
            ),
            meta = WhatsAppCacheMeta(
                key = "sync_status",
                lastFullSync = now - 60_000L,
                totalCount = 4,
                businessCount = 2,
                personalCount = 2,
                syncInProgress = false
            )
        )
        val repository = WhatsAppDetectorRepositoryImpl(
            api = WhatsAppDetectorApi(baseUrl = "https://api.example.test", apiKey = "test"),
            cacheDao = dao
        )

        // FULL_AUDIT only checks device address-book numbers
        repository.replaceCacheWithAccuracyResults(
            mapOf(
                "+234 801 111 1111" to true,
                "+234 802 222 2222" to false
            )
        )

        assertEquals(
            mapOf(
                "2348091111111" to true,
                "2348092222222" to true,
                "2348011111111" to true,
                "2348022222222" to false
            ),
            repository.getCachedAccuracyResults()
        )
        assertEquals(2, dao.meta.businessCount)
        assertEquals(1, dao.meta.personalCount)
        assertEquals(3, dao.meta.totalCount)
    }

    @Test
    fun apiResponseToStringRedactsErrorAndWebsite() {
        val status = SessionStatus(connected = false, error = "token-secret-failure", isTransportError = true)
        val contactsResp = WhatsAppContactsResponse(success = false, error = "internal-host-detail")
        val profile = BusinessProfile(category = "Retail", website = listOf("https://secret-merchant.example"))

        assertFalse(status.toString().contains("token-secret-failure"))
        assertTrue(status.isTransportError)
        assertFalse(contactsResp.toString().contains("internal-host-detail"))
        assertFalse(profile.toString().contains("secret-merchant.example"))
    }

    @Test
    fun getVerifiedAccuracyNumbersExcludesHistoricalContactsSyncAndPreservesUsyncVerifiedProvenance() = runBlocking {
        val dao = FakeWhatsAppCacheDao()
        val api = object : WhatsAppDetectorApi("https://api.example.test", "test") {
            override suspend fun getContacts(userId: String, limit: Int, offset: Int): WhatsAppContactsResponse {
                return WhatsAppContactsResponse(
                    success = true,
                    total = 2,
                    contacts = listOf(
                        WhatsAppContact(
                            jid = "2348011111111@s.whatsapp.net",
                            phoneNumber = "+2348011111111",
                            isBusiness = true
                        ),
                        WhatsAppContact(
                            jid = "2348022222222@s.whatsapp.net",
                            phoneNumber = "+2348022222222",
                            isBusiness = false
                        )
                    )
                )
            }
        }
        val repository = WhatsAppDetectorRepositoryImpl(api = api, cacheDao = dao)

        // 1. After /contacts sync only: numbers are cached for matching, NOT marked USync-verified
        repository.syncAllContactsToCache("user_1").collect()
        assertEquals(setOf("2348011111111", "2348022222222"), repository.getCachedAccuracyResults().keys)
        assertEquals(emptySet(), repository.getVerifiedAccuracyNumbers())

        // 2. USync check verifies 2348011111111 active and 2348022222222 deactivated
        repository.mergeCacheWithAccuracyResults(
            mapOf(
                "+234 801 111 1111" to true,
                "+234 802 222 2222" to false
            )
        )
        assertEquals(setOf("2348011111111", "2348022222222"), repository.getVerifiedAccuracyNumbers())

        // 3. Subsequent /contacts sync preserves USync verification provenance AND original usyncVerifiedAt timestamp
        val verifiedTimestampsBeforeResync = dao.getAllEntries().associate { it.normalizedNumber to it.usyncVerifiedAt }
        assertTrue((verifiedTimestampsBeforeResync["2348011111111"] ?: 0L) > 0L)
        assertTrue((verifiedTimestampsBeforeResync["2348022222222"] ?: 0L) > 0L)

        // Simulate aging the USync verification to 23 hours ago while running a fresh /contacts sync now
        val twentyThreeHoursAgo = Clock.System.now().toEpochMilliseconds() - (23L * 60L * 60L * 1000L)
        dao.insertAll(
            dao.getAllEntries().map { entry ->
                entry.copy(lastSynced = twentyThreeHoursAgo, usyncVerifiedAt = twentyThreeHoursAgo)
            }
        )

        repository.syncAllContactsToCache("user_1").collect()
        val afterResyncByDigits = dao.getAllEntries().associateBy { it.normalizedNumber }
        // /contacts refreshed lastSynced on the positive entry, but did NOT renew usyncVerifiedAt!
        assertTrue((afterResyncByDigits.getValue("2348011111111").lastSynced) > twentyThreeHoursAgo)
        assertEquals(twentyThreeHoursAgo, afterResyncByDigits.getValue("2348011111111").usyncVerifiedAt)
        assertEquals(twentyThreeHoursAgo, afterResyncByDigits.getValue("2348022222222").usyncVerifiedAt)

        // 4. Once USync timestamp exceeds 24h, /contacts sync resets usyncVerifiedAt to 0L so Fast Verify re-audits it,
        // while keeping the freshly synced /contacts entry in getCachedAccuracyResults()!
        val twentyFiveHoursAgo = Clock.System.now().toEpochMilliseconds() - (25L * 60L * 60L * 1000L)
        dao.insertAll(
            dao.getAllEntries().map { entry ->
                entry.copy(usyncVerifiedAt = twentyFiveHoursAgo)
            }
        )
        repository.syncAllContactsToCache("user_1").collect()
        assertEquals(emptySet(), repository.getVerifiedAccuracyNumbers())
        assertEquals(
            mapOf(
                "2348011111111" to true,
                "2348022222222" to true
            ),
            repository.getCachedAccuracyResults()
        )
    }

    private class FakeWhatsAppCacheDao(
        entries: List<WhatsAppCacheEntry> = emptyList(),
        var meta: WhatsAppCacheMeta = WhatsAppCacheMeta()
    ) : WhatsAppCacheDao {
        var entries = entries.toMutableList()

        override suspend fun insertAll(entries: List<WhatsAppCacheEntry>) {
            this.entries = entries.toMutableList()
        }

        override suspend fun getAllEntries(): List<WhatsAppCacheEntry> = entries

        override suspend fun getAllNumbers(): List<String> {
            return entries.filter { it.hasWhatsApp }.map { it.normalizedNumber }
        }

        override suspend fun getBusinessNumbers(): List<String> {
            return entries.filter { it.hasWhatsApp && it.isBusiness }.map { it.normalizedNumber }
        }

        override suspend fun hasNumber(number: String): Boolean {
            return entries.any { it.normalizedNumber == number && it.hasWhatsApp }
        }

        override suspend fun getCount(): Int = entries.size

        override suspend fun getBusinessCount(): Int = entries.count { it.hasWhatsApp && it.isBusiness }

        override suspend fun deleteAll() {
            entries.clear()
        }

        override suspend fun deleteAllMeta() {
            meta = WhatsAppCacheMeta()
        }

        override suspend fun updateMeta(meta: WhatsAppCacheMeta) {
            this.meta = meta
        }

        override suspend fun getMeta(): WhatsAppCacheMeta? = meta

        override fun getMetaFlow(): Flow<WhatsAppCacheMeta?> = flowOf(meta)

        override suspend fun setSyncInProgress(inProgress: Boolean) {
            meta = meta.copy(syncInProgress = inProgress)
        }

        override suspend fun getLastSyncTime(): Long? = meta.lastFullSync
    }
}
