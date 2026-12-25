package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.DeadSecondaryNumberCandidate
import com.ogabassey.contactscleaner.domain.model.NicknameUpgradeCandidate
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.util.extractDigits

/**
 * Computes actionable enrichment & cleanup plans unlocked by a linked WhatsApp Cloud session:
 * 1. Upgrade generic placeholder / nickname contact names with official WhatsApp names.
 * 2. Enrich contacts with verified WhatsApp Business profile metadata (company, category, email, website, address, description).
 * 3. Organize business contacts into native Google / Device Contact Groups by WhatsApp Business category.
 * 4. Identify inactive / non-WhatsApp secondary phone numbers on multi-number contacts while preserving active WhatsApp numbers.
 */
object WhatsAppCloudSuitePlanner {

    const val LABEL_PREFIX = "WhatsApp • "

    private val PLACEHOLDER_TOKENS = setOf(
        // Commerce & service roles
        "customer", "customers", "client", "clients", "buyer", "seller", "vendor", "vendors",
        "supplier", "merchant", "dispatch", "delivery", "rider", "driver", "courier", "logistics",
        "uber", "bolt", "plumber", "electrician", "mechanic", "carpenter", "tailor", "barber",
        "stylist", "hair", "nails", "makeup", "mua", "chef", "baker", "caterer", "bakery",
        "cake", "food", "plug", "agent", "realtor", "landlord", "lawyer", "doctor", "nurse",
        "pharmacy", "pos", "laundry", "cleaner", "security", "gateman", "artisan", "repair",
        "shop", "store", "boutique", "mart", "salon", "spa",
        // Generic / temporary contact markers
        "wa", "whatsapp", "ig", "insta", "instagram", "tiktok", "fb", "facebook", "twitter",
        "jiji", "jumia", "konga", "lead", "inquiry", "enquiry", "order", "biz", "business",
        "work", "office", "contact", "person", "guy", "lady", "bro", "sis", "boss",
        "unknown", "unnamed", "temp", "temporary", "new", "old", "test", "random", "number", "num"
    )

    private val TRAILING_INDEX_REGEX = Regex(""".*\s+(?:#?\d+|\(\d+\))$""")
    private val TOKEN_SPLIT_REGEX = Regex("""[^A-Za-z0-9]+""")

    fun plan(
        whatsAppContacts: List<WhatsAppContact>,
        existingPhoneContacts: List<LocalContact>,
        cachedWhatsAppResults: Map<String, Boolean> = emptyMap()
    ): WhatsAppCloudSuitePlan {
        val editableContacts = existingPhoneContacts.filterNot {
            WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(it.accountType)
        }
        if (editableContacts.isEmpty()) {
            return WhatsAppCloudSuitePlan()
        }

        // Index editable device contacts by full digits and national subscriber digits for O(1) lookup
        val contactsByMatchKey = HashMap<String, MutableList<LocalContact>>(editableContacts.size * 2)
        for (local in editableContacts) {
            val keys = buildLocalContactMatchKeys(local)
            for (key in keys) {
                contactsByMatchKey.getOrPut(key) { ArrayList() }.add(local)
            }
        }

        val nicknameUpgradesByContactId = LinkedHashMap<Long, NicknameUpgradeCandidate>()
        val enrichmentsByContactId = LinkedHashMap<Long, ContactBusinessEnrichment>()
        val categoryLabelsByContactId = LinkedHashMap<Long, BusinessCategoryLabelAssignment>()

        // Active & explicitly inactive WhatsApp digit keys for Dead Secondary Number Cleanup
        val activeWhatsAppKeys = HashSet<String>(whatsAppContacts.size * 2 + cachedWhatsAppResults.size)
        val explicitInactiveKeys = HashSet<String>()

        for ((rawDigits, hasWhatsApp) in cachedWhatsAppResults) {
            val digits = rawDigits.extractDigits()
            if (digits.length !in 7..15) continue
            if (hasWhatsApp) {
                addLookupKeysForVerifiedDigits(digits, activeWhatsAppKeys)
            } else {
                addLookupKeysForVerifiedDigits(digits, explicitInactiveKeys)
            }
        }

        val processedWaDigits = HashSet<String>(whatsAppContacts.size)

        for (waContact in whatsAppContacts) {
            val waDigits = waContact.phoneNumber.extractDigits()
            if (waDigits.length !in 7..15) continue
            addLookupKeysForVerifiedDigits(waDigits, activeWhatsAppKeys)

            if (!processedWaDigits.add(waDigits)) continue

            val matchingLocals = findMatchingEditableContacts(waDigits, contactsByMatchKey)
            if (matchingLocals.isEmpty()) continue

            val waName = selectBestUpgradeName(waContact)

            for (local in matchingLocals) {
                val currentDisplayName = local.displayName?.trim().orEmpty()

                // 1. Nickname / Placeholder Upgrade (skip number-only contacts handled by WhatsAppNameSyncPlanner)
                if (!local.isSensitive &&
                    waName != null &&
                    currentDisplayName.isNotEmpty() &&
                    !WhatsAppContact.isPhoneLikeDisplayName(currentDisplayName) &&
                    !nicknameUpgradesByContactId.containsKey(local.id)
                ) {
                    val isPlaceholder = isGenericPlaceholderName(currentDisplayName, waName)
                    if (shouldOfferNameUpgrade(currentDisplayName, waName, isPlaceholder, waContact)) {
                        nicknameUpgradesByContactId[local.id] = NicknameUpgradeCandidate(
                            contactId = local.id,
                            currentName = currentDisplayName,
                            whatsAppName = waName,
                            phoneNumber = waContact.phoneNumber,
                            isVerifiedBusiness = waContact.isBusiness && !waContact.verifiedName.isNullOrBlank(),
                            isGenericPlaceholder = isPlaceholder
                        )
                    }
                }

                // 2 & 3. Business Profile Enrichment & Smart Business Category Labels
                if (waContact.isBusiness) {
                    val effectiveContactName = currentDisplayName.ifEmpty { waContact.effectiveDisplayName }

                    if (!enrichmentsByContactId.containsKey(local.id)) {
                        buildBusinessEnrichment(local, waContact, effectiveContactName)?.let { enrichment ->
                            enrichmentsByContactId[local.id] = enrichment
                        }
                    }

                    if (!categoryLabelsByContactId.containsKey(local.id)) {
                        val rawCategory = waContact.businessProfile?.category
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: "Business"
                        categoryLabelsByContactId[local.id] = BusinessCategoryLabelAssignment(
                            contactId = local.id,
                            displayName = effectiveContactName,
                            categoryLabel = "$LABEL_PREFIX$rawCategory",
                            accountType = local.accountType,
                            accountName = local.accountName
                        )
                    }
                }
            }
        }

        // 4. Dead Secondary Number Cleanup
        val deadSecondaryCandidates = ArrayList<DeadSecondaryNumberCandidate>()
        for (local in editableContacts) {
            if (local.isSensitive) continue
            val candidate = evaluateDeadSecondaryNumbers(
                local = local,
                activeWhatsAppKeys = activeWhatsAppKeys,
                explicitInactiveKeys = explicitInactiveKeys
            )
            if (candidate != null) {
                deadSecondaryCandidates.add(candidate)
            }
        }

        val sortedNicknameUpgrades = nicknameUpgradesByContactId.values.sortedWith(
            compareByDescending<NicknameUpgradeCandidate> { it.isGenericPlaceholder }
                .thenByDescending { it.isVerifiedBusiness }
                .thenBy { it.currentName.lowercase() }
        )

        val sortedDeadNumbers = deadSecondaryCandidates.sortedWith(
            compareByDescending<DeadSecondaryNumberCandidate> { it.verifiedInactiveByCloudCheck }
                .thenByDescending { it.inactiveNumbersToRemove.size }
                .thenBy { it.displayName.lowercase() }
        )

        return WhatsAppCloudSuitePlan(
            nicknameUpgrades = sortedNicknameUpgrades,
            businessEnrichments = enrichmentsByContactId.values.toList(),
            categoryLabels = categoryLabelsByContactId.values.toList(),
            deadSecondaryNumbers = sortedDeadNumbers
        )
    }

    internal fun isGenericPlaceholderName(currentName: String, whatsAppName: String? = null): Boolean {
        val trimmed = currentName.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.length <= 2) return true

        val tokens = trimmed
            .lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.isNotEmpty() }

        if (tokens.isEmpty()) return true

        // Any known role / commerce / temp token (e.g. "Ada Vendor", "Customer 2", "IG Tailor", "Bolt Driver")
        if (tokens.any { it in PLACEHOLDER_TOKENS }) {
            return true
        }

        // Trailing index marker like "Chidi 2" or "Amaka (1)" when WhatsApp name has no trailing index
        if (TRAILING_INDEX_REGEX.matches(trimmed)) {
            val waTrimmed = whatsAppName?.trim().orEmpty()
            if (waTrimmed.isEmpty() || !TRAILING_INDEX_REGEX.matches(waTrimmed)) {
                return true
            }
        }

        return false
    }

    private fun selectBestUpgradeName(waContact: WhatsAppContact): String? {
        // For business accounts with an official verifiedName, prefer verifiedName first; otherwise pushName
        val candidates = if (waContact.isBusiness) {
            listOf(waContact.verifiedName, waContact.pushName)
        } else {
            listOf(waContact.pushName, waContact.verifiedName)
        }

        return candidates.firstNotNullOfOrNull { raw ->
            val cleaned = raw?.trim()
            if (cleaned.isNullOrEmpty() || cleaned.length < 2) return@firstNotNullOfOrNull null
            if (WhatsAppContact.isPhoneLikeDisplayName(cleaned)) return@firstNotNullOfOrNull null
            // Require at least one letter so we don't replace a name with a single emoji/punctuation pushName
            if (cleaned.none { it.isLetter() }) return@firstNotNullOfOrNull null
            cleaned
        }
    }

    private fun shouldOfferNameUpgrade(
        currentName: String,
        whatsAppName: String,
        isPlaceholder: Boolean,
        waContact: WhatsAppContact
    ): Boolean {
        val currentNorm = normalizeNameForComparison(currentName)
        val waNorm = normalizeNameForComparison(whatsAppName)
        if (currentNorm.isEmpty() || waNorm.isEmpty() || currentNorm == waNorm) {
            return false
        }

        if (isPlaceholder) {
            return true
        }

        val currentTokens = currentNorm.split(' ').filter { it.isNotEmpty() }.toSet()
        val waTokens = waNorm.split(' ').filter { it.isNotEmpty() }.toSet()

        // Never suggest downgrading a richer saved full name ("Chinedu Okafor") to a subset ("Chinedu")
        if (waTokens.isNotEmpty() && currentTokens.containsAll(waTokens)) {
            return false
        }

        // Offer non-placeholder upgrade when verified business name differs OR WhatsApp provides a fuller/official name
        val hasOfficialVerifiedName = waContact.isBusiness && !waContact.verifiedName.isNullOrBlank()
        val expandsAbbreviatedOrSingleName = currentTokens.size == 1 && waTokens.size >= 2
        return hasOfficialVerifiedName || expandsAbbreviatedOrSingleName
    }

    private fun normalizeNameForComparison(name: String): String {
        return name
            .lowercase()
            .split(TOKEN_SPLIT_REGEX)
            .filter { it.isNotEmpty() }
            .joinToString(" ")
    }

    private fun buildBusinessEnrichment(
        local: LocalContact,
        waContact: WhatsAppContact,
        effectiveContactName: String
    ): ContactBusinessEnrichment? {
        val profile = waContact.businessProfile
        val verifiedBusinessName = waContact.verifiedName
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !WhatsAppContact.isPhoneLikeDisplayName(it) }
            ?: waContact.preferredWhatsAppName?.takeIf { waContact.isBusiness }

        val organization = verifiedBusinessName?.takeIf {
            !it.equals(local.displayName?.trim(), ignoreCase = true)
        }

        val categoryTitle = profile?.category?.trim()?.takeIf { it.isNotEmpty() }

        val existingEmailsLower = local.rawEmails
            .split(',')
            .mapNotNull { it.trim().takeIf { e -> e.isNotEmpty() }?.lowercase() }
            .toSet()

        val emailToAdd = profile?.email
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.contains('@') && it.lowercase() !in existingEmailsLower }

        val websitesToAdd = profile?.website
            .orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }

        val addressToAdd = profile?.address?.trim()?.takeIf { it.isNotEmpty() }
        val noteToAdd = profile?.description?.trim()?.takeIf { it.isNotEmpty() }?.take(400)

        // Require at least one concrete business profile attribute (category, email, website, address, description, or verified org name)
        val hasRichProfileField = categoryTitle != null ||
            emailToAdd != null ||
            websitesToAdd.isNotEmpty() ||
            addressToAdd != null ||
            noteToAdd != null ||
            !waContact.verifiedName.isNullOrBlank()

        if (!hasRichProfileField) return null

        val enrichment = ContactBusinessEnrichment(
            contactId = local.id,
            displayName = effectiveContactName,
            organization = organization,
            categoryTitle = categoryTitle,
            emailToAdd = emailToAdd,
            websitesToAdd = websitesToAdd,
            addressToAdd = addressToAdd,
            noteToAdd = noteToAdd
        )
        return enrichment.takeIf { it.hasEnrichment }
    }

    private fun evaluateDeadSecondaryNumbers(
        local: LocalContact,
        activeWhatsAppKeys: Set<String>,
        explicitInactiveKeys: Set<String>
    ): DeadSecondaryNumberCandidate? {
        if (local.rawNumbers.isBlank()) return null
        val rawParts = local.rawNumbers
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (rawParts.size < 2) return null

        val activeNumbers = ArrayList<String>()
        val inactiveEntries = ArrayList<Pair<String, Set<String>>>()
        val seenActiveCanonicalKeys = HashSet<String>()

        for (rawNumber in rawParts) {
            // Skip USSD / star codes
            if (rawNumber.startsWith('*') || rawNumber.startsWith('#')) continue
            val digits = rawNumber.extractDigits()
            // Skip shortcodes — never prune bank/carrier shortcodes
            if (digits.length !in 7..15) continue

            val numberKeys = LinkedHashSet<String>(3)
            addRawNumberLookupKeys(rawNumber, numberKeys)
            if (numberKeys.isEmpty()) continue

            // Deduplicate active numbers by canonical key while keeping ALL formatting variants
            // of inactive numbers so both '0802...' and '+234802...' of a dead secondary line are pruned.
            val canonicalKey = numberKeys.firstOrNull { it.startsWith("nat:") } ?: "full:$digits"
            val isActive = numberKeys.any { it in activeWhatsAppKeys }

            if (isActive) {
                if (seenActiveCanonicalKeys.add(canonicalKey)) {
                    activeNumbers.add(rawNumber)
                }
            } else {
                if (canonicalKey in seenActiveCanonicalKeys) continue
                inactiveEntries.add(rawNumber to numberKeys)
            }
        }

        // Safety invariant: only suggest pruning when >= 1 active WhatsApp number remains untouched
        if (activeNumbers.isEmpty() || inactiveEntries.isEmpty()) {
            return null
        }

        // Second pass: ensure no inactive number shares a subscriber suffix with an active number added later in rawParts
        val activeSubscriberSuffixes = activeNumbers
            .map { it.extractDigits() }
            .flatMap { d ->
                buildList {
                    add(d)
                    if (d.startsWith('0') && d.length >= 8) add(d.trimStart('0'))
                    if (d.startsWith('1') && d.length == 11) {
                        add(d.drop(1))
                    } else {
                        for (len in intArrayOf(10, 9, 8)) {
                            if (d.length > len && d.length - len <= 3) add(d.takeLast(len))
                        }
                    }
                }
            }
            .toSet()

        val filteredInactiveEntries = inactiveEntries.filterNot { (raw, _) ->
            val d = raw.extractDigits()
            val sub = when {
                raw.startsWith("00") && d.length >= 9 -> d.drop(2)
                d.startsWith('0') && d.length >= 8 -> d.trimStart('0')
                else -> d
            }
            d in activeSubscriberSuffixes || sub in activeSubscriberSuffixes
        }

        if (filteredInactiveEntries.isEmpty()) return null

        val filteredInactive = filteredInactiveEntries.map { it.first }.distinct()
        val allInactiveExplicitlyVerified = explicitInactiveKeys.isNotEmpty() &&
            filteredInactiveEntries.all { (_, keys) -> keys.any { it in explicitInactiveKeys } }

        return DeadSecondaryNumberCandidate(
            contactId = local.id,
            displayName = local.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: activeNumbers.first(),
            activeWhatsAppNumbers = activeNumbers,
            inactiveNumbersToRemove = filteredInactive,
            verifiedInactiveByCloudCheck = allInactiveExplicitlyVerified
        )
    }

    private fun addLookupKeysForVerifiedDigits(digits: String, out: MutableSet<String>) {
        out.add("full:$digits")
        if (digits.startsWith('0') && digits.length >= 8) {
            val subscriber = digits.trimStart('0')
            if (subscriber.length in 7..11) {
                out.add("nat:$subscriber")
            }
        } else if (digits.startsWith('1') && digits.length == 11) {
            // NANP (+1): national number is strictly 10 digits — never slice 9 or 8 digits across area codes
            out.add("nat:${digits.drop(1)}")
        } else {
            for (subscriberLen in intArrayOf(10, 9, 8)) {
                if (digits.length > subscriberLen && digits.length - subscriberLen <= 3) {
                    out.add("nat:${digits.takeLast(subscriberLen)}")
                }
            }
            if (digits.length == 10) {
                out.add("nat:$digits")
            }
        }
    }

    private fun buildLocalContactMatchKeys(local: LocalContact): Set<String> {
        val keys = LinkedHashSet<String>()
        if (!local.normalizedNumber.isNullOrBlank()) {
            addRawNumberLookupKeys(local.normalizedNumber, keys)
        }
        if (local.rawNumbers.isNotBlank()) {
            val parts = local.rawNumbers.split(',')
            for (part in parts) {
                addRawNumberLookupKeys(part, keys)
            }
        }
        return keys
    }

    private fun addRawNumberLookupKeys(rawNumber: String, out: MutableSet<String>) {
        val trimmed = rawNumber.trim()
        if (trimmed.isEmpty()) return
        val digits = trimmed.extractDigits()
        if (digits.length !in 7..15) return

        // Handle 00 international dialing prefix (e.g. 002348031234567 -> full:2348031234567)
        if (trimmed.startsWith("00") && digits.length >= 9) {
            val intlDigits = digits.drop(2)
            if (intlDigits.length in 7..15) {
                out.add("full:$intlDigits")
            }
            return
        }

        out.add("full:$digits")

        // Only emit nat: subscriber keys for local non-'+' numbers so explicit +E.164 numbers
        // never collide across area codes or country codes.
        if (!trimmed.startsWith('+')) {
            if (digits.startsWith('0') && digits.length >= 8) {
                val subscriber = digits.trimStart('0')
                if (subscriber.length in 7..11) {
                    out.add("nat:$subscriber")
                }
            } else if (digits.length == 10) {
                out.add("nat:$digits")
            }
        }
    }

    private fun findMatchingEditableContacts(
        waDigits: String,
        contactsByMatchKey: Map<String, List<LocalContact>>
    ): List<LocalContact> {
        val matchedById = LinkedHashMap<Long, LocalContact>()

        contactsByMatchKey["full:$waDigits"]?.forEach { matchedById[it.id] = it }

        if (waDigits.startsWith('1') && waDigits.length == 11) {
            contactsByMatchKey["nat:${waDigits.drop(1)}"]?.forEach { matchedById[it.id] = it }
        } else {
            for (subscriberLen in intArrayOf(10, 9, 8)) {
                if (waDigits.length > subscriberLen && waDigits.length - subscriberLen <= 3) {
                    val subscriber = waDigits.takeLast(subscriberLen)
                    contactsByMatchKey["nat:$subscriber"]?.forEach { matchedById[it.id] = it }
                }
            }
        }

        return matchedById.values.toList()
    }
}
