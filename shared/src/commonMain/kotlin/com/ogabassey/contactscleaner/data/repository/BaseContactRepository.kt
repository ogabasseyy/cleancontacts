package com.ogabassey.contactscleaner.data.repository

import androidx.paging.PagingData
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.dao.IgnoredContactDao
import com.ogabassey.contactscleaner.data.db.entity.IgnoredContact
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.data.detector.DuplicateDetector
import com.ogabassey.contactscleaner.data.detector.FormatDetector
import com.ogabassey.contactscleaner.data.detector.JunkDetector
import com.ogabassey.contactscleaner.data.detector.SensitiveDataDetector
import com.ogabassey.contactscleaner.data.util.ScanResultProvider
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.AccountInstance
import com.ogabassey.contactscleaner.domain.model.CleanupStatus
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.CrossAccountContact
import com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary
import com.ogabassey.contactscleaner.domain.model.DuplicateType
import com.ogabassey.contactscleaner.domain.model.FormatIssue
import com.ogabassey.contactscleaner.domain.model.JunkType
import com.ogabassey.contactscleaner.domain.model.ScanResult
import com.ogabassey.contactscleaner.domain.repository.BackupRepository
import com.ogabassey.contactscleaner.domain.repository.ContactRepository
import com.ogabassey.contactscleaner.domain.repository.UsageRepository
import com.ogabassey.contactscleaner.platform.Logger
import com.ogabassey.contactscleaner.util.splitAndFilterNotBlank
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Shared KMP base implementation of [ContactRepository].
 *
 * Consolidates cross-platform contact classification, Room queries, cross-account
 * consolidation, WhatsApp accuracy batch operations, Safe List handling, and
 * scan summary aggregation so platform subclasses only own native provider I/O.
 */
abstract class BaseContactRepository(
    protected val contactDao: ContactDao,
    protected val junkDetector: JunkDetector,
    protected val duplicateDetector: DuplicateDetector,
    protected val formatDetector: FormatDetector,
    protected val sensitiveDetector: SensitiveDataDetector,
    protected val ignoredContactDao: IgnoredContactDao,
    protected val scanResultProvider: ScanResultProvider,
    protected val usageRepository: UsageRepository,
    protected val backupRepository: BackupRepository
) : ContactRepository {

    companion object {
        const val SQLITE_ID_QUERY_BATCH_SIZE = 500
        const val TRASH_SNAPSHOT_BATCH_SIZE = 100
        internal const val MAX_DISPLAY_NAME_LENGTH = 1000
        internal const val MAX_RAW_LIST_LENGTH = 10000
        private const val WHATSAPP_NUMBER_BATCH_SIZE = 1000
        private const val WHATSAPP_APPLY_BATCH_SIZE = 500
        private val EXTENSION_MARKER_REGEX =
            Regex("""(?:^|[\s)\d.-])(?:ext\.?|x)\s*\d""", RegexOption.IGNORE_CASE)
        private val CONTACT_DISPLAY_COMPARATOR =
            compareBy<Contact> { it.name.isNullOrBlank() }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name ?: "" }
                .thenBy { it.id }

        /** Returns true if the trimmed number starts with a prefix excluded from format normalization. */
        fun hasBlockedFormatPrefix(trimmed: String): Boolean {
            if (trimmed.isEmpty()) return true
            val firstChar = trimmed[0]
            if (firstChar == '+' || firstChar == '*' || firstChar == '#') return true
            return firstChar == '0' && trimmed.length > 1 && trimmed[1] == '0'
        }

        /**
         * Returns true if the number contains a dial pause (`,`), wait (`;`),
         * post-dial `#` extension (after index 0), or alphabetic extension (`ext` / `x` + digits).
         */
        fun hasDialPauseOrExtension(number: String): Boolean {
            if (number.isEmpty()) return false
            var hasAsciiLetter = false
            for (i in number.indices) {
                when (number[i]) {
                    ',', ';' -> return true
                    '#' -> if (i > 0) return true
                    in 'a'..'z', in 'A'..'Z' -> hasAsciiLetter = true
                }
            }
            return hasAsciiLetter && EXTENSION_MARKER_REGEX.containsMatchIn(number)
        }

        /** Returns true if the number is a candidate for format normalization. */
        fun isNormalizable(number: String): Boolean {
            // ⚡ Bolt Optimization: Use primitive Char checks instead of startsWith to avoid allocations
            if (number.isBlank()) return false
            val trimmed = number.trim()
            if (trimmed.length < 7) return false
            if (hasBlockedFormatPrefix(trimmed)) return false
            return !hasDialPauseOrExtension(trimmed)
        }

        internal fun encodeRawList(items: List<String>): String {
            if (items.isEmpty()) return ""
            val nonBlank = items.filter { it.isNotBlank() }
            if (nonBlank.isEmpty()) return ""
            if (nonBlank.size == 1) {
                val single = nonBlank[0]
                return if (',' in single) "$single\n" else single
            }
            return nonBlank.joinToString("\n")
        }

        internal fun decodeRawNumbers(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            if ('\n' in raw) {
                return raw.splitAndFilterNotBlank('\n')
            }
            if (',' !in raw) {
                return listOf(raw)
            }
            val parts = raw.split(',')
            val result = ArrayList<String>(parts.size)
            var pendingCommas = 0
            for (part in parts) {
                if (part.isBlank()) {
                    if (result.isNotEmpty()) {
                        pendingCommas++
                    }
                    continue
                }
                val trimmed = part.trim()
                val digitCount = trimmed.count { it.isDigit() }
                val prevDigits = if (result.isNotEmpty()) result.last().count { it.isDigit() } else 0
                val isDialPauseSuffix = result.isNotEmpty() &&
                    prevDigits >= 7 &&
                    !trimmed.startsWith('+') &&
                    (digitCount < 7 || '#' in trimmed || '*' in trimmed)
                if (isDialPauseSuffix) {
                    val separator = if (pendingCommas <= 1) "," else ",".repeat(pendingCommas)
                    result[result.lastIndex] = result.last() + separator + part
                } else {
                    result.add(part)
                }
                pendingCommas = 1
            }
            return result
        }

        internal fun decodeRawEmails(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            return if ('\n' in raw) {
                raw.splitAndFilterNotBlank('\n')
            } else {
                raw.splitAndFilterNotBlank(',')
            }
        }
    }

    protected open val logTag: String = "ContactRepository"
    protected open val defaultAccountLabel: String = "Local"

    protected abstract suspend fun rebuildLocalCacheFromProvider(): Boolean

    protected suspend fun getEntitiesByIdsChunked(ids: Collection<Long>): List<LocalContact> {
        if (ids.isEmpty()) return emptyList()
        return ids.distinct()
            .chunked(SQLITE_ID_QUERY_BATCH_SIZE)
            .flatMap { contactDao.getContactsByIds(it) }
    }

    protected suspend fun loadIgnoredIdsSet(): Set<Long> {
        val ignoredIdsStrings = ignoredContactDao.getAllIds()
        val ignoredIds = HashSet<Long>(ignoredIdsStrings.size)
        for (i in ignoredIdsStrings.indices) {
            val parsed = ignoredIdsStrings[i].toLongOrNull()
            if (parsed != null) ignoredIds.add(parsed)
        }
        return ignoredIds
    }

    protected suspend fun recordBackupSafely(
        contacts: List<Contact>,
        actionType: String,
        description: String
    ) {
        if (contacts.isEmpty()) return

        try {
            backupRepository.performBackup(
                contacts = contacts,
                actionType = actionType,
                description = description
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(logTag, "Backup failed after successful $actionType operation: ${e.message}")
        }
    }

    protected suspend fun trash(): List<Contact> =
        backupRepository.getAllSnapshots().first()
            .filter { it.actionType == "TRASH" }
            .flatMap { it.contacts }

    protected fun isValidEntity(entity: LocalContact): Boolean =
        entity.id > 0 &&
            (entity.displayName?.length ?: 0) <= MAX_DISPLAY_NAME_LENGTH &&
            entity.rawNumbers.length <= MAX_RAW_LIST_LENGTH &&
            entity.rawEmails.length <= MAX_RAW_LIST_LENGTH

    /**
     * Processes a single contact through sensitive, junk, format, and optional WhatsApp
     * cache detectors and returns a [LocalContact] entity ready for database insertion.
     */
    protected fun processContactToEntity(
        contact: Contact,
        ignoredIds: Set<Long>,
        checkProviderNormalizedDiff: Boolean,
        whatsAppPhoneNumbers: Set<String> = emptySet()
    ): LocalContact {
        val numbers = contact.numbers
        val primaryNumber = numbers.firstOrNull() ?: ""
        val trimmedPrimary = primaryNumber.trim()
        val isIgnored = ignoredIds.contains(contact.id)
        val isReadOnlyAccount = WhatsAppNameSyncPlanner.isReadOnlySyncedAccount(contact.accountType)
        val regionIso = formatDetector.getDefaultRegionIso()

        // Run Sensitive Data Detection (Safety Net)
        var isSensitive = false
        var sensitiveDesc: String? = null

        if (!isIgnored) {
            // 1. Scan Name
            val nameMatch = sensitiveDetector.analyze(contact.name ?: "", regionIso)
            if (nameMatch != null) {
                isSensitive = true
                sensitiveDesc = nameMatch.description
            }

            // 2. Scan All Numbers (if not already found sensitive in name)
            if (!isSensitive) {
                for (num in numbers) {
                    if (num.isNotBlank()) {
                        val match = sensitiveDetector.analyze(num, regionIso)
                        if (match != null) {
                            isSensitive = true
                            sensitiveDesc = match.description
                            break
                        }
                    }
                }
            }
        }

        // Run Junk Detection against RAW numbers so INVALID_CHAR is not masked by provider normalization,
        // and skip read-only messenger rows or contacts protected by Sensitive Shield / Safe List.
        val junkType = if (!isIgnored && !isSensitive && !isReadOnlyAccount) {
            resolveContactJunkType(contact.name, numbers)
        } else null

        // Format Issue Detection: only for editable, non-ignored, non-junk, non-sensitive contacts
        var isFormatIssue = false
        var detectedNormalized: String? = contact.normalizedNumber

        if (!isIgnored && !isReadOnlyAccount && junkType == null && !isSensitive) {
            // 1. Android provider-normalized diff check (raw differs from provider E.164)
            if (checkProviderNormalizedDiff &&
                trimmedPrimary.isNotEmpty() &&
                !hasBlockedFormatPrefix(trimmedPrimary) &&
                !hasDialPauseOrExtension(trimmedPrimary)
            ) {
                val normNum = contact.normalizedNumber?.trim()
                val providerShowsIntl = !normNum.isNullOrEmpty() && normNum[0] == '+'
                val providerDiffersFromRaw = normNum != trimmedPrimary
                if (providerShowsIntl && providerDiffersFromRaw) {
                    isFormatIssue = true
                }
            }

            // 2. Scan all numbers for missing '+' international format
            if (!isFormatIssue) {
                for (number in numbers) {
                    val trimmed = number.trim()
                    if (isNormalizable(trimmed)) {
                        val issue = formatDetector.analyze(trimmed)
                        if (issue != null) {
                            isFormatIssue = true
                            detectedNormalized = issue.normalizedNumber
                            break
                        }
                    }
                }
            }
        }

        val rawNumbersJoined = encodeRawList(numbers)
        val rawEmailsJoined = encodeRawList(contact.emails)
        val isOnWhatsApp = if (whatsAppPhoneNumbers.isNotEmpty()) {
            WhatsAppCacheMatcher.hasCachedWhatsAppNumber(
                rawNumbers = rawNumbersJoined,
                cachedNumbers = whatsAppPhoneNumbers,
                normalizedNumber = detectedNormalized,
                normalizer = { formatDetector.normalizeToE164(it) }
            )
        } else {
            contact.isWhatsApp
        }

        val initialMatchingKey = if (isIgnored || isReadOnlyAccount) {
            null
        } else {
            detectedNormalized?.trim()?.takeIf { it.isNotEmpty() }
                ?: contact.emails.firstOrNull { it.isNotBlank() }?.trim()?.lowercase()
        }

        return LocalContact(
            id = contact.id,
            displayName = contact.name,
            normalizedNumber = detectedNormalized,
            rawNumbers = rawNumbersJoined,
            rawEmails = rawEmailsJoined,
            isWhatsApp = isOnWhatsApp,
            isTelegram = contact.isTelegram,
            accountType = contact.accountType,
            accountName = contact.accountName,
            isJunk = junkType != null && !isSensitive, // Sensitive takes precedence over Junk
            junkType = junkType?.name,
            duplicateType = null,
            isFormatIssue = isFormatIssue,
            detectedRegion = if (isFormatIssue && detectedNormalized != null) {
                formatDetector.getRegionCode(detectedNormalized)
            } else null,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDesc,
            matchingKey = initialMatchingKey,
            platformUid = contact.platform_uid,
            lastSynced = Clock.System.now().toEpochMilliseconds()
        )
    }

    private fun resolveContactJunkType(name: String?, numbers: List<String>): JunkType? {
        if (numbers.size <= 1) {
            return junkDetector.getJunkType(name, numbers.firstOrNull() ?: "")
        }

        val nonBlankNumbers = numbers.filter { it.isNotBlank() }
        if (nonBlankNumbers.isEmpty()) {
            return junkDetector.getJunkType(name, "")
        }
        if (nonBlankNumbers.size == 1) {
            return junkDetector.getJunkType(name, nonBlankNumbers[0])
        }

        var firstNumberJunk: JunkType? = null
        for (number in nonBlankNumbers) {
            val detected = junkDetector.getJunkType(name, number) ?: return null
            if (detected.isNumberBasedJunk()) {
                if (firstNumberJunk == null) {
                    firstNumberJunk = detected
                }
            } else {
                return detected
            }
        }
        return firstNumberJunk
    }

    private fun JunkType.isNumberBasedJunk(): Boolean = when (this) {
        JunkType.SHORT_NUMBER,
        JunkType.LONG_NUMBER,
        JunkType.REPETITIVE_DIGITS,
        JunkType.INVALID_CHAR,
        JunkType.SUSPICIOUS_NUMBER -> true
        else -> false
    }

    protected fun LocalContact.toDomainContact(): Contact {
        val normalized = normalizedNumber
        return Contact(
            id = id,
            name = displayName,
            numbers = decodeRawNumbers(rawNumbers),
            emails = decodeRawEmails(rawEmails),
            normalizedNumber = normalized,
            isWhatsApp = isWhatsApp,
            isTelegram = isTelegram,
            isJunk = isJunk,
            junkType = junkType?.let { runCatching { JunkType.valueOf(it) }.getOrNull() },
            duplicateType = duplicateType?.let { runCatching { DuplicateType.valueOf(it) }.getOrNull() },
            accountType = accountType,
            accountName = accountName,
            platform_uid = platformUid,
            matchingKey = matchingKey,
            isSensitive = isSensitive,
            sensitiveDescription = sensitiveDescription,
            formatIssue = if (isFormatIssue && normalized != null) {
                FormatIssue(normalized, 0, detectedRegion ?: "", "")
            } else null
        )
    }

    override fun getContactsFlow(type: ContactType): Flow<List<Contact>> = flow {
        emit(getContactsSnapshotByType(type))
    }

    override fun supportsPaging(type: ContactType): Boolean =
        ContactPagerFactory.supportsPaging(type)

    override fun getContactsPager(type: ContactType): Flow<PagingData<Contact>> =
        ContactPagerFactory.create(contactDao, type) { it.toDomainContact() }

    override suspend fun countContactsByType(type: ContactType): Int = withContext(Dispatchers.IO) {
        ContactPagerFactory.countByType(contactDao, type)
    }

    override suspend fun getContactsAllSnapshot(): List<Contact> = withContext(Dispatchers.IO) {
        contactDao.getAllContacts().map { it.toDomainContact() }
    }

    override suspend fun getContactsSnapshotByIds(ids: List<Long>): List<Contact> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        getEntitiesByIdsChunked(ids).map { it.toDomainContact() }
    }

    override suspend fun getContactsSnapshotByType(type: ContactType): List<Contact> = withContext(Dispatchers.IO) {
        val entities = when (type) {
            ContactType.ALL -> contactDao.getAllContacts()
            ContactType.WHATSAPP -> contactDao.getWhatsAppContactsSnapshot()
            ContactType.TELEGRAM -> contactDao.getTelegramContactsSnapshot()
            ContactType.NON_WHATSAPP -> contactDao.getNonWhatsAppContactsSnapshot()
            ContactType.JUNK -> contactDao.getJunkContactsSnapshot()
            ContactType.JUNK_SUSPICIOUS -> emptyList()
            ContactType.DUPLICATE -> contactDao.getDuplicateContactsSnapshot()
            ContactType.FORMAT_ISSUE -> contactDao.getFormatIssueContactsSnapshot()
            ContactType.SENSITIVE -> contactDao.getSensitiveContactsSnapshot()
            // Granular Duplicates
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberContactsSnapshot()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailContactsSnapshot()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameContactsSnapshot()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameContactsSnapshot()
            ContactType.DUP_CROSS_ACCOUNT -> contactDao.getCrossAccountContactsSnapshot()
            // Granular Junk
            ContactType.JUNK_NO_NAME -> contactDao.getNoNameContactsSnapshot()
            ContactType.JUNK_NO_NUMBER -> contactDao.getNoNumberContactsSnapshot()
            ContactType.JUNK_INVALID_CHAR -> contactDao.getInvalidCharContactsSnapshot()
            ContactType.JUNK_LONG_NUMBER -> contactDao.getLongNumberContactsSnapshot()
            ContactType.JUNK_SHORT_NUMBER -> contactDao.getShortNumberContactsSnapshot()
            ContactType.JUNK_REPETITIVE -> contactDao.getRepetitiveNumberContactsSnapshot()
            ContactType.JUNK_SYMBOL -> contactDao.getSymbolNameContactsSnapshot()
            ContactType.JUNK_NUMERICAL_NAME -> contactDao.getNumericalNameContactsSnapshot()
            ContactType.JUNK_EMOJI_NAME -> contactDao.getEmojiNameContactsSnapshot()
            ContactType.JUNK_FANCY_FONT -> contactDao.getFancyFontNameContactsSnapshot()
            // Accounts
            ContactType.ACCOUNT -> contactDao.getAllContacts()
        }

        // ⚡ Bolt Optimization: Replace multiple passes (.map + .sortedBy) with single pass and Paging 3 sort parity
        val domainContacts = ArrayList<Contact>(entities.size)
        for (i in entities.indices) {
            domainContacts.add(entities[i].toDomainContact())
        }
        domainContacts.sortWith(CONTACT_DISPLAY_COMPARATOR)
        domainContacts
    }

    override suspend fun getDuplicateGroups(type: ContactType): List<DuplicateGroupSummary> {
        return when (type) {
            ContactType.DUPLICATE -> buildList {
                contactDao.getDuplicateNumberGroups().forEach { g ->
                    add(g.copy(groupKey = "${DuplicateType.NUMBER_MATCH.name}|${g.groupKey}"))
                }
                contactDao.getDuplicateEmailGroups().forEach { g ->
                    add(g.copy(groupKey = "${DuplicateType.EMAIL_MATCH.name}|${g.groupKey}"))
                }
                contactDao.getDuplicateNameGroups().forEach { g ->
                    add(g.copy(groupKey = "${DuplicateType.NAME_MATCH.name}|${g.groupKey}"))
                }
                contactDao.getSimilarNameGroups().forEach { g ->
                    add(g.copy(groupKey = "${DuplicateType.SIMILAR_NAME_MATCH.name}|${g.groupKey}"))
                }
            }
            ContactType.DUP_NUMBER -> contactDao.getDuplicateNumberGroups()
            ContactType.DUP_EMAIL -> contactDao.getDuplicateEmailGroups()
            ContactType.DUP_NAME -> contactDao.getDuplicateNameGroups()
            ContactType.DUP_SIMILAR_NAME -> contactDao.getSimilarNameGroups()
            else -> emptyList()
        }
    }

    override suspend fun getAccountGroups(): List<AccountGroupSummary> {
        return contactDao.getAccountGroups()
    }

    override suspend fun getContactsInGroup(key: String, type: ContactType): List<Contact> {
        val entities = when (type) {
            ContactType.DUPLICATE -> {
                val pipeIdx = key.indexOf('|')
                val colonIdx = if (pipeIdx < 0) key.indexOf(':') else -1
                val sepIdx = if (pipeIdx >= 0) pipeIdx else colonIdx
                val parsedType = if (sepIdx > 0) {
                    runCatching { DuplicateType.valueOf(key.substring(0, sepIdx)) }.getOrNull()
                } else null
                val rawKey = if (parsedType != null) key.substring(sepIdx + 1) else key
                when (parsedType) {
                    DuplicateType.NUMBER_MATCH -> contactDao.getContactsByNumberKey(rawKey)
                    DuplicateType.EMAIL_MATCH -> contactDao.getContactsByEmailKey(rawKey)
                    DuplicateType.NAME_MATCH -> contactDao.getContactsByNameKey(rawKey)
                    DuplicateType.SIMILAR_NAME_MATCH -> contactDao.getContactsBySimilarNameKey(rawKey)
                    null -> contactDao.getContactsByNumberKey(key)
                        .ifEmpty { contactDao.getContactsByEmailKey(key) }
                        .ifEmpty { contactDao.getContactsByNameKey(key) }
                        .ifEmpty { contactDao.getContactsBySimilarNameKey(key) }
                }
            }
            ContactType.DUP_NUMBER -> contactDao.getContactsByNumberKey(key)
            ContactType.DUP_EMAIL -> contactDao.getContactsByEmailKey(key)
            ContactType.DUP_NAME -> contactDao.getContactsByNameKey(key)
            ContactType.DUP_SIMILAR_NAME -> contactDao.getContactsBySimilarNameKey(key)
            else -> emptyList()
        }
        return entities.map { it.toDomainContact() }
    }

    override fun getAccountCount(): Flow<Int> = flow {
        emit(contactDao.countAccounts())
    }.flowOn(Dispatchers.IO)

    override suspend fun getCrossAccountContacts(): List<CrossAccountContact> {
        val allInstances = contactDao.getCrossAccountContactsSnapshot()

        // ⚡ Bolt Optimization: Replace multiple passes (.groupBy.filter.mapNotNull.sortedBy)
        // with a single-pass loop into a LinkedHashMap to eliminate intermediate allocations.
        val groups = LinkedHashMap<String, MutableList<LocalContact>>()
        for (instance in allInstances) {
            val key = instance.matchingKey
            if (!key.isNullOrBlank()) {
                groups.getOrPut(key) { ArrayList() }.add(instance)
            }
        }

        val result = ArrayList<CrossAccountContact>(groups.size)
        for ((key, instances) in groups) {
            if (instances.isNotEmpty()) {
                val first = instances.first()
                val accounts = ArrayList<AccountInstance>(instances.size)
                for (instance in instances) {
                    accounts.add(
                        AccountInstance(
                            contactId = instance.id,
                            accountType = instance.accountType,
                            accountName = instance.accountName,
                            displayLabel = getAccountDisplayLabel(instance.accountType, instance.accountName)
                        )
                    )
                }

                result.add(
                    CrossAccountContact(
                        name = first.displayName,
                        matchingKey = key,
                        primaryNumber = decodeRawNumbers(first.rawNumbers).firstOrNull(),
                        primaryEmail = decodeRawEmails(first.rawEmails).firstOrNull(),
                        accounts = accounts
                    )
                )
            }
        }

        result.sortBy { it.name ?: "" }
        return result
    }

    override suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<Contact> {
        return contactDao.getContactInstancesByMatchingKey(matchingKey).map { it.toDomainContact() }
    }

    override suspend fun consolidateContactToAccount(
        matchingKey: String,
        keepAccountType: String?,
        keepAccountName: String?
    ): Boolean {
        val instances = contactDao.getContactInstancesByMatchingKey(matchingKey)
        if (instances.size < 2) return false

        val keep = instances.filter { it.accountType == keepAccountType && it.accountName == keepAccountName }
        if (keep.isEmpty()) return false
        return deleteContactsByIds(instances.filterNot { it in keep }.map { it.id })
    }

    override suspend fun consolidateContactsToAccount(
        matchingKeys: List<String>,
        keepAccountType: String?,
        keepAccountName: String?
    ): Flow<CleanupStatus> = flow {
        val distinctKeys = matchingKeys.distinct()
        if (distinctKeys.isEmpty()) {
            emit(CleanupStatus.Success("No contacts to consolidate"))
            return@flow
        }

        val allRemovableIds = LinkedHashSet<Long>()
        var eligibleGroupCount = 0

        distinctKeys.forEachIndexed { index, key ->
            val instances = contactDao.getContactInstancesByMatchingKey(key)
            if (instances.size >= 2) {
                val keep = instances.filter { it.accountType == keepAccountType && it.accountName == keepAccountName }
                if (keep.isNotEmpty()) {
                    val removable = instances.filterNot { it in keep }.map { it.id }
                    if (removable.isNotEmpty()) {
                        allRemovableIds.addAll(removable)
                        eligibleGroupCount++
                    }
                }
            }
            val progress = ((index + 1).toFloat() / distinctKeys.size.toFloat()) * 0.5f
            emit(CleanupStatus.Progress(progress, "Inspecting ${index + 1} of ${distinctKeys.size}"))
        }

        if (allRemovableIds.isEmpty()) {
            updateScanResultSummary()
            emit(CleanupStatus.Error("No eligible copies found for the selected account"))
            return@flow
        }

        emit(CleanupStatus.Progress(0.75f, "Consolidating $eligibleGroupCount contacts..."))
        val moved = deleteContactsByIds(allRemovableIds.toList())
        updateScanResultSummary()

        when {
            !moved -> emit(CleanupStatus.Error("Failed to consolidate contacts. Check for linked cards and scan again."))
            eligibleGroupCount == distinctKeys.size -> emit(CleanupStatus.Success("Moved copies of $eligibleGroupCount contacts to Trash"))
            else -> emit(CleanupStatus.Partial("Moved copies of $eligibleGroupCount of ${distinctKeys.size} contacts to Trash"))
        }
    }

    override suspend fun getUniquePhoneNumbersForWhatsAppAccuracy(): List<String> = withContext(Dispatchers.Default) {
        val numbers = LinkedHashSet<String>()
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(WHATSAPP_NUMBER_BATCH_SIZE, offset)
            if (batch.isEmpty()) break
            numbers.addAll(
                WhatsAppAccuracyMatcher.extractUniquePhoneNumbers(batch) { raw ->
                    formatDetector.normalizeToE164(raw)
                }
            )
            offset += WHATSAPP_NUMBER_BATCH_SIZE
        }

        numbers.toList()
    }

    override suspend fun getDeltaPhoneNumbersForWhatsAppAccuracy(
        alreadyVerifiedDigits: Set<String>
    ): List<String> = withContext(Dispatchers.Default) {
        val numbers = LinkedHashSet<String>()
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(WHATSAPP_NUMBER_BATCH_SIZE, offset)
            if (batch.isEmpty()) break
            numbers.addAll(
                WhatsAppAccuracyMatcher.extractDeltaPhoneNumbersForFastCheck(
                    contacts = batch,
                    alreadyVerifiedDigits = alreadyVerifiedDigits
                ) { raw ->
                    formatDetector.normalizeToE164(raw)
                }
            )
            offset += WHATSAPP_NUMBER_BATCH_SIZE
        }

        numbers.toList()
    }

    override suspend fun applyWhatsAppAccuracyResults(results: Map<String, Boolean>): Int = withContext(Dispatchers.Default) {
        if (results.isEmpty()) return@withContext 0

        val normalizedResults = WhatsAppAccuracyMatcher.normalizeResults(results)
        if (normalizedResults.isEmpty()) return@withContext 0

        var updatedCount = 0
        val totalContacts = contactDao.countTotal()
        var offset = 0

        while (offset < totalContacts) {
            val batch = contactDao.getContactsBatch(WHATSAPP_APPLY_BATCH_SIZE, offset)
            if (batch.isEmpty()) break

            val updatedBatch = WhatsAppAccuracyMatcher
                .applyResults(
                    contacts = batch,
                    results = normalizedResults,
                    normalizer = { formatDetector.normalizeToE164(it) },
                    preserveExistingWhatsAppOnUnnormalizedLocal = true
                )
                .filterIndexed { index, updated -> updated.isWhatsApp != batch[index].isWhatsApp }

            if (updatedBatch.isNotEmpty()) {
                contactDao.insertContacts(updatedBatch)
                updatedCount += updatedBatch.size
            }

            offset += WHATSAPP_APPLY_BATCH_SIZE
        }

        updateScanResultSummary()
        updatedCount
    }

    override suspend fun ignoreContact(id: String, displayName: String, reason: String): Boolean {
        val longId = id.toLongOrNull() ?: return false
        ignoredContactDao.insert(
            IgnoredContact(
                id = id,
                displayName = displayName,
                reason = reason,
                timestamp = Clock.System.now().toEpochMilliseconds()
            )
        )
        contactDao.clearAllIssueFlagsForIgnored(longId)
        updateScanResultSummary()
        return true
    }

    override suspend fun unignoreContact(id: String): Boolean {
        ignoredContactDao.delete(id)
        return rebuildLocalCacheFromProvider()
    }

    override fun getIgnoredContacts(): Flow<List<IgnoredContact>> {
        return ignoredContactDao.getAll()
    }

    override suspend fun updateScanResultSummary() = withContext(Dispatchers.IO) {
        Logger.d(logTag, "Updating ScanResult Summary from DB (optimized single query)...")

        // 2026 Best Practice: Use consolidated getScanStats() query instead of 23+ separate queries
        val stats = contactDao.getScanStats()

        if (stats.total == 0) {
            scanResultProvider.scanResult = null
            return@withContext
        }

        scanResultProvider.scanResult = ScanResult(
            total = stats.total,
            rawCount = usageRepository.rawScannedCount.first(),
            whatsAppCount = stats.whatsAppCount,
            telegramCount = stats.telegramCount,
            nonWhatsAppCount = stats.nonWhatsAppCount,
            junkCount = stats.junkCount,
            duplicateCount = stats.duplicateCount,
            noNameCount = stats.noNameCount,
            noNumberCount = stats.noNumberCount,
            emailDuplicateCount = stats.duplicateEmailCount,
            numberDuplicateCount = stats.duplicateNumberCount,
            nameDuplicateCount = stats.duplicateNameCount,
            accountCount = stats.accountCount,
            similarNameCount = stats.similarNameCount,
            invalidCharCount = stats.invalidCharCount,
            longNumberCount = stats.longNumberCount,
            shortNumberCount = stats.shortNumberCount,
            repetitiveNumberCount = stats.repetitiveNumberCount,
            symbolNameCount = stats.symbolNameCount,
            numericalNameCount = stats.numericalNameCount,
            emojiNameCount = stats.emojiNameCount,
            fancyFontCount = stats.fancyFontCount,
            formatIssueCount = stats.formatIssueCount,
            sensitiveCount = stats.sensitiveCount,
            crossAccountDuplicateCount = stats.crossAccountCount
        )
    }

    override suspend fun deleteContacts(contacts: List<Contact>): Result<Unit> =
        if (deleteContactsByIds(contacts.map { it.id })) Result.success(Unit)
        else Result.failure(IllegalStateException("Could not move to Trash. Scan again."))

    override suspend fun refreshAfterTrash(): Boolean = rebuildLocalCacheFromProvider()

    protected fun getAccountDisplayLabel(accountType: String?, accountName: String? = null): String {
        return when {
            accountType == null || accountType.isEmpty() -> defaultAccountLabel
            accountType.contains("google", ignoreCase = true) -> {
                // Show actual email address for Gmail accounts to distinguish between multiple accounts
                accountName?.takeIf { it.contains("@") } ?: "Gmail"
            }
            accountType.contains("icloud", ignoreCase = true) -> "iCloud"
            accountType.contains("exchange", ignoreCase = true) -> "Exchange"
            accountType.contains("yahoo", ignoreCase = true) -> "Yahoo"
            accountType.contains("outlook", ignoreCase = true) -> "Outlook"
            else -> accountType.substringAfterLast(".").replaceFirstChar { it.uppercase() }
        }
    }
}
