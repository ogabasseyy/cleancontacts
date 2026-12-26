package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.platform.TextAnalyzer
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.*
import com.ogabassey.contactscleaner.domain.repository.*
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import com.ogabassey.contactscleaner.platform.RegionProvider
import com.ogabassey.contactscleaner.util.extractDigits
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlin.time.Clock

private fun sampleJunk(id: Long, name: String, number: String, type: JunkType) =
    Contact(id, name, listOf(number), normalizedNumber = number.takeIf { it.startsWith("+") },
        isJunk = true, junkType = type)

internal fun guestCards(groupOnly: Boolean = false) = listOf(
    Contact(1, "Ada Okafor", listOf("+1 202 555 0146"), normalizedNumber = "+12025550146", isWhatsApp = true),
    Contact(2, "Ada", listOf("+1 202 555 0146"), listOf("ada@example.com"), "+12025550146", isWhatsApp = true),
    Contact(3, "Sam Taylor", listOf("(202) 555-0118"), normalizedNumber = "+12025550118",
        formatIssue = FormatIssue("+12025550118", 1, "US", "United States")),
    Contact(4, "Old listing", emptyList(), normalizedNumber = null, isJunk = true, junkType = JunkType.NO_NUMBER),
    Contact(5, "Lagos Bakery", listOf("+1 202 555 0147", "+1 202 555 0190"), normalizedNumber = "+12025550147", isWhatsApp = true),
    Contact(6, null, listOf("+1 202 555 0148"), normalizedNumber = "+12025550148", isJunk = true, junkType = JunkType.NO_NAME),
    Contact(7, "Maya Chen", listOf("+1 202 555 0150"), listOf("maya@example.com"), "+12025550150", isTelegram = true),
    Contact(8, "M. Chen", listOf("+1 202 555 0151"), listOf("maya@example.com"), "+12025550151"),
    Contact(9, "Kai Ellis", listOf("+1 202 555 0152"), normalizedNumber = "+12025550152"),
    Contact(10, "Kai Ellis", listOf("+1 202 555 0153"), normalizedNumber = "+12025550153"),
    Contact(11, "Robin Parker", listOf("+1 202 555 0154"), normalizedNumber = "+12025550154"),
    Contact(12, "Robyn Parker", listOf("+1 202 555 0155"), normalizedNumber = "+12025550155"),
    Contact(13, "Sample PIN 0000", listOf("+1 202 555 0156"), normalizedNumber = "+12025550156",
        isSensitive = true, sensitiveDescription = "Sample PIN in contact name"),
    sampleJunk(15, "Directory", "555?0170", JunkType.INVALID_CHAR),
    sampleJunk(16, "Extra digits", "12025550171123456789", JunkType.LONG_NUMBER),
    sampleJunk(17, "Extension", "42", JunkType.SHORT_NUMBER),
    sampleJunk(18, "Placeholder", "1111111111", JunkType.REPETITIVE_DIGITS),
    sampleJunk(19, "***", "+12025550175", JunkType.SYMBOL_NAME),
    sampleJunk(20, "12345", "+12025550176", JunkType.NUMERICAL_NAME),
    sampleJunk(21, "🌻", "+12025550177", JunkType.EMOJI_NAME),
    sampleJunk(22, "𝓛𝓾𝓷𝓪", "+12025550178", JunkType.FANCY_FONT_NAME),
).map {
    val work = it.id == 2L || it.id == 8L
    val primaryType = if (groupOnly) "com.apple.icloud" else "com.google"
    val primaryName = if (groupOnly) "iCloud" else "work@example.com"
    val localName = if (groupOnly) "On My iPhone" else "Personal"
    it.copy(
        accountType = if (work) primaryType else "local",
        accountName = if (work) primaryName else localName,
        platform_uid = "sample-${it.id}"
    )
}

// No native provider, persistent storage, app account or network dependency.
// Keep original cards intact and derive the visible address book from the journal.
internal class GuestRepository(internal val groupOnly: Boolean) : ContactRepository, BackupRepository {
    val results = ScanResultProvider()
    private val phoneHandler = PhoneNumberHandler()
    private val regionProvider = object : RegionProvider {
        override fun getRegionIso() = "US"
        override fun getDisplayCountry(regionCode: String) = "United States"
    }
    private val detector = DuplicateDetector(phoneHandler, regionProvider)
    private val formatDetector = FormatDetector(phoneHandler, regionProvider)
    private val junkDetector = JunkDetector(TextAnalyzer())
    private val sensitiveDetector = SensitiveDataDetector(phoneHandler)
    private val history = MutableStateFlow(emptyList<Snapshot>())
    private val ignored = MutableStateFlow(emptyList<IgnoredContact>())
    private val originals = MutableStateFlow(guestCards(groupOnly))
    private val enrichedMetadataById = LinkedHashMap<Long, ContactBusinessEnrichment>()
    private val assignedLabelsByKey = LinkedHashSet<String>()
    private var nextId = 1
    private var nextSampleContactId = 1000L

    private fun visible(): List<Contact> {
        var cards = originals.value.filterNot { card -> ignored.value.any { it.id == card.id.toString() } }
        for (action in history.value.asReversed()) {
            val ids = action.contacts.map { it.id }
            when (action.actionType) {
                "TRASH" -> cards = cards.filterNot { it.id in ids }
                "LINK" -> {
                    val linked = cards.filter { it.id in ids }
                    cards = cards.filterNot { it.id in ids.drop(1) }.map { card ->
                        if (card.id != ids.first()) card else card.copy(
                            numbers = linked.flatMap { it.numbers }.distinct(),
                            emails = linked.flatMap { it.emails }.distinct()
                        )
                    }
                }
            }
        }
        return cards
    }

    private fun duplicatePriority(type: DuplicateType): Int = when (type) {
        DuplicateType.NUMBER_MATCH -> 4
        DuplicateType.EMAIL_MATCH -> 3
        DuplicateType.NAME_MATCH -> 2
        DuplicateType.SIMILAR_NAME_MATCH -> 1
    }

    private fun isReadOnlySyncedAccount(accountType: String?): Boolean {
        if (accountType.isNullOrBlank()) return false
        return accountType.contains("whatsapp", ignoreCase = true) ||
            accountType.contains("telegram", ignoreCase = true)
    }

    private fun groups(type: ContactType): List<DuplicateGroup> {
        val grouped = history.value.filter { it.actionType == "GROUP" }.map { it.contacts.map(Contact::id).toSet() }
        val editableCards = visible().filterNot { isReadOnlySyncedAccount(it.accountType) }
        val rawMatches = detector.detectDuplicates(editableCards) + detector.detectSimilarNameDuplicates(editableCards)

        val assignments = LinkedHashMap<Long, Pair<DuplicateType, String>>()
        for (group in rawMatches) {
            for (contact in group.contacts) {
                val current = assignments[contact.id]
                if (current == null || duplicatePriority(group.duplicateType) >= duplicatePriority(current.first)) {
                    assignments[contact.id] = group.duplicateType to group.matchingKey
                }
            }
        }

        val deduplicatedMatches = LinkedHashMap<Pair<DuplicateType, String>, DuplicateGroup>()
        for (group in rawMatches) {
            val groupId = group.duplicateType to group.matchingKey
            if (deduplicatedMatches.containsKey(groupId)) continue
            val assignedContacts = group.contacts.filter { assignments[it.id] == groupId }
            if (assignedContacts.size >= 2) {
                deduplicatedMatches[groupId] = group.copy(contacts = assignedContacts)
            }
        }

        return deduplicatedMatches.values.filter { group ->
            group.contacts.map(Contact::id).toSet() !in grouped && when (type) {
                ContactType.DUPLICATE -> true
                ContactType.DUP_NUMBER -> group.duplicateType == DuplicateType.NUMBER_MATCH
                ContactType.DUP_EMAIL -> group.duplicateType == DuplicateType.EMAIL_MATCH
                ContactType.DUP_SIMILAR_NAME -> group.duplicateType == DuplicateType.SIMILAR_NAME_MATCH
                ContactType.DUP_CROSS_ACCOUNT ->
                    (group.duplicateType == DuplicateType.NUMBER_MATCH || group.duplicateType == DuplicateType.EMAIL_MATCH) &&
                        group.contacts.map { it.accountType to it.accountName }.distinct().size > 1
                ContactType.DUP_NAME -> group.duplicateType == DuplicateType.NAME_MATCH
                else -> false
            }
        }
    }

    fun businessCount() = visible().count { it.id == 5L && it.isWhatsApp }

    private fun analyzeRenamedCard(card: Contact, newName: String?): Contact {
        val sensitive = newName?.let { sensitiveDetector.analyze(it, "US") }
            ?: card.numbers.firstNotNullOfOrNull { num ->
                num.takeIf { it.isNotBlank() }?.let { sensitiveDetector.analyze(it, "US") }
            }
        val isSensitive = sensitive != null
        val junk = if (!isSensitive) junkDetector.getJunkType(newName, card.numbers.firstOrNull()) else null
        return card.copy(
            name = newName,
            junkType = junk,
            isJunk = junk != null,
            isSensitive = isSensitive,
            sensitiveDescription = sensitive?.description
        )
    }

    fun renameSample(id: Long, input: String): Boolean {
        if (input.length > 100 || visible().none { it.id == id }) return false
        val name = input.trim().ifEmpty { null }
        originals.value = originals.value.map { card ->
            if (card.id != id) card else analyzeRenamedCard(card, name)
        }
        publish()
        return true
    }

    data class SampleCheck(val checked: Int, val matches: Int, val updatedCount: Int)

    fun checkSampleNumbers(): SampleCheck {
        val cards = visible().filter { it.normalizedNumber != null }
        // One fictional contact is discoverable only on the simulated cloud check.
        val matches = cards.filter { it.isWhatsApp || it.id == 3L }
        val updates = matches.filterNot { it.isWhatsApp }.map { it.id }.toSet()
        if (updates.isNotEmpty()) {
            originals.value = originals.value.map { if (it.id in updates) it.copy(isWhatsApp = true) else it }
            publish()
        }
        return SampleCheck(cards.map { it.normalizedNumber }.distinct().size,
            matches.map { it.normalizedNumber }.distinct().size, updates.size)
    }

    private fun Contact.isEligibleNonWhatsApp(): Boolean {
        if (isWhatsApp || isSensitive) return false
        if (junkType == JunkType.NO_NUMBER || junkType == JunkType.SHORT_NUMBER) return false
        val hasDialableNumber = numbers.any { num ->
            val trimmed = num.trim()
            trimmed.isNotEmpty() && !trimmed.startsWith("*") && !trimmed.startsWith("#")
        }
        if (!hasDialableNumber) return false
        val acc = accountType?.lowercase().orEmpty()
        return !acc.contains("whatsapp") && !acc.contains("telegram")
    }

    private fun publish(): ScanResult {
        val cards = visible()
        val duplicates = groups(ContactType.DUPLICATE)
        return ScanResult(
            total = cards.size, rawCount = cards.size, accountCount = cards.map { it.accountType to it.accountName }.distinct().size,
            crossAccountDuplicateCount = groups(ContactType.DUP_CROSS_ACCOUNT).size,
            emailDuplicateCount = duplicates.count { it.duplicateType == DuplicateType.EMAIL_MATCH },
            nameDuplicateCount = duplicates.count { it.duplicateType == DuplicateType.NAME_MATCH },
            similarNameCount = duplicates.count { it.duplicateType == DuplicateType.SIMILAR_NAME_MATCH },
            telegramCount = cards.count { it.isTelegram },
            sensitiveCount = cards.count { it.isSensitive },
            invalidCharCount = cards.count { it.junkType == JunkType.INVALID_CHAR },
            longNumberCount = cards.count { it.junkType == JunkType.LONG_NUMBER },
            shortNumberCount = cards.count { it.junkType == JunkType.SHORT_NUMBER },
            repetitiveNumberCount = cards.count { it.junkType == JunkType.REPETITIVE_DIGITS },
            symbolNameCount = cards.count { it.junkType == JunkType.SYMBOL_NAME },
            numericalNameCount = cards.count { it.junkType == JunkType.NUMERICAL_NAME },
            emojiNameCount = cards.count { it.junkType == JunkType.EMOJI_NAME },
            fancyFontCount = cards.count { it.junkType == JunkType.FANCY_FONT_NAME },
            junkCount = cards.count { it.isJunk },
            noNameCount = cards.count { it.junkType == JunkType.NO_NAME },
            noNumberCount = cards.count { it.junkType == JunkType.NO_NUMBER },
            duplicateCount = duplicates.size,
            numberDuplicateCount = duplicates.count { it.duplicateType == DuplicateType.NUMBER_MATCH },
            formatIssueCount = cards.count { it.formatIssue != null },
            whatsAppCount = cards.count { it.isWhatsApp },
            nonWhatsAppCount = cards.count { it.isEligibleNonWhatsApp() }
        ).also { results.scanResult = it }
    }

    override suspend fun scanContacts() = flow<ScanStatus> {
        emit(ScanStatus.Progress(0.25f, "Loading contacts..."))
        delay(300)
        emit(ScanStatus.Progress(0.7f, "Analyzing duplicates..."))
        delay(300)
        emit(ScanStatus.Success(publish()))
    }

    override suspend fun updateScanResultSummary() { if (results.scanResult != null) publish() }
    override suspend fun getContactsAllSnapshot() = visible()
    override suspend fun getContactsSnapshotByIds(ids: List<Long>) = visible().filter { it.id in ids }
    override suspend fun getContactsSnapshotByType(type: ContactType) = when (type) {
        ContactType.ALL, ContactType.ACCOUNT -> visible()
        ContactType.JUNK -> visible().filter { it.isJunk }
        ContactType.JUNK_NO_NAME -> visible().filter { it.junkType == JunkType.NO_NAME }
        ContactType.JUNK_NO_NUMBER -> visible().filter { it.junkType == JunkType.NO_NUMBER }
        ContactType.JUNK_SUSPICIOUS -> visible().filter { it.junkType == JunkType.SUSPICIOUS_NUMBER }
        ContactType.JUNK_INVALID_CHAR -> visible().filter { it.junkType == JunkType.INVALID_CHAR }
        ContactType.JUNK_LONG_NUMBER -> visible().filter { it.junkType == JunkType.LONG_NUMBER }
        ContactType.JUNK_SHORT_NUMBER -> visible().filter { it.junkType == JunkType.SHORT_NUMBER }
        ContactType.JUNK_REPETITIVE -> visible().filter { it.junkType == JunkType.REPETITIVE_DIGITS }
        ContactType.JUNK_SYMBOL -> visible().filter { it.junkType == JunkType.SYMBOL_NAME }
        ContactType.JUNK_NUMERICAL_NAME -> visible().filter { it.junkType == JunkType.NUMERICAL_NAME }
        ContactType.JUNK_EMOJI_NAME -> visible().filter { it.junkType == JunkType.EMOJI_NAME }
        ContactType.JUNK_FANCY_FONT -> visible().filter { it.junkType == JunkType.FANCY_FONT_NAME }
        ContactType.FORMAT_ISSUE -> visible().filter { it.formatIssue != null }
        ContactType.TELEGRAM -> visible().filter { it.isTelegram }
        ContactType.SENSITIVE -> visible().filter { it.isSensitive }
        ContactType.WHATSAPP -> visible().filter { it.isWhatsApp }
        ContactType.NON_WHATSAPP -> visible().filter { it.isEligibleNonWhatsApp() }
        else -> groups(type).flatMap { it.contacts }.distinctBy { it.id }
    }

    override fun getContactsFlow(type: ContactType) = results.scanResultFlow.map { getContactsSnapshotByType(type) }
    override fun getAccountCount() = results.scanResultFlow.map { it?.accountCount ?: 0 }
    override suspend fun getAccountGroups() = visible().groupBy { it.accountType to it.accountName }
        .map { (account, cards) -> AccountGroupSummary(account.first, account.second, cards.size) }
    override suspend fun getDuplicateGroups(type: ContactType) = groups(type).map {
        val groupKey = if (type == ContactType.DUPLICATE) {
            "${it.duplicateType.name}|${it.matchingKey}"
        } else {
            it.matchingKey
        }
        DuplicateGroupSummary(groupKey, it.contacts.size, it.contacts.joinToString { c -> c.name.orEmpty() })
    }
    override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> {
        val pipeIdx = key.indexOf('|')
        val parsedType = if (pipeIdx > 0) {
            runCatching { DuplicateType.valueOf(key.substring(0, pipeIdx)) }.getOrNull()
        } else null
        val rawKey = if (parsedType != null) key.substring(pipeIdx + 1) else key
        return groups(type).firstOrNull { group ->
            group.matchingKey == rawKey && (parsedType == null || group.duplicateType == parsedType)
        }?.contacts.orEmpty()
    }

    override suspend fun performBackup(contacts: List<Contact>, actionType: String, description: String) {
        performBackupReturningId(contacts, actionType, description)
    }
    override suspend fun performBackupReturningId(
        contacts: List<Contact>,
        actionType: String,
        description: String
    ): Int? {
        val id = nextId++
        history.value = listOf(
            Snapshot(id, contacts, actionType, description, Clock.System.now().toEpochMilliseconds())
        ) + history.value
        publish()
        return id
    }
    override fun getAllSnapshots() = history.asStateFlow()
    override suspend fun getLastSnapshot() = history.value.firstOrNull()
    override suspend fun getSnapshotById(id: Int) = history.value.find { it.id == id }
    override suspend fun clearLastSnapshot(id: Int) {
        history.value = history.value.filterNot { it.id == id }
        publish()
    }
    override suspend fun cleanupOldSnapshots() = Unit
    override suspend fun refreshAfterTrash() = true
    override suspend fun undoLink(snapshot: Snapshot) = getSnapshotById(snapshot.id) == snapshot
    override suspend fun permanentlyDelete(snapshot: Snapshot): Boolean {
        if (snapshot.actionType != "TRASH" || getSnapshotById(snapshot.id) != snapshot) return false
        val ids = snapshot.contacts.map { it.id }.toMutableSet()
        val related = history.value.filter { it.actionType in setOf("LINK", "GROUP") && it.contacts.any { c -> c.id in ids } }
        related.filter { it.actionType == "LINK" }.forEach { ids.addAll(it.contacts.map(Contact::id)) }
        originals.value = originals.value.filterNot { it.id in ids }
        history.value = history.value - related.toSet()
        return true
    }

    override suspend fun mergeContacts(contactIds: List<Long>, customName: String?): Boolean {
        if (!customName.isNullOrBlank()) return false
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.size != contactIds.size || groups(ContactType.DUPLICATE).none {
            it.contacts.map(Contact::id).toSet() == contactIds.toSet()
        }) return false
        if (groupOnly) performBackup(cards, "GROUP", "Grouped ${cards.size} contacts")
        else performBackup(cards, "LINK", "Linked ${cards.size} contacts")
        return true
    }

    private fun activeLinkedIds(): Set<Long> =
        history.value
            .filter { it.actionType == "LINK" }
            .flatMap { it.contacts.map(Contact::id) }
            .toSet()

    private fun activeTrashedIds(): Set<Long> =
        history.value
            .filter { it.actionType == "TRASH" }
            .flatMap { it.contacts.map(Contact::id) }
            .toSet()

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean {
        if (contactIds.isEmpty() || contactIds.distinct().size != contactIds.size) return false
        val linkedIds = activeLinkedIds()
        if (contactIds.any { it in linkedIds }) return false
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.isEmpty() || cards.size != contactIds.size) return false
        performBackup(cards, "TRASH", "Moved ${cards.size} to Trash")
        return true
    }
    override suspend fun deleteContacts(contacts: List<Contact>) =
        if (deleteContactsByIds(contacts.map(Contact::id))) Result.success(Unit)
        else Result.failure(IllegalStateException("Contacts changed"))

    override suspend fun standardizeFormat(ids: List<Long>): Boolean {
        val trashedIds = activeTrashedIds()
        val standardizedBefore = ArrayList<Contact>()
        val next = originals.value.map { card ->
            if (card.id !in ids || card.id in trashedIds || card.formatIssue == null) return@map card
            var updatedAny = false
            val standardizedNumbers = card.numbers.map { rawNum ->
                val trimmed = rawNum.trim()
                if (BaseContactRepository.isNormalizable(trimmed)) {
                    val normalized = formatDetector.normalizeToE164(trimmed, "US")
                    if (normalized.startsWith("+") && normalized != rawNum) {
                        updatedAny = true
                        normalized
                    } else {
                        rawNum
                    }
                } else {
                    rawNum
                }
            }
            if (!updatedAny && card.normalizedNumber != null && card.numbers.size == 1 &&
                BaseContactRepository.isNormalizable(card.numbers[0])
            ) {
                standardizedBefore.add(card)
                card.copy(
                    numbers = listOf(card.normalizedNumber!!),
                    formatIssue = null
                )
            } else if (updatedAny) {
                standardizedBefore.add(card)
                card.copy(
                    numbers = standardizedNumbers,
                    normalizedNumber = card.normalizedNumber ?: standardizedNumbers.firstOrNull { it.startsWith("+") },
                    formatIssue = null
                )
            } else {
                card
            }
        }
        if (next == originals.value || standardizedBefore.isEmpty()) return false
        originals.value = next
        performBackup(
            standardizedBefore.map { Contact(id = it.id, name = null, numbers = emptyList(), normalizedNumber = null) },
            "FORMAT",
            "Standardized ${standardizedBefore.size} ${if (standardizedBefore.size == 1) "number" else "numbers"}"
        )
        return true
    }

    private fun cleanup(action: suspend () -> Boolean) = flow<CleanupStatus> {
        emit(CleanupStatus.Progress(0f))
        emit(if (action()) CleanupStatus.Success("Cleanup complete") else CleanupStatus.Error("No matching contacts"))
    }
    override suspend fun deleteContactsByType(type: ContactType) = cleanup {
        val linkedIds = activeLinkedIds()
        deleteContactsByIds(getContactsSnapshotByType(type).map(Contact::id).filterNot { it in linkedIds })
    }
    override suspend fun standardizeAllFormatIssues() = cleanup {
        standardizeFormat(getContactsSnapshotByType(ContactType.FORMAT_ISSUE).map(Contact::id))
    }
    override suspend fun mergeDuplicateGroups(type: ContactType) = cleanup {
        val matches = groups(type)
        matches.isNotEmpty() && matches.all { mergeContacts(it.contacts.map(Contact::id)) }
    }

    override fun getIgnoredContacts() = ignored.asStateFlow()
    override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean {
        ignored.value += IgnoredContact(id, displayName, reason, Clock.System.now().toEpochMilliseconds())
        publish()
        return true
    }
    override suspend fun unignoreContact(id: String): Boolean {
        ignored.value = ignored.value.filterNot { it.id == id }
        publish()
        return true
    }

    // No native writes, third-party sessions in this fixture.
    override suspend fun refreshContacts(contacts: List<Contact>) = true
    override suspend fun restoreContacts(contacts: List<Contact>) = false
    override suspend fun saveContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        val defaultType = if (groupOnly) "com.apple.icloud" else "com.google"
        val defaultName = if (groupOnly) "iCloud" else "work@example.com"
        val created = contacts.map { incoming ->
            val assignedId = nextSampleContactId++
            incoming.copy(
                id = assignedId,
                isWhatsApp = true,
                accountType = incoming.accountType ?: defaultType,
                accountName = incoming.accountName ?: defaultName,
                platform_uid = "sample-$assignedId"
            )
        }
        originals.value = originals.value + created
        publish()
        return true
    }
    override suspend fun updateContactDisplayNames(updates: Map<Long, String>): Boolean {
        if (updates.isEmpty()) return true
        val nonBlankUpdates = updates.mapValues { (_, v) -> v.trim() }
            .filterValues { it.isNotEmpty() }
        if (nonBlankUpdates.isEmpty()) return false
        val trashedIds = activeTrashedIds()
        val before = originals.value.filter { it.id in nonBlankUpdates.keys && it.id !in trashedIds }
        if (before.isEmpty()) return false
        originals.value = originals.value.map { card ->
            if (card.id in trashedIds) return@map card
            val newName = nonBlankUpdates[card.id]
            if (newName != null) analyzeRenamedCard(card, newName) else card
        }
        performBackup(before, "WHATSAPP_NAME_SYNC", "Updated ${before.size} contacts with WhatsApp names")
        return true
    }
    override suspend fun restoreContactNames(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
        val trashedIds = activeTrashedIds()
        if (contacts.any { it.id in trashedIds }) return false
        val byId = contacts.associateBy { it.id }
        originals.value = originals.value.map { card ->
            val prev = byId[card.id] ?: return@map card
            card.copy(
                name = prev.name,
                isJunk = prev.isJunk,
                junkType = prev.junkType,
                isSensitive = prev.isSensitive,
                sensitiveDescription = prev.sensitiveDescription
            )
        }
        publish()
        return true
    }
    internal fun isBusinessProfileEnriched(contactId: Long): Boolean =
        enrichedMetadataById.containsKey(contactId)

    override suspend fun enrichContactsWithBusinessProfilesDetailed(
        enrichments: List<ContactBusinessEnrichment>
    ): BusinessProfileEnrichmentOutcome {
        if (enrichments.isEmpty()) {
            return BusinessProfileEnrichmentOutcome(emptySet(), emptySet())
        }
        val visibleIds = visible().mapTo(HashSet()) { it.id }
        val appliedIds = LinkedHashSet<Long>()
        val alreadySatisfiedIds = LinkedHashSet<Long>()
        val modifiedBefore = ArrayList<Contact>()
        val byId = enrichments.associateBy { it.contactId }

        originals.value = originals.value.map { card ->
            val enrichment = byId[card.id] ?: return@map card
            if (card.id !in visibleIds) return@map card
            val previousMeta = enrichedMetadataById[card.id]
            val updatedEmails = if (!enrichment.emailToAdd.isNullOrBlank() &&
                card.emails.none { it.equals(enrichment.emailToAdd, ignoreCase = true) }
            ) {
                card.emails + enrichment.emailToAdd!!
            } else {
                card.emails
            }
            val metaChanged = previousMeta != enrichment
            val emailChanged = updatedEmails != card.emails
            if (metaChanged || emailChanged) {
                modifiedBefore.add(card)
                enrichedMetadataById[card.id] = enrichment
                appliedIds.add(card.id)
                card.copy(emails = updatedEmails)
            } else {
                alreadySatisfiedIds.add(card.id)
                card
            }
        }

        if (modifiedBefore.isNotEmpty()) {
            performBackup(
                modifiedBefore,
                "BUSINESS_ENRICH",
                "Enriched ${modifiedBefore.size} business ${if (modifiedBefore.size == 1) "profile" else "profiles"}"
            )
        } else {
            publish()
        }

        val failedCount = enrichments.count { it.contactId !in appliedIds && it.contactId !in alreadySatisfiedIds }
        return BusinessProfileEnrichmentOutcome(
            appliedContactIds = appliedIds,
            alreadySatisfiedContactIds = alreadySatisfiedIds,
            errorMessage = if (failedCount > 0) "Could not enrich $failedCount of ${enrichments.size} contacts" else null
        )
    }

    override suspend fun enrichContactsWithBusinessProfiles(enrichments: List<ContactBusinessEnrichment>): Boolean {
        if (enrichments.isEmpty()) return true
        val outcome = enrichContactsWithBusinessProfilesDetailed(enrichments)
        if (outcome.errorMessage != null) throw IllegalStateException(outcome.errorMessage)
        return outcome.appliedContactIds.isNotEmpty()
    }

    override suspend fun assignBusinessCategoryLabelsDetailed(
        assignments: List<BusinessCategoryLabelAssignment>
    ): BusinessCategoryAssignmentOutcome {
        if (assignments.isEmpty()) {
            return BusinessCategoryAssignmentOutcome(emptySet(), emptySet(), 0, failed = false)
        }
        val visibleById = visible().associateBy { it.id }
        val newlyAssignedKeys = LinkedHashSet<String>()
        val alreadyAssignedKeys = LinkedHashSet<String>()
        val newlyAssignedContacts = ArrayList<Contact>()

        for (assignment in assignments) {
            val card = visibleById[assignment.contactId] ?: continue
            val label = assignment.categoryLabel.trim()
            if (label.isEmpty()) continue
            val key = "${assignment.contactId}|$label"
            if (assignedLabelsByKey.add(key)) {
                newlyAssignedKeys.add(key)
                if (newlyAssignedContacts.none { it.id == card.id }) {
                    newlyAssignedContacts.add(card)
                }
            } else {
                alreadyAssignedKeys.add(key)
            }
        }

        if (newlyAssignedContacts.isNotEmpty()) {
            performBackup(
                newlyAssignedContacts,
                "BUSINESS_LABELS",
                "Organized ${newlyAssignedContacts.size} business ${if (newlyAssignedContacts.size == 1) "contact" else "contacts"} into labels"
            )
        }

        val anyConfirmed = newlyAssignedKeys.isNotEmpty() || alreadyAssignedKeys.isNotEmpty()
        return BusinessCategoryAssignmentOutcome(
            newlyAssignedKeys = newlyAssignedKeys,
            alreadyAssignedKeys = alreadyAssignedKeys,
            newlyAssignedContactCount = newlyAssignedContacts.size,
            failed = !anyConfirmed
        )
    }

    override suspend fun assignBusinessCategoryLabels(assignments: List<BusinessCategoryLabelAssignment>): Int {
        if (assignments.isEmpty()) return 0
        val outcome = assignBusinessCategoryLabelsDetailed(assignments)
        return if (outcome.failed) -1 else outcome.newlyAssignedContactCount
    }
    override suspend fun pruneSecondaryNumbers(removalsByContactId: Map<Long, List<String>>): Boolean {
        if (removalsByContactId.isEmpty()) return true
        val trashedIds = activeTrashedIds()
        val targetIds = removalsByContactId.filterValues { list -> list.any { it.isNotBlank() } }.keys
        if (targetIds.isEmpty()) return false
        val beforeById = originals.value
            .filter { it.id in targetIds && it.id !in trashedIds }
            .associateBy { it.id }
        if (beforeById.isEmpty()) return false
        val modifiedBefore = ArrayList<Contact>()
        originals.value = originals.value.map { card ->
            if (card.id in trashedIds) return@map card
            val rawRemovals = removalsByContactId[card.id] ?: return@map card
            val targetRawSet = rawRemovals.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            if (targetRawSet.isEmpty()) return@map card
            val targetDigitSet = targetRawSet.map { it.extractDigits() }.filter { it.isNotEmpty() }.toSet()
            val kept = card.numbers.filterNot { num ->
                val trimmed = num.trim()
                val digits = trimmed.extractDigits()
                trimmed in targetRawSet || (digits.isNotEmpty() && digits in targetDigitSet)
            }
            if (kept.isNotEmpty() && kept.size < card.numbers.size) {
                beforeById[card.id]?.let { modifiedBefore.add(it) }
                card.copy(
                    numbers = kept,
                    normalizedNumber = kept.firstOrNull()?.let { first ->
                        formatDetector.normalizeToE164(first, "US").takeIf { it.startsWith("+") }
                    } ?: kept.firstOrNull()
                )
            } else {
                card
            }
        }
        if (modifiedBefore.isNotEmpty()) {
            performBackup(
                modifiedBefore,
                "PRUNE_NUMBERS",
                "Removed inactive secondary numbers from ${modifiedBefore.size} contacts"
            )
            return true
        }
        return false
    }
    override suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return false
        val trashedIds = activeTrashedIds()
        if (contacts.any { it.id in trashedIds }) return false
        val byId = contacts.associateBy { it.id }
        originals.value = originals.value.map { card ->
            val prev = byId[card.id] ?: return@map card
            val merged = ArrayList<String>(card.numbers.size + prev.numbers.size)
            val seenDigits = HashSet<String>()
            val seenRaw = HashSet<String>()
            for (num in card.numbers + prev.numbers) {
                val trimmed = num.trim()
                if (trimmed.isEmpty()) continue
                val digits = trimmed.extractDigits()
                val isNew = if (digits.isNotEmpty()) seenDigits.add(digits) else seenRaw.add(trimmed)
                if (isNew) {
                    merged.add(num)
                }
            }
            card.copy(
                numbers = merged,
                normalizedNumber = prev.normalizedNumber ?: merged.firstOrNull()?.let { first ->
                    formatDetector.normalizeToE164(first, "US").takeIf { it.startsWith("+") }
                } ?: card.normalizedNumber
            )
        }
        publish()
        return true
    }
    override suspend fun recalculateWhatsAppCounts() = Unit
    override suspend fun clearWhatsAppFlags() = Unit
    override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>) = 0
    override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy() = emptyList<String>()
    override suspend fun getCrossAccountContacts() = groups(ContactType.DUP_CROSS_ACCOUNT).map { group ->
        val first = group.contacts.first()
        CrossAccountContact(first.name, group.matchingKey, first.numbers.firstOrNull(),
            first.emails.firstOrNull(), group.contacts.map {
                val label = when {
                    it.accountType == "local" -> if (groupOnly) "On My iPhone" else "Device"
                    it.accountType?.contains("icloud", ignoreCase = true) == true -> "iCloud"
                    else -> "Google"
                }
                AccountInstance(it.id, it.accountType, it.accountName, label)
            })
    }

    override suspend fun getContactInstancesByMatchingKey(matchingKey: String) =
        getContactsInGroup(matchingKey, ContactType.DUP_CROSS_ACCOUNT)

    // Validate the whole selection before writing a single reversible Trash entry.
    private suspend fun consolidate(keys: List<String>, type: String?, name: String?): Boolean {
        if (keys.isEmpty() || keys.distinct().size != keys.size) return false
        val matches = groups(ContactType.DUP_CROSS_ACCOUNT).associateBy { it.matchingKey }
        val remove = mutableSetOf<Long>()
        for (key in keys) {
            val instances = matches[key]?.contacts ?: return false
            val (keep, others) = instances.partition { it.accountType == type && it.accountName == name }
            if (keep.isEmpty() || others.isEmpty()) return false
            remove.addAll(others.map(Contact::id))
        }
        return deleteContactsByIds(remove.toList())
    }

    override suspend fun consolidateContactToAccount(matchingKey: String, keepAccountType: String?, keepAccountName: String?) =
        consolidate(listOf(matchingKey), keepAccountType, keepAccountName)

    override suspend fun consolidateContactsToAccount(matchingKeys: List<String>, keepAccountType: String?, keepAccountName: String?) =
        cleanup { consolidate(matchingKeys, keepAccountType, keepAccountName) }
}
