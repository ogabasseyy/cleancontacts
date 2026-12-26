package com.ogabassey.contactscleaner.di

import com.ogabassey.contactscleaner.ui.dashboard.DashboardViewModel
import com.ogabassey.contactscleaner.ui.history.RecentActionsViewModel
import com.ogabassey.contactscleaner.ui.paywall.PaywallViewModel
import com.ogabassey.contactscleaner.ui.results.ResultsViewModel
import com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppLinkViewModel
import com.ogabassey.contactscleaner.util.encodeRawContactList
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

/**
 * Koin module for ViewModels.
 *
 * 2026 KMP Best Practice: Use Koin's viewModel DSL for cross-platform ViewModel injection.
 * All ViewModels use named parameters to prevent silent dependency swaps if constructor order changes.
 */
val viewModelModule = screenModule()

internal fun screenModule(guest: com.ogabassey.contactscleaner.data.repository.GuestRepository? = null, operations: com.ogabassey.contactscleaner.util.CleanupOperations =
    com.ogabassey.contactscleaner.util.BackgroundOperationManager) = module {
    // DashboardViewModel
    viewModel {
        DashboardViewModel(
            scanResultProvider = get(),
            scanContactsUseCase = get(),
            contactRepository = get()
        )
    }

    // ResultsViewModel
    viewModel {
        ResultsViewModel(
            scanResultProvider = get(),
            contactRepository = get(),
            cleanupContactsUseCase = get(),
            billingRepository = get(),
            usageRepository = get(),
            undoUseCase = get(),
            scanContactsUseCase = get()
        )
    }

    // PaywallViewModel
    viewModel { PaywallViewModel(billingRepository = get()) }

    // RecentActionsViewModel
    viewModel {
        RecentActionsViewModel(
            backupRepository = get(),
            contactRepository = get()
        )
    }

    // SafeListViewModel
    viewModel { com.ogabassey.contactscleaner.ui.settings.SafeListViewModel(contactRepository = get()) }

    // ReviewViewModel for Sensitive Data
    viewModel { com.ogabassey.contactscleaner.ui.tools.ReviewViewModel(contactRepository = get()) }

    // CategoryViewModel for Lists (Junk, Duplicates, etc.)
    viewModel {
        com.ogabassey.contactscleaner.ui.category.CategoryViewModel(
            operations = operations,
            contactRepository = get(),
            billingRepository = get(),
            usageRepository = get()
        )
    }

    // WhatsAppLinkViewModel
    viewModel<WhatsAppLinkViewModel> {
        WhatsAppLinkViewModel(
            whatsAppRepository = get(),
            settings = get(),
            contactRepository = get()
        )
    }

    // WhatsAppContactsViewModel
    viewModel<com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsViewModel> {
        if (guest != null) com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsViewModel(
            contactRepository = guest,
            samples = {
                val cards = guest.getContactsAllSnapshot()
                val localEntities = cards.map { card ->
                    com.ogabassey.contactscleaner.data.db.entity.LocalContact(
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
                            com.ogabassey.contactscleaner.data.api.WhatsAppContact(
                                jid = "sample-${card.id}",
                                phoneNumber = card.normalizedNumber?.takeIf { it.startsWith("+") }
                                    ?: card.numbers.firstOrNull().orEmpty(),
                                name = card.name,
                                pushName = when (card.id) {
                                    2L -> "Ada Okafor"
                                    else -> card.name
                                },
                                verifiedName = if (isBiz) "Lagos Artisan Bakery" else null,
                                isBusiness = isBiz,
                                businessProfile = if (isBiz) {
                                    com.ogabassey.contactscleaner.data.api.BusinessProfile(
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
                    // Include one unsaved WhatsApp contact so Guest mode can demo Save WhatsApp Names
                    if (cards.none { it.numbers.any { n -> n.contains("5550199") || n.contains("555 0199") } }) {
                        add(
                            com.ogabassey.contactscleaner.data.api.WhatsAppContact(
                                jid = "sample-unsaved-1",
                                phoneNumber = "+1 202 555 0199",
                                pushName = "Amara Nwosu",
                                isBusiness = false
                            )
                        )
                    }
                }
                val accountGroups = guest.getAccountGroups()
                val namePlan = com.ogabassey.contactscleaner.data.repository.WhatsAppNameSyncPlanner.plan(
                    whatsAppContacts = samples,
                    existingPhoneContacts = localEntities,
                    accountGroups = accountGroups
                )
                val simulatedAccuracyResults = mapOf(
                    "+12025550147" to true,
                    "+12025550190" to false
                )
                val suitePlan = com.ogabassey.contactscleaner.data.repository.WhatsAppCloudSuitePlanner.plan(
                    whatsAppContacts = samples,
                    existingPhoneContacts = localEntities,
                    cachedWhatsAppResults = simulatedAccuracyResults
                ).let { planned ->
                    planned.copy(
                        businessEnrichments = planned.businessEnrichments.filterNot {
                            guest.isBusinessProfileEnriched(it.contactId)
                        }
                    )
                }
                val eligibleNonWhatsAppCount = guest.getContactsSnapshotByType(
                    com.ogabassey.contactscleaner.domain.model.ContactType.NON_WHATSAPP
                ).size
                com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsState.Loaded(
                    contacts = samples,
                    businessCount = samples.count { it.isBusiness },
                    personalCount = samples.count { !it.isBusiness },
                    totalCount = samples.size,
                    nonWhatsAppCount = eligibleNonWhatsAppCount,
                    hasMore = false,
                    nameSyncPlan = namePlan,
                    cloudSuitePlan = suitePlan
                )
            }
        ) else com.ogabassey.contactscleaner.ui.whatsapp.WhatsAppContactsViewModel(
            whatsAppRepository = get(),
            settings = get(),
            contactDao = get(),
            contactRepository = get(),
            billingRepository = get(),
            usageRepository = get(),
            ignoredContactDao = get(),
            regionProvider = get()
        )
    }

    // CrossAccountViewModel for cross-account duplicates
    viewModel {
        com.ogabassey.contactscleaner.ui.duplicates.CrossAccountViewModel(
            contactRepository = get(),
            billingRepository = get(),
            usageRepository = get()
        )
    }
}
