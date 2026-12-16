package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.*
import com.ogabassey.contactscleaner.domain.repository.*
import com.ogabassey.contactscleaner.platform.PhoneNumberHandler
import com.ogabassey.contactscleaner.platform.RegionProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlin.time.Clock

internal fun guestCards() = listOf(
    Contact(1, "Ada Okafor", listOf("+1 202 555 0146"), normalizedNumber = "+12025550146", isWhatsApp = true),
    Contact(2, "Ada", listOf("+1 202 555 0146"), listOf("ada@example.com"), "+12025550146", isWhatsApp = true),
    Contact(3, "Sam Taylor", listOf("(202) 555-0118"), normalizedNumber = "+12025550118",
        formatIssue = FormatIssue("+12025550118", 1, "US", "United States")),
    Contact(4, "Old listing", emptyList(), normalizedNumber = null, isJunk = true, junkType = JunkType.NO_NUMBER),
    Contact(5, "Lagos Bakery", listOf("+1 202 555 0147"), normalizedNumber = "+12025550147", isWhatsApp = true),
    Contact(6, null, listOf("+1 202 555 0148"), normalizedNumber = "+12025550148", isJunk = true, junkType = JunkType.NO_NAME)
).map { it.copy(accountType = "local", accountName = "Sample contacts", platform_uid = "sample-${it.id}") }

// No native provider, persistent storage, app account or network dependency.
// Keep original cards intact and derive the visible address book from the journal.
internal class GuestRepository(private val groupOnly: Boolean) : ContactRepository, BackupRepository {
    val results = ScanResultProvider()
    private val detector = DuplicateDetector(PhoneNumberHandler(), object : RegionProvider {
        override fun getRegionIso() = "US"
        override fun getDisplayCountry(regionCode: String) = "United States"
    })
    private val history = MutableStateFlow(emptyList<Snapshot>())
    private val ignored = MutableStateFlow(emptyList<IgnoredContact>())
    private val originals = MutableStateFlow(guestCards())
    private var nextId = 1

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

    private fun groups(type: ContactType): List<DuplicateGroup> {
        val grouped = history.value.filter { it.actionType == "GROUP" }.map { it.contacts.map(Contact::id).toSet() }
        return detector.detectDuplicates(visible()).filter { group ->
            group.contacts.map(Contact::id).toSet() !in grouped && when (type) {
                ContactType.DUPLICATE -> true
                ContactType.DUP_NUMBER -> group.duplicateType == DuplicateType.NUMBER_MATCH
                ContactType.DUP_EMAIL -> group.duplicateType == DuplicateType.EMAIL_MATCH
                ContactType.DUP_NAME -> group.duplicateType == DuplicateType.NAME_MATCH
                else -> false
            }
        }
    }

    fun businessCount() = visible().count { it.id == 5L && it.isWhatsApp }

    private fun publish(): ScanResult {
        val cards = visible()
        val duplicates = groups(ContactType.DUPLICATE)
        return ScanResult(
            total = cards.size, rawCount = cards.size, accountCount = if (cards.isEmpty()) 0 else 1,
            junkCount = cards.count { it.isJunk },
            noNameCount = cards.count { it.junkType == JunkType.NO_NAME },
            noNumberCount = cards.count { it.junkType == JunkType.NO_NUMBER },
            duplicateCount = duplicates.size,
            numberDuplicateCount = duplicates.count { it.duplicateType == DuplicateType.NUMBER_MATCH },
            formatIssueCount = cards.count { it.formatIssue != null },
            whatsAppCount = cards.count { it.isWhatsApp },
            nonWhatsAppCount = cards.count { !it.isWhatsApp }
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
        ContactType.FORMAT_ISSUE -> visible().filter { it.formatIssue != null }
        ContactType.WHATSAPP -> visible().filter { it.isWhatsApp }
        ContactType.NON_WHATSAPP -> visible().filterNot { it.isWhatsApp }
        else -> groups(type).flatMap { it.contacts }.distinctBy { it.id }
    }

    override fun getContactsFlow(type: ContactType) = results.scanResultFlow.map { getContactsSnapshotByType(type) }
    override fun getAccountCount() = results.scanResultFlow.map { it?.accountCount ?: 0 }
    override suspend fun getAccountGroups() = listOf(AccountGroupSummary("local", "Sample contacts", visible().size))
    override suspend fun getDuplicateGroups(type: ContactType) = groups(type).map {
        DuplicateGroupSummary(it.matchingKey, it.contacts.size, it.contacts.joinToString { c -> c.name.orEmpty() })
    }
    override suspend fun getContactsInGroup(key: String, type: ContactType) =
        groups(type).firstOrNull { it.matchingKey == key }?.contacts.orEmpty()

    override suspend fun performBackup(contacts: List<Contact>, actionType: String, description: String) {
        history.value = listOf(Snapshot(nextId++, contacts, actionType, description,
            Clock.System.now().toEpochMilliseconds())) + history.value
        publish()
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
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.size != contactIds.size || groups(ContactType.DUPLICATE).none {
            it.contacts.map(Contact::id).toSet() == contactIds.toSet()
        }) return false
        if (groupOnly) performBackup(cards, "GROUP", "Grouped ${cards.size} contacts")
        else performBackup(cards, "LINK", "Linked ${cards.size} contacts")
        return true
    }

    override suspend fun deleteContactsByIds(contactIds: List<Long>): Boolean {
        val cards = getContactsSnapshotByIds(contactIds)
        if (cards.isEmpty() || cards.size != contactIds.size) return false
        performBackup(cards, "TRASH", "Moved ${cards.size} to Trash")
        return true
    }
    override suspend fun deleteContacts(contacts: List<Contact>) =
        if (deleteContactsByIds(contacts.map(Contact::id))) Result.success(Unit)
        else Result.failure(IllegalStateException("Contacts changed"))

    override suspend fun standardizeFormat(ids: List<Long>): Boolean {
        val next = originals.value.map { card ->
            if (card.id in ids && card.formatIssue != null)
                card.copy(numbers = listOfNotNull(card.normalizedNumber), formatIssue = null) else card
        }
        if (next == originals.value) return false
        originals.value = next
        publish()
        return true
    }

    private fun cleanup(action: suspend () -> Boolean) = flow<CleanupStatus> {
        emit(CleanupStatus.Progress(0f))
        emit(if (action()) CleanupStatus.Success("Cleanup complete") else CleanupStatus.Error("No matching contacts"))
    }
    override suspend fun deleteContactsByType(type: ContactType) = cleanup {
        deleteContactsByIds(getContactsSnapshotByType(type).map(Contact::id))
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

    // No native writes, third-party sessions or second device account in this fixture.
    override suspend fun refreshContacts(contacts: List<Contact>) = true
    override suspend fun restoreContacts(contacts: List<Contact>) = false
    override suspend fun saveContacts(contacts: List<Contact>) = false
    override suspend fun recalculateWhatsAppCounts() = Unit
    override suspend fun clearWhatsAppFlags() = Unit
    override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>) = 0
    override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy() = emptyList<String>()
    override suspend fun getCrossAccountContacts() = emptyList<CrossAccountContact>()
    override suspend fun getContactInstancesByMatchingKey(matchingKey: String) = emptyList<Contact>()
    override suspend fun consolidateContactToAccount(matchingKey: String, keepAccountType: String?, keepAccountName: String?) = false
    override suspend fun consolidateContactsToAccount(matchingKeys: List<String>, keepAccountType: String?, keepAccountName: String?) =
        cleanup { false }
}
