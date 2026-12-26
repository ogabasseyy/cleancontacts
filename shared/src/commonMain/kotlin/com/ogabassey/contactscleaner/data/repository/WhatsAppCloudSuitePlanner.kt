package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.api.WhatsAppContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.domain.model.DeadSecondaryNumberCandidate
import com.ogabassey.contactscleaner.domain.model.NicknameUpgradeCandidate
import com.ogabassey.contactscleaner.domain.model.WhatsAppCloudSuitePlan
import com.ogabassey.contactscleaner.platform.CommonPhoneNumberEngine
import com.ogabassey.contactscleaner.util.decodeRawContactList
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

    // Unambiguous commerce, service, platform, and temporary contact markers
    private val UNAMBIGUOUS_PLACEHOLDER_TOKENS = setOf(
        // Commerce & service roles (excluding common standalone real surnames/given names)
        "customer", "customers", "client", "clients", "buyer", "seller", "vendor", "vendors",
        "supplier", "merchant", "dispatch", "delivery", "rider", "courier", "logistics",
        "uber", "bolt", "plumber", "electrician", "mechanic",
        "stylist", "hair", "nails", "makeup", "mua", "chef", "caterer", "bakery",
        "cake", "food", "plug", "agent", "realtor", "landlord", "lawyer", "doctor", "nurse",
        "pharmacy", "pos", "laundry", "cleaner", "security", "gateman", "artisan", "repair",
        "shop", "store", "boutique", "mart", "salon", "spa",
        // Generic / temporary contact markers
        "wa", "whatsapp", "ig", "insta", "instagram", "tiktok", "fb", "facebook", "twitter",
        "jiji", "jumia", "konga", "lead", "inquiry", "enquiry", "order", "biz", "business",
        "work", "office", "contact", "person", "lady", "bro", "sis", "boss",
        "unknown", "unnamed", "temp", "temporary", "new", "old", "test", "random", "number", "num"
    )

    // Common real surnames / given names ("Anita Baker", "Guy Martin", "John Carpenter", "Sam Tailor",
    // "Chris Barber", "Adam Driver") that only act as placeholders when standalone ("Tailor"),
    // paired with digits ("Driver 2"), or paired with placeholder context ("My Tailor", "The Barber").
    private val CONTEXTUAL_ROLE_SURNAME_TOKENS = setOf(
        "baker", "barber", "carpenter", "tailor", "driver", "guy"
    )

    private val PLACEHOLDER_CONTEXT_MODIFIERS = setOf(
        "the", "my", "our", "local", "good", "best", "cheap", "near", "nearby", "mr", "mrs", "mama", "baba"
    )

    private val TRAILING_INDEX_REGEX = Regex(""".*\s+(?:#?\d+|\(\d+\))$""")
    private val TOKEN_SPLIT_REGEX = Regex("""[^A-Za-z0-9]+""")

    fun plan(
        whatsAppContacts: List<WhatsAppContact>,
        existingPhoneContacts: List<LocalContact>,
        cachedWhatsAppResults: Map<String, Boolean> = emptyMap(),
        ignoredContactIds: Set<Long> = emptySet(),
        defaultRegion: String = "US"
    ): WhatsAppCloudSuitePlan {
        val editableContacts = existingPhoneContacts.filterNot { local ->
            WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(local.accountType) ||
                local.id in ignoredContactIds ||
                local.isSensitive
        }
        if (editableContacts.isEmpty()) {
            return WhatsAppCloudSuitePlan()
        }

        // Index editable device contacts by region-aware E.164 digits (and safe non-NANP fallback keys)
        val contactsByMatchKey = HashMap<String, MutableList<LocalContact>>(editableContacts.size * 2)
        val primaryMatchKeysByContactId = HashMap<Long, Set<String>>(editableContacts.size)
        for (local in editableContacts) {
            val keys = WhatsAppNameSyncPlanner.buildLocalContactMatchKeys(local, defaultRegion)
            for (key in keys) {
                contactsByMatchKey.getOrPut(key) { ArrayList() }.add(local)
            }
            primaryMatchKeysByContactId[local.id] = buildPrimaryContactMatchKeys(local, defaultRegion)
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
                addLookupKeysForVerifiedDigits(digits, defaultRegion, activeWhatsAppKeys)
            } else {
                addLookupKeysForVerifiedDigits(digits, defaultRegion, explicitInactiveKeys)
            }
        }

        val processedWaDigits = HashSet<String>(whatsAppContacts.size)

        for (waContact in whatsAppContacts) {
            val waDigits = waContact.phoneNumber.extractDigits()
            if (waDigits.length !in 7..15) continue
            val candidateWaKeys = LinkedHashSet<String>(4)
            addLookupKeysForVerifiedDigits(waDigits, defaultRegion, candidateWaKeys)
            if (candidateWaKeys.none { it in explicitInactiveKeys }) {
                activeWhatsAppKeys.addAll(candidateWaKeys)
            }

            if (!processedWaDigits.add(waDigits)) continue

            val matchingLocals = WhatsAppNameSyncPlanner.findMatchingEditableContacts(waDigits, contactsByMatchKey)
            if (matchingLocals.isEmpty()) continue

            val waName = selectBestUpgradeName(waContact)

            for (local in matchingLocals) {
                val currentDisplayName = local.displayName?.trim().orEmpty()

                // 1. Nickname / Placeholder Upgrade (primary phone match only; skip number-only contacts handled by WhatsAppNameSyncPlanner)
                val isPrimaryMatch = WhatsAppNameSyncPlanner.matchesWaDigits(
                    waDigits = waDigits,
                    contactKeys = primaryMatchKeysByContactId[local.id].orEmpty()
                )
                if (isPrimaryMatch &&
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
            val candidate = evaluateDeadSecondaryNumbers(
                local = local,
                defaultRegion = defaultRegion,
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

        // Any unambiguous role / commerce / temp token (e.g. "Ada Vendor", "Customer 2", "IG Tailor", "Bolt Driver")
        if (tokens.any { it in UNAMBIGUOUS_PLACEHOLDER_TOKENS }) {
            return true
        }

        // Occupational surnames / given names ("baker", "barber", "carpenter", "tailor", "driver", "guy")
        // only count as placeholders when standalone ("Tailor"), numbered ("Driver 2"), or paired with
        // placeholder context ("My Tailor", "The Barber") — never on real human names ("Anita Baker", "Guy Martin").
        if (tokens.any { it in CONTEXTUAL_ROLE_SURNAME_TOKENS }) {
            if (tokens.size == 1 ||
                trimmed.any { it.isDigit() } ||
                tokens.any { it in PLACEHOLDER_CONTEXT_MODIFIERS }
            ) {
                return true
            }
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

        val currentTokens = currentNorm.split(' ').filter { it.isNotEmpty() }.toSet()
        val waTokens = waNorm.split(' ').filter { it.isNotEmpty() }.toSet()

        // Never suggest downgrading a richer saved full name ("Anita Baker", "Guy Martin",
        // "Doctor Chinedu", "Chinedu Okafor") to a subset ("Anita", "Guy", "Chinedu"),
        // even if one of the saved words matched a placeholder token.
        if (waTokens.isNotEmpty() && currentTokens.containsAll(waTokens)) {
            return false
        }

        if (isPlaceholder) {
            return true
        }

        // Do not overwrite a multi-word human name ("Tunde Bakare", "Anita Baker") with a
        // verifiedName business title or different pushName when it is not a placeholder.
        if (currentTokens.size != 1) {
            return false
        }

        // For non-placeholder single-word names, require token or prefix overlap so personal
        // relationship labels ("Mom", "Wifey", "Dad") are never overwritten with "Grace Adeyemi",
        // while single given/brand names ("Ada" -> "Ada Okafor", "Paystack" -> "Paystack Africa") expand cleanly.
        val single = currentTokens.first()
        val hasTokenOrPrefixOverlap = waTokens.any { token ->
            token == single || (single.length >= 2 && token.startsWith(single))
        }
        if (!hasTokenOrPrefixOverlap) {
            return false
        }

        val hasOfficialVerifiedName = waContact.isBusiness && !waContact.verifiedName.isNullOrBlank()
        val expandsAbbreviatedOrSingleName = waTokens.size >= 2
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
            .decodeRawContactList()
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
        defaultRegion: String,
        activeWhatsAppKeys: Set<String>,
        explicitInactiveKeys: Set<String>
    ): DeadSecondaryNumberCandidate? {
        if (local.rawNumbers.isBlank()) return null
        val rawParts = WhatsAppNameSyncPlanner.splitRawNumbers(local.rawNumbers)
        if (rawParts.size < 2) return null

        val effectiveRegion = WhatsAppNameSyncPlanner.resolveEffectiveRegion(local, defaultRegion)
        val activeNumbers = ArrayList<String>()
        val inactiveEntries = ArrayList<Pair<String, Set<String>>>()
        val seenActiveCanonicalKeys = HashSet<String>()
        val seenActiveMatchKeys = HashSet<String>()

        for (rawNumber in rawParts) {
            // Skip USSD / star codes
            if (rawNumber.startsWith('*') || rawNumber.startsWith('#')) continue
            val dialable = WhatsAppNameSyncPlanner.extractNetworkDialablePortion(rawNumber)
            val digits = dialable.extractDigits()
            // Skip shortcodes — never prune bank/carrier shortcodes
            if (digits.length !in 7..15) continue

            val numberKeys = LinkedHashSet<String>(3)
            WhatsAppNameSyncPlanner.addRegionAwareNumberKeys(rawNumber, effectiveRegion, defaultRegion, numberKeys)
            if (numberKeys.isEmpty()) continue

            // Deduplicate active numbers by canonical key while keeping ALL formatting variants
            // of inactive numbers so both '0802...' and '+234802...' of a dead secondary line are pruned.
            val canonicalKey = numberKeys.firstOrNull { it.startsWith("full:") } ?: numberKeys.first()
            val isActive = numberKeys.any { it in activeWhatsAppKeys }

            if (isActive) {
                if (seenActiveCanonicalKeys.add(canonicalKey)) {
                    activeNumbers.add(rawNumber)
                }
                seenActiveMatchKeys.addAll(numberKeys)
                val fullDigits = canonicalKey.removePrefix("full:")
                if (!fullDigits.startsWith('1')) {
                    for (subscriberLen in intArrayOf(10, 9, 8)) {
                        if (fullDigits.length > subscriberLen && fullDigits.length - subscriberLen <= 3) {
                            seenActiveMatchKeys.add("nat:${fullDigits.takeLast(subscriberLen)}")
                        }
                    }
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

        // Second pass: ensure no inactive number matches an active number encountered later in rawParts
        val filteredInactiveEntries = inactiveEntries.filterNot { (_, keys) ->
            keys.any { it in seenActiveMatchKeys }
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

    private fun buildPrimaryContactMatchKeys(
        local: LocalContact,
        defaultRegion: String
    ): Set<String> {
        val keys = LinkedHashSet<String>()
        val effectiveRegion = WhatsAppNameSyncPlanner.resolveEffectiveRegion(local, defaultRegion)
        val rawParts = WhatsAppNameSyncPlanner.splitRawNumbers(local.rawNumbers)
        val primaryRaw = rawParts.firstOrNull { part ->
            !part.startsWith('*') &&
                !part.startsWith('#') &&
                WhatsAppNameSyncPlanner.extractNetworkDialablePortion(part).extractDigits().length in 7..15
        }
        if (primaryRaw != null) {
            WhatsAppNameSyncPlanner.addRegionAwareNumberKeys(primaryRaw, effectiveRegion, defaultRegion, keys)
        }
        if (rawParts.size <= 1 && !local.normalizedNumber.isNullOrBlank()) {
            WhatsAppNameSyncPlanner.addRegionAwareNumberKeys(local.normalizedNumber, effectiveRegion, defaultRegion, keys)
        }
        return keys
    }

    private fun addLookupKeysForVerifiedDigits(
        digits: String,
        defaultRegion: String,
        out: MutableSet<String>
    ) {
        out.add("full:$digits")
        if (digits.startsWith('0') && digits.length >= 8) {
            val normalized = CommonPhoneNumberEngine.normalizeToE164(digits, defaultRegion)
            if (normalized.startsWith("+")) {
                val e164Digits = normalized.extractDigits()
                if (e164Digits.length in 7..15) {
                    out.add("full:$e164Digits")
                }
            }
            val subscriber = digits.trimStart('0')
            if (subscriber.length in 7..11) {
                out.add("nat:$subscriber")
            }
        } else if (!digits.startsWith('1')) {
            // Never emit nat: keys for +1 NANP numbers so local trunk-0 numbers never match +1 WhatsApp numbers
            for (subscriberLen in intArrayOf(10, 9, 8)) {
                if (digits.length > subscriberLen && digits.length - subscriberLen <= 3) {
                    out.add("nat:${digits.takeLast(subscriberLen)}")
                }
            }
        }
    }
}
