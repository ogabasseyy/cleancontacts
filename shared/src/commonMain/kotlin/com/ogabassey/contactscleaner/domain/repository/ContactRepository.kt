package com.ogabassey.contactscleaner.domain.repository

import androidx.paging.PagingData
import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryAssignmentOutcome
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.BusinessProfileEnrichmentOutcome
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.ContactSaveOutcome
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary
import com.ogabassey.contactscleaner.domain.model.ScanStatus
import com.ogabassey.contactscleaner.domain.model.CrossAccountContact
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Repository interface for contact operations.
 *
 * 2026 KMP Best Practice: Platform-agnostic repository interface.
 */
interface ContactRepository {
    /**
     * Scan all contacts and analyze for issues.
     */
    suspend fun scanContacts(): Flow<ScanStatus>

    /**
     * Stage contacts in Trash by their objects.
     */
    suspend fun deleteContacts(contacts: List<Contact>): Result<Unit>

    /**
     * Stage contacts in Trash by their IDs (Legacy/Android).
     */
    suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean

    /**
     * Stage all contacts in Trash of a specific type.
     */
    suspend fun deleteContactsByType(type: ContactType): Flow<CleanupStatus>

    /**
     * Merge duplicate contacts.
     */
    suspend fun mergeContacts(contactIds: List<Long>, customName: String? = null): Boolean

    /**
     * Only after explicit review of an existing Trash entry.
     */
    suspend fun permanentlyDelete(snapshot: Snapshot): Boolean = false
    suspend fun refreshAfterTrash(): Boolean = false
    suspend fun undoLink(snapshot: Snapshot): Boolean = false

    suspend fun saveContacts(contacts: List<Contact>): Boolean

    /**
     * Insert new contacts and return exact committed vs requested counts so partial commits
     * still reconcile local caches and pending plans before any retry.
     */
    suspend fun saveContactsDetailed(contacts: List<Contact>): ContactSaveOutcome {
        if (contacts.isEmpty()) return ContactSaveOutcome(savedCount = 0, requestedCount = 0)
        val saved = saveContacts(contacts)
        return ContactSaveOutcome(
            savedCount = if (saved) contacts.size else 0,
            requestedCount = contacts.size
        )
    }

    /**
     * Update display names in-place for existing contacts (e.g. contacts saved only as raw numbers).
     */
    suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean = false

    /**
     * Restore original contact display names from an undo snapshot without recording a new backup.
     */
    suspend fun restoreContactNames(contacts: List<Contact>): Boolean = false

    /**
     * Populate missing organization, category/title, email, website, address, and description
     * fields on existing editable contacts from verified WhatsApp Business profiles.
     */
    suspend fun enrichContactsWithBusinessProfiles(enrichments: List<ContactBusinessEnrichment>): Boolean = false

    /**
     * Populate missing WhatsApp Business profile metadata and return per-contact outcomes so
     * only contacts actually modified or confirmed up-to-date are persisted as completed.
     */
    suspend fun enrichContactsWithBusinessProfilesDetailed(
        enrichments: List<ContactBusinessEnrichment>
    ): BusinessProfileEnrichmentOutcome {
        if (enrichments.isEmpty()) {
            return BusinessProfileEnrichmentOutcome(appliedContactIds = emptySet())
        }
        val enriched = enrichContactsWithBusinessProfiles(enrichments)
        val ids = enrichments.mapTo(LinkedHashSet()) { it.contactId }
        return if (enriched) {
            BusinessProfileEnrichmentOutcome(appliedContactIds = ids)
        } else {
            BusinessProfileEnrichmentOutcome(
                appliedContactIds = emptySet(),
                alreadySatisfiedContactIds = ids
            )
        }
    }

    /**
     * Create or reuse native device / Google Contact Groups for WhatsApp Business categories
     * and assign contacts to those groups.
     *
     * @return Number of contacts assigned to category labels.
     */
    suspend fun assignBusinessCategoryLabels(assignments: List<BusinessCategoryLabelAssignment>): Int = 0

    /**
     * Create or reuse native contact group labels and return exact per-assignment keys
     * (`"$contactId|$categoryLabel"`) confirmed as newly assigned or already assigned.
     */
    suspend fun assignBusinessCategoryLabelsDetailed(
        assignments: List<BusinessCategoryLabelAssignment>
    ): BusinessCategoryAssignmentOutcome {
        if (assignments.isEmpty()) {
            return BusinessCategoryAssignmentOutcome(newlyAssignedKeys = emptySet())
        }
        val count = assignBusinessCategoryLabels(assignments)
        if (count < 0) {
            return BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = emptySet(),
                failed = true
            )
        }
        val allKeys = assignments.mapTo(LinkedHashSet()) { "${it.contactId}|${it.categoryLabel}" }
        return if (count > 0) {
            BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = allKeys,
                newlyAssignedContactCount = count
            )
        } else {
            BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = emptySet(),
                alreadyAssignedKeys = allKeys,
                newlyAssignedContactCount = 0
            )
        }
    }

    /**
     * Remove specified inactive secondary phone numbers from multi-number contacts,
     * guaranteeing at least one phone number remains on every edited contact.
     */
    suspend fun pruneSecondaryNumbers(removalsByContactId: Map<Long, List<String>>): Boolean = false

    /**
     * Restore pruned phone numbers onto existing contacts from an undo snapshot.
     */
    suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean = false

    /**
     * Get duplicate groups summary.
     */
    suspend fun getDuplicateGroups(type: ContactType): List<DuplicateGroupSummary>

    /**
     * Get account groups summary.
     */
    suspend fun getAccountGroups(): List<AccountGroupSummary>

    /**
     * Get contacts in a specific group.
     */
    suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact>

    /**
     * Merge all duplicate groups of a type.
     */
    suspend fun mergeDuplicateGroups(type: ContactType): Flow<CleanupStatus>

    /**
     * Standardize phone number format for specific contacts.
     */
    suspend fun standardizeFormat(ids: List<Long>): Boolean

    /**
     * Standardize all format issues.
     */
    suspend fun standardizeAllFormatIssues(): Flow<CleanupStatus>

    /**
     * Get a specific set of contacts as a snapshot.
     */
    suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact>

    /**
     * Get all contacts as a snapshot.
     */
    suspend fun getContactsAllSnapshot(): List<Contact>

    /**
     * Get contacts of a specific type as a snapshot.
     */
    suspend fun getContactsSnapshotByType(type: ContactType): List<Contact>

    /**
     * Whether this repository supports Room Paging 3 streaming for [type].
     * Defaults to false so Guest mode, mock, and test repositories retain snapshot behavior.
     */
    fun supportsPaging(type: ContactType): Boolean = false

    /**
     * Stream contacts of [type] via Paging 3.
     * Defaults to emitting a single in-memory page backed by [getContactsSnapshotByType].
     */
    fun getContactsPager(type: ContactType): Flow<PagingData<Contact>> = flow {
        emit(PagingData.from(getContactsSnapshotByType(type)))
    }

    /**
     * Fast count of contacts matching [type] without materializing all rows.
     * Defaults to [getContactsSnapshotByType].size.
     */
    suspend fun countContactsByType(type: ContactType): Int = getContactsSnapshotByType(type).size

    /**
     * Restore deleted contacts.
     */
    suspend fun restoreContacts(contacts: List<Contact>): Boolean

    /**
     * Add a contact to the ignore list.
     */
    suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean

    /**
     * Remove a contact from the ignore list.
     */
    suspend fun unignoreContact(id: String): Boolean

    /**
     * Get all ignored contacts.
     */
    fun getIgnoredContacts(): Flow<List<IgnoredContact>>

    /**
     * Get contacts as a Flow (for real-time updates).
     */
    fun getContactsFlow(type: ContactType): Flow<List<Contact>>

    /**
     * Get account count as a Flow.
     */
    fun getAccountCount(): Flow<Int>

    /**
     * Update the scan result summary in the provider.
     */
    suspend fun updateScanResultSummary()

    /**
     * Recalculate WhatsApp/Non-WhatsApp counts using cached WhatsApp numbers.
     * Called after WhatsApp sync completes to update contact flags.
     */
    suspend fun recalculateWhatsAppCounts()

    /**
     * Get unique local phone numbers that can be checked against WhatsApp.
     */
    suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String>

    /**
     * Fast delta mode: get unique checkable phone numbers only for contacts currently marked
     * Non-WhatsApp, contacts with format issues, and multi-number contacts, excluding
     * numbers already verified in [alreadyVerifiedDigits].
     */
    suspend fun getDeltaPhoneNumbersForWhatsAppAccuracy(
        alreadyVerifiedDigits: Set<String> = emptySet()
    ): List<String> = getUniquePhoneNumbersForWhatsAppAccuracy().filterNot { it in alreadyVerifiedDigits }

    /**
     * Apply explicit WhatsApp number-check results to local contact flags.
     *
     * @return Number of contacts whose WhatsApp flag changed.
     */
    suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>): Int

    /**
     * Clear locally cached WhatsApp contact flags and refresh summary counts.
     * Called after a linked WhatsApp session is disconnected.
     */
    suspend fun clearWhatsAppFlags()

    // --- Cross-Account Duplicates ---

    /**
     * Get all contacts that exist in multiple accounts, grouped by matching key.
     */
    suspend fun getCrossAccountContacts(): List<CrossAccountContact>

    /**
     * Get all instances of a contact across accounts by matching key.
     */
    suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact>

    /**
     * Consolidate a contact to a single account by deleting it from all other accounts.
     * @param matchingKey The matching key of the contact to consolidate
     * @param keepAccountType The account type to keep
     * @param keepAccountName The account name to keep
     * @return True if successful
     */
    suspend fun consolidateContactToAccount(
        matchingKey: String,
        keepAccountType: String?,
        keepAccountName: String?
    ): Boolean

    /**
     * Consolidate multiple contacts to a single account.
     */
    suspend fun consolidateContactsToAccount(
        matchingKeys: List<String>,
        keepAccountType: String?,
        keepAccountName: String?
    ): Flow<CleanupStatus>

    /**
     * Refresh specific contacts from the native source.
     * Used after editing contacts in the native editor.
     */
    suspend fun refreshContacts(contacts: List<Contact>): Boolean
}
