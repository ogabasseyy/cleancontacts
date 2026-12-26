package com.ogabassey.contactscleaner.domain.model

/**
 * Candidate for upgrading a placeholder, nickname, or outdated contact name
 * with the contact's official WhatsApp profile or verified business name.
 */
data class NicknameUpgradeCandidate(
    val contactId: Long,
    val currentName: String,
    val whatsAppName: String,
    val phoneNumber: String,
    val isVerifiedBusiness: Boolean,
    val isGenericPlaceholder: Boolean
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "NicknameUpgradeCandidate(contactId=$contactId, isVerifiedBusiness=$isVerifiedBusiness, isGenericPlaceholder=$isGenericPlaceholder, currentName=***REDACTED***, whatsAppName=***REDACTED***, phoneNumber=***REDACTED***)"
    }
}

/**
 * Rich business metadata from a WhatsApp Business profile to populate missing fields
 * on an existing editable device or cloud-synced contact.
 */
data class ContactBusinessEnrichment(
    val contactId: Long,
    val displayName: String,
    val organization: String? = null,
    val categoryTitle: String? = null,
    val emailToAdd: String? = null,
    val websitesToAdd: List<String> = emptyList(),
    val addressToAdd: String? = null,
    val noteToAdd: String? = null
) {
    val fieldSummaryLabels: List<String>
        get() = buildList {
            if (!organization.isNullOrBlank()) add("Company")
            if (!categoryTitle.isNullOrBlank()) add("Category")
            if (!emailToAdd.isNullOrBlank()) add("Email")
            if (websitesToAdd.isNotEmpty()) add("Website")
            if (!addressToAdd.isNullOrBlank()) add("Address")
            if (!noteToAdd.isNullOrBlank()) add("Description")
        }

    val hasEnrichment: Boolean
        get() = !organization.isNullOrBlank() ||
            !categoryTitle.isNullOrBlank() ||
            !emailToAdd.isNullOrBlank() ||
            websitesToAdd.isNotEmpty() ||
            !addressToAdd.isNullOrBlank() ||
            !noteToAdd.isNullOrBlank()

    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "ContactBusinessEnrichment(contactId=$contactId, categoryTitle=$categoryTitle, websitesCount=${websitesToAdd.size}, displayName=***REDACTED***, organization=***REDACTED***, emailToAdd=***REDACTED***, addressToAdd=***REDACTED***, noteToAdd=***REDACTED***)"
    }
}

/**
 * Assignment of a contact to a native device/Google contact group label
 * derived from its WhatsApp Business category (e.g. "WhatsApp • Shopping & Retail").
 */
data class BusinessCategoryLabelAssignment(
    val contactId: Long,
    val displayName: String,
    val categoryLabel: String,
    val accountType: String?,
    val accountName: String?
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "BusinessCategoryLabelAssignment(contactId=$contactId, categoryLabel=$categoryLabel, accountType=$accountType, displayName=***REDACTED***, accountName=***REDACTED***)"
    }
}

/**
 * Multi-number contact where at least one saved phone number is active on WhatsApp
 * and one or more secondary numbers are inactive / non-WhatsApp candidates for removal.
 */
data class DeadSecondaryNumberCandidate(
    val contactId: Long,
    val displayName: String,
    val activeWhatsAppNumbers: List<String>,
    val inactiveNumbersToRemove: List<String>,
    val verifiedInactiveByCloudCheck: Boolean = false
) {
    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "DeadSecondaryNumberCandidate(contactId=$contactId, activeCount=${activeWhatsAppNumbers.size}, inactiveCount=${inactiveNumbersToRemove.size}, verifiedInactiveByCloudCheck=$verifiedInactiveByCloudCheck, displayName=***REDACTED***, activeWhatsAppNumbers=[***REDACTED***], inactiveNumbersToRemove=[***REDACTED***])"
    }
}

/**
 * Complete computed action plan for the WhatsApp Cloud Suite tools.
 */
data class WhatsAppCloudSuitePlan(
    val nicknameUpgrades: List<NicknameUpgradeCandidate> = emptyList(),
    val businessEnrichments: List<ContactBusinessEnrichment> = emptyList(),
    val categoryLabels: List<BusinessCategoryLabelAssignment> = emptyList(),
    val deadSecondaryNumbers: List<DeadSecondaryNumberCandidate> = emptyList()
) {
    val genericPlaceholderCount: Int
        get() = nicknameUpgrades.count { it.isGenericPlaceholder }

    val verifiedDeadSecondaryCount: Int
        get() = deadSecondaryNumbers.count { it.verifiedInactiveByCloudCheck }

    val categoryCounts: Map<String, Int>
        get() = categoryLabels
            .groupingBy { it.categoryLabel }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .associate { it.key to it.value }

    val totalOpportunities: Int
        get() = nicknameUpgrades.size +
            businessEnrichments.size +
            categoryLabels.size +
            deadSecondaryNumbers.size

    // 2026 Security Fix: Override toString to prevent accidental logging of PII (CWE-532)
    override fun toString(): String {
        return "WhatsAppCloudSuitePlan(nicknameUpgrades=${nicknameUpgrades.size}, businessEnrichments=${businessEnrichments.size}, categoryLabels=${categoryLabels.size}, deadSecondaryNumbers=${deadSecondaryNumbers.size})"
    }
}

/**
 * Outcome of inserting new contacts into the native contact store.
 * Distinguishes total failure from partial commits so callers can reconcile caches and retry plans.
 */
data class ContactSaveOutcome(
    val savedCount: Int,
    val requestedCount: Int
) {
    val allSaved: Boolean
        get() = savedCount >= requestedCount
    val anySaved: Boolean
        get() = savedCount > 0
}

/**
 * Per-contact outcome of populating missing WhatsApp Business profile metadata.
 */
data class BusinessProfileEnrichmentOutcome(
    val appliedContactIds: Set<Long>,
    val alreadySatisfiedContactIds: Set<Long> = emptySet(),
    val errorMessage: String? = null
) {
    val completedContactIds: Set<Long>
        get() = appliedContactIds + alreadySatisfiedContactIds
}

/**
 * Per-assignment outcome of creating and assigning native contact group labels.
 * Assignment keys use the format `"$contactId|$categoryLabel"`.
 */
data class BusinessCategoryAssignmentOutcome(
    val newlyAssignedKeys: Set<String>,
    val alreadyAssignedKeys: Set<String> = emptySet(),
    val newlyAssignedContactCount: Int = 0,
    val failed: Boolean = false
) {
    val confirmedAssignmentKeys: Set<String>
        get() = newlyAssignedKeys + alreadyAssignedKeys
}
