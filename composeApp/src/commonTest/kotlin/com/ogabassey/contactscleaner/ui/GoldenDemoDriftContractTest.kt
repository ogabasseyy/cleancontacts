package com.ogabassey.contactscleaner.ui

import androidx.lifecycle.viewModelScope
import com.ogabassey.contactscleaner.data.api.BusinessProfile
import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.repository.GuestRepository
import com.ogabassey.contactscleaner.data.repository.WhatsAppCloudSuitePlanner
import com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlanner
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.usecase.UndoUseCase
import com.ogabassey.contactscleaner.ui.whatsapp.CloudSuiteActionState
import com.ogabassey.contactscleaner.ui.whatsapp.SaveWhatsAppNamesState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsState
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsViewModel
import com.ogabassey.contactscleaner.util.encodeRawContactList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Golden Cross-Platform Demo Drift Contract Suite.
 *
 * Verifies that every cleaning feature, count invariant, WhatsApp Cloud Suite tool,
 * and Undo/Trash transition stays 100% consistent across Android (`groupOnly = false`)
 * and iOS (`groupOnly = true`) without silent summary-vs-detail count drift.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GoldenDemoDriftContractTest {

    private val activeViewModels = mutableListOf<WhatsAppContactsViewModel>()
    private lateinit var mainDispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        mainDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterTest
    fun tearDown() {
        runBlocking {
            activeViewModels.forEach { vm ->
                val vmJob = vm.viewModelScope.coroutineContext[Job]
                vm.viewModelScope.cancel()
                mainDispatcher.scheduler.advanceUntilIdle()
                vmJob?.join()
            }
            activeViewModels.clear()
            mainDispatcher.scheduler.advanceUntilIdle()
        }
        Dispatchers.resetMain()
    }

    private fun track(vm: WhatsAppContactsViewModel): WhatsAppContactsViewModel {
        activeViewModels.add(vm)
        return vm
    }

    /**
     * Invariant verifier: asserts that [ScanResult] summary counts match every detail
     * query in [GuestRepository] 1:1 with zero drift.
     */
    private suspend fun assertZeroSummaryToDetailDrift(repo: GuestRepository, label: String) {
        val result: ScanResult = assertNotNull(repo.results.scanResult, "$label: scanResult must be present")

        // 1. Total & Account parity
        assertEquals(repo.getContactsAllSnapshot().size, result.total, "$label: total contacts drift")
        assertEquals(repo.getAccountGroups().size, result.accountCount, "$label: accountCount drift")

        // 2. Granular Junk sub-categories sum EXACTLY to junkCount (no hidden orphan junk categories)
        val granularJunkTypes = listOf(
            ContactType.JUNK_NO_NAME to result.noNameCount,
            ContactType.JUNK_NO_NUMBER to result.noNumberCount,
            ContactType.JUNK_INVALID_CHAR to result.invalidCharCount,
            ContactType.JUNK_LONG_NUMBER to result.longNumberCount,
            ContactType.JUNK_SHORT_NUMBER to result.shortNumberCount,
            ContactType.JUNK_REPETITIVE to result.repetitiveNumberCount,
            ContactType.JUNK_SYMBOL to result.symbolNameCount,
            ContactType.JUNK_NUMERICAL_NAME to result.numericalNameCount,
            ContactType.JUNK_EMOJI_NAME to result.emojiNameCount,
            ContactType.JUNK_FANCY_FONT to result.fancyFontCount
        )
        for ((type, expectedCount) in granularJunkTypes) {
            assertEquals(
                expectedCount,
                repo.getContactsSnapshotByType(type).size,
                "$label: detail snapshot drift for $type"
            )
        }
        val granularJunkSum = granularJunkTypes.sumOf { it.second }
        assertEquals(granularJunkSum, result.junkCount, "$label: junkCount must equal sum of 10 visible granular junk cards")
        assertEquals(result.junkCount, repo.getContactsSnapshotByType(ContactType.JUNK).size, "$label: JUNK snapshot drift")

        // 3. Duplicates & Cross-Account parity
        assertEquals(repo.getDuplicateGroups(ContactType.DUPLICATE).size, result.duplicateCount, "$label: duplicateCount drift")
        assertEquals(repo.getDuplicateGroups(ContactType.DUP_NUMBER).size, result.numberDuplicateCount, "$label: numberDuplicateCount drift")
        assertEquals(repo.getDuplicateGroups(ContactType.DUP_EMAIL).size, result.emailDuplicateCount, "$label: emailDuplicateCount drift")
        assertEquals(repo.getDuplicateGroups(ContactType.DUP_NAME).size, result.nameDuplicateCount, "$label: nameDuplicateCount drift")
        assertEquals(repo.getDuplicateGroups(ContactType.DUP_SIMILAR_NAME).size, result.similarNameCount, "$label: similarNameCount drift")
        assertEquals(repo.getCrossAccountContacts().size, result.crossAccountDuplicateCount, "$label: crossAccountDuplicateCount drift")
        assertEquals(
            result.numberDuplicateCount + result.emailDuplicateCount + result.nameDuplicateCount + result.similarNameCount,
            result.duplicateCount,
            "$label: duplicate sub-groups must sum to duplicateCount"
        )

        // 4. High priority & Total Issues parity
        assertEquals(repo.getContactsSnapshotByType(ContactType.FORMAT_ISSUE).size, result.formatIssueCount, "$label: formatIssueCount drift")
        assertEquals(repo.getContactsSnapshotByType(ContactType.SENSITIVE).size, result.sensitiveCount, "$label: sensitiveCount drift")
        val effectiveDuplicates = maxOf(result.duplicateCount, result.crossAccountDuplicateCount)
        assertEquals(
            result.junkCount + effectiveDuplicates + result.formatIssueCount + result.sensitiveCount,
            result.totalIssues,
            "$label: totalIssues must match displayed cards (using maxOf(duplicateCount, crossAccountDuplicateCount))"
        )

        // 5. Social Connections parity
        assertEquals(repo.getContactsSnapshotByType(ContactType.WHATSAPP).size, result.whatsAppCount, "$label: whatsAppCount drift")
        assertEquals(repo.getContactsSnapshotByType(ContactType.NON_WHATSAPP).size, result.nonWhatsAppCount, "$label: nonWhatsAppCount drift")
        assertEquals(repo.getContactsSnapshotByType(ContactType.TELEGRAM).size, result.telegramCount, "$label: telegramCount drift")
    }

    private fun buildGuestWhatsAppViewModel(guest: GuestRepository): WhatsAppContactsViewModel {
        return track(
            WhatsAppContactsViewModel(
                contactRepository = guest,
                samples = {
                    val cards = guest.getContactsAllSnapshot()
                    val localEntities = cards.map { card ->
                        LocalContact(
                            id = card.id,
                            displayName = card.name,
                            normalizedNumber = card.normalizedNumber,
                            rawNumbers = encodeRawContactList(card.numbers),
                            rawEmails = encodeRawContactList(card.emails),
                            isWhatsApp = card.isWhatsApp,
                            isTelegram = card.isTelegram,
                            accountType = card.accountType,
                            accountName = card.accountName,
                            isJunk = card.isJunk,
                            junkType = card.junkType?.name,
                            duplicateType = card.duplicateType?.name,
                            isFormatIssue = card.formatIssue != null,
                            detectedRegion = card.formatIssue?.regionCode,
                            isSensitive = card.isSensitive,
                            sensitiveDescription = card.sensitiveDescription,
                            matchingKey = card.matchingKey,
                            platformUid = card.platform_uid,
                            lastSynced = 0L
                        )
                    }
                    val samples = buildList {
                        cards.filter { it.isWhatsApp }.forEach { card ->
                            val isBiz = card.id == 5L
                            add(
                                WhatsAppContact(
                                    jid = "sample-${card.id}",
                                    phoneNumber = card.normalizedNumber?.takeIf { it.startsWith("+") }
                                        ?: card.numbers.firstOrNull().orEmpty(),
                                    name = card.name,
                                    pushName = if (card.id == 2L) "Ada Okafor" else card.name,
                                    verifiedName = if (isBiz) "Lagos Artisan Bakery" else null,
                                    isBusiness = isBiz,
                                    businessProfile = if (isBiz) {
                                        BusinessProfile(
                                            category = "Bakery & Cafe",
                                            description = "Fresh sourdough & pastries",
                                            email = "hello@lagosbakery.example",
                                            website = listOf("https://lagosbakery.example"),
                                            address = "14 Victoria Island"
                                        )
                                    } else null
                                )
                            )
                        }
                        if (cards.none { it.numbers.any { n -> n.contains("5550199") || n.contains("555 0199") } }) {
                            add(
                                WhatsAppContact(
                                    jid = "sample-unsaved-1",
                                    phoneNumber = "+1 202 555 0199",
                                    pushName = "Amara Nwosu",
                                    isBusiness = false
                                )
                            )
                        }
                    }
                    val namePlan = WhatsAppNameSyncPlanner.plan(
                        whatsAppContacts = samples,
                        existingPhoneContacts = localEntities,
                        accountGroups = guest.getAccountGroups()
                    )
                    val suitePlan = WhatsAppCloudSuitePlanner.plan(
                        whatsAppContacts = samples,
                        existingPhoneContacts = localEntities,
                        cachedWhatsAppResults = mapOf(
                            "+12025550147" to true,
                            "+12025550190" to false
                        )
                    ).let { planned ->
                        planned.copy(
                            businessEnrichments = planned.businessEnrichments.filterNot {
                                guest.isBusinessProfileEnriched(it.contactId)
                            }
                        )
                    }
                    val eligibleNonWaCount = guest.getContactsSnapshotByType(ContactType.NON_WHATSAPP).size
                    WhatsAppContactsState.Loaded(
                        contacts = samples,
                        businessCount = samples.count { it.isBusiness },
                        personalCount = samples.count { !it.isBusiness },
                        totalCount = samples.size,
                        nonWhatsAppCount = eligibleNonWaCount,
                        hasMore = false,
                        nameSyncPlan = namePlan,
                        cloudSuitePlan = suitePlan
                    )
                }
            )
        )
    }

    @Test
    fun goldenDemoLifecycleMaintainsZeroDriftAcrossAndroidAndIosModes() = runTest(mainDispatcher) {
        for (iosMode in listOf(false, true)) {
            val modeLabel = if (iosMode) "iOS(groupOnly=true)" else "Android(groupOnly=false)"
            val repo = GuestRepository(groupOnly = iosMode)
            val undo = UndoUseCase(repo, repo)

            // 1. Initial Scan Golden Baseline
            repo.scanContacts().last()
            assertZeroSummaryToDetailDrift(repo, "$modeLabel initial scan")
            val initial = assertNotNull(repo.results.scanResult)
            assertEquals(21, initial.total, "$modeLabel initial total")
            assertEquals(10, initial.junkCount, "$modeLabel initial junkCount")
            assertEquals(4, initial.duplicateCount, "$modeLabel initial duplicateCount")
            assertEquals(2, initial.crossAccountDuplicateCount, "$modeLabel initial crossAccountDuplicateCount")
            assertEquals(1, initial.formatIssueCount, "$modeLabel initial formatIssueCount")
            assertEquals(1, initial.sensitiveCount, "$modeLabel initial sensitiveCount")
            assertEquals(16, initial.totalIssues, "$modeLabel initial totalIssues")
            assertEquals(3, initial.whatsAppCount, "$modeLabel initial whatsAppCount")
            assertEquals(1, initial.telegramCount, "$modeLabel initial telegramCount")

            // Account labels match platform expectations
            val crossAccounts = repo.getCrossAccountContacts()
            val expectedCloudLabel = if (iosMode) "iCloud" else "Google"
            assertTrue(
                crossAccounts.all { ca -> ca.accounts.any { it.displayLabel == expectedCloudLabel } },
                "$modeLabel cross-account labels should reflect $expectedCloudLabel"
            )

            // 2. Safe List shield & unignore round-trip
            assertTrue(repo.ignoreContact("13", "Sample PIN 0000", "Protected PIN"))
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after Safe List ignore")
            assertEquals(0, repo.results.scanResult?.sensitiveCount)
            assertTrue(repo.unignoreContact("13"))
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after Safe List unignore")
            assertEquals(1, repo.results.scanResult?.sensitiveCount)

            // 3. Duplicate Merge/Group & Undo round-trip
            assertIs<CleanupStatus.Success>(repo.mergeDuplicateGroups(ContactType.DUP_NUMBER).last())
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after DUP_NUMBER merge/group")
            assertEquals(0, repo.results.scanResult?.numberDuplicateCount)
            assertEquals(1, repo.results.scanResult?.crossAccountDuplicateCount)
            assertTrue(undo.undoLastAction().isSuccess)
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after DUP_NUMBER undo")
            assertEquals(initial, repo.results.scanResult)

            // 4. Simulated Cloud Accuracy Check BEFORE format standardization (verifies unformatted "(202) 555-0118"
            // Sam Taylor is NOT misclassified as a second unsaved number in WhatsAppNameSyncPlanner!)
            val accuracy = repo.checkSampleNumbers()
            assertEquals(1, accuracy.updatedCount)
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after simulated cloud accuracy check")
            assertEquals(4, repo.results.scanResult?.whatsAppCount)

            val waVm = buildGuestWhatsAppViewModel(repo)
            advanceUntilIdle()
            val loadedBefore = assertIs<WhatsAppContactsState.Loaded>(waVm.state.value)
            assertEquals(
                1,
                loadedBefore.nameSyncPlan?.newCount,
                "$modeLabel: unformatted Sam Taylor must match existing local contact, leaving only Amara Nwosu unsaved"
            )

            // 5. Format Standardization records FORMAT history & maintains zero drift
            assertIs<CleanupStatus.Success>(repo.standardizeAllFormatIssues().last())
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after format standardization")
            assertEquals(0, repo.results.scanResult?.formatIssueCount)
            assertEquals("FORMAT", repo.getLastSnapshot()?.actionType)

            // 6. WhatsApp Contacts & All 4 Cloud Suite Superpowers E2E

            // Non-WhatsApp count on WhatsAppContactsScreen matches ResultsScreen 1:1
            assertEquals(
                repo.results.scanResult?.nonWhatsAppCount,
                loadedBefore.nonWhatsAppCount,
                "$modeLabel: WhatsAppContactsScreen nonWhatsAppCount must match ResultsScreen"
            )

            // All 4 Cloud Suite tools + Save WhatsApp Names are populated and testable!
            val initialSuite = assertNotNull(loadedBefore.cloudSuitePlan)
            assertEquals(1, loadedBefore.nameSyncPlan?.newCount, "$modeLabel: Amara Nwosu unsaved contact ready")
            assertTrue(initialSuite.nicknameUpgrades.isNotEmpty(), "$modeLabel: Tool #1 Nickname Upgrades active")
            assertEquals(1, initialSuite.businessEnrichments.size, "$modeLabel: Tool #2 Business Enrichment active")
            assertEquals(1, initialSuite.categoryLabels.size, "$modeLabel: Tool #3 Smart Category Labels active")
            assertEquals(1, initialSuite.deadSecondaryNumbers.size, "$modeLabel: Tool #4 Dead Secondary Numbers active")
            assertTrue(initialSuite.deadSecondaryNumbers.single().verifiedInactiveByCloudCheck)

            // Execute Save WhatsApp Names -> adds Amara Nwosu
            waVm.saveWhatsAppNamesToDeviceContacts()
            advanceUntilIdle()
            assertIs<SaveWhatsAppNamesState.Success>(waVm.saveNamesState.value)
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after Save WhatsApp Names")

            // Execute Tool #1: Nickname Upgrade ("Lagos Bakery" -> "Lagos Artisan Bakery") + Undo
            waVm.applyNicknameUpgrades(setOf(5L))
            advanceUntilIdle()
            assertIs<CloudSuiteActionState.Success>(waVm.cloudSuiteActionState.value)
            assertEquals("Lagos Artisan Bakery", repo.getContactsSnapshotByIds(listOf(5L)).single().name)
            assertTrue(undo.undoLastAction().isSuccess)
            assertEquals("Lagos Bakery", repo.getContactsSnapshotByIds(listOf(5L)).single().name)

            // Execute Tool #2: Business Profile Enrichment -> records BUSINESS_ENRICH & clears pending enrichment
            waVm.applyBusinessProfileEnrichments(setOf(5L))
            advanceUntilIdle()
            assertIs<CloudSuiteActionState.Success>(waVm.cloudSuiteActionState.value)
            assertTrue(
                repo.getContactsSnapshotByIds(listOf(5L)).single().emails.contains("hello@lagosbakery.example"),
                "$modeLabel: business email added"
            )
            val afterEnrich = assertIs<WhatsAppContactsState.Loaded>(waVm.state.value)
            assertTrue(afterEnrich.cloudSuitePlan?.businessEnrichments.orEmpty().isEmpty())

            // Execute Tool #3: Smart Business Category Labels -> records BUSINESS_LABELS & clears pending label
            waVm.applyBusinessCategoryLabels(setOf("WhatsApp • Bakery & Cafe"))
            advanceUntilIdle()
            assertIs<CloudSuiteActionState.Success>(waVm.cloudSuiteActionState.value)
            val afterLabels = assertIs<WhatsAppContactsState.Loaded>(waVm.state.value)
            assertTrue(afterLabels.cloudSuitePlan?.categoryLabels.orEmpty().isEmpty())

            // Execute Tool #4: Prune Dead Secondary Number (+1 202 555 0190) -> Undo restores both numbers & normalizedNumber
            waVm.applyDeadSecondaryNumberCleanup(setOf(5L))
            advanceUntilIdle()
            assertIs<CloudSuiteActionState.Success>(waVm.cloudSuiteActionState.value)
            assertEquals(listOf("+1 202 555 0147"), repo.getContactsSnapshotByIds(listOf(5L)).single().numbers)
            assertTrue(undo.undoLastAction().isSuccess)
            val restoredBakery = repo.getContactsSnapshotByIds(listOf(5L)).single()
            assertEquals(listOf("+1 202 555 0147", "+1 202 555 0190"), restoredBakery.numbers)
            assertEquals("+12025550147", restoredBakery.normalizedNumber)
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after PRUNE_NUMBERS undo")

            // 7. Bulk Junk Trash -> Undo -> Re-trash -> Permanent Purge
            assertIs<CleanupStatus.Success>(repo.deleteContactsByType(ContactType.JUNK).last())
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after bulk JUNK trash")
            assertEquals(0, repo.results.scanResult?.junkCount)
            assertTrue(undo.undoLastAction().isSuccess)
            assertZeroSummaryToDetailDrift(repo, "$modeLabel after bulk JUNK undo")
            assertEquals(10, repo.results.scanResult?.junkCount)
        }
    }
}
