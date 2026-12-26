
package com.ogabassey.contactscleaner.data.source
import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.extractDigitsAndPlus


import com.ogabassey.contactscleaner.platform.Logger

import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import platform.Contacts.*
import platform.Foundation.NSError
import platform.Foundation.NSString
import platform.Foundation.create

private const val CN_AUTHORIZATION_STATUS_LIMITED = 4L

/**
 * Deterministic 63-bit positive FNV-1a contact ID derived from an iOS CNContact identifier.
 * Eliminates 31-bit String.hashCode() birthday collisions across 50k+ contacts.
 */
internal fun stableContactId(identifier: String): Long {
    var hash = -3750763034362895579L // FNV-1a 64-bit offset basis (0xcbf29ce484222325)
    for (i in identifier.indices) {
        hash = hash xor identifier[i].code.toLong()
        hash *= 1099511628211L // FNV-1a 64-bit prime
    }
    return (hash ushr 1).coerceAtLeast(1L)
}

/**
 * Legacy 31-bit positive contact ID used prior to FNV-1a 63-bit ID migration.
 */
internal fun legacyIosContactId(identifier: String): Long =
    identifier.hashCode().toLong().let { if (it < 0) -it else it }

/**
 * iOS contacts data source using CNContactStore.
 *
 * 2026 KMP Best Practice: Platform-specific data source for iOS.
 */
@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
class IosContactsSource {
    private val contactStore = CNContactStore()

    companion object {
        private const val MAX_IOS_BATCH_SIZE = 200

        internal fun stableContactId(identifier: String): Long =
            com.ogabassey.contactscleaner.data.source.stableContactId(identifier)

        internal fun legacyIosContactId(identifier: String): Long =
            com.ogabassey.contactscleaner.data.source.legacyIosContactId(identifier)

        /**
         * Null-safe bridge for Objective-C NSString properties annotated `nonnull` in Apple headers
         * (such as `CNContainer.name`, `CNGroup.name`, `CNInstantMessageAddress.service`, or `CNContact`
         * fields) that can still return `nil` at runtime on unnamed local containers or sparse records.
         */
        internal fun objcStringOrEmpty(raw: Any?): String = (raw as? String) ?: ""
    }

    private data class PendingContactMutation(
        val original: CNContact,
        val applyMutation: (CNMutableContact) -> Unit
    )

    private val contactKeysToFetch = listOf(
        CNContactIdentifierKey,
        CNContactNamePrefixKey,
        CNContactGivenNameKey,
        CNContactMiddleNameKey,
        CNContactFamilyNameKey,
        CNContactNameSuffixKey,
        CNContactNicknameKey,
        CNContactOrganizationNameKey,
        CNContactPhoneNumbersKey,
        CNContactEmailAddressesKey,
        CNContactInstantMessageAddressesKey
    )

    private fun sanitizePlatformUid(platformUid: String): String {
        return when {
            platformUid.isBlank() -> "<empty>"
            platformUid.length <= 8 -> "<redacted>"
            else -> "${platformUid.take(4)}...${platformUid.takeLast(4)}"
        }
    }

    /**
     * Request contacts permission from the user using a blocking call.
     * This will trigger the iOS permission dialog if needed.
     */
    suspend fun requestContactsPermission(): Boolean = suspendCancellableCoroutine { continuation ->
        contactStore.requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { granted, error ->
            if (error != null) {
                Logger.d("Logger", "Permission request error: ${error.localizedDescription}")
            }
            // Check if continuation is still active before resuming (prevents crash if cancelled)
            if (continuation.isActive) {
                continuation.resume(granted)
            }
        }
    }

    private suspend fun ensureReadPermission(): Boolean {
        val status = CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)
        if (status == CNAuthorizationStatusAuthorized || status == CN_AUTHORIZATION_STATUS_LIMITED) {
            return true
        }
        return when (status) {
            CNAuthorizationStatusNotDetermined -> requestContactsPermission()
            else -> {
                Logger.d("Logger", "Contacts read permission not granted (status: $status)")
                false
            }
        }
    }

    /**
     * 2026 Best Practice: Check permission before write operations.
     * Supports iOS 18+ CNAuthorizationStatusLimited (4) partial contact access.
     * Returns false if permission not granted, preventing silent failures.
     */
    private suspend fun ensureWritePermission(): Boolean {
        val status = CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)
        if (status == CNAuthorizationStatusAuthorized || status == CN_AUTHORIZATION_STATUS_LIMITED) {
            return true
        }
        return when (status) {
            CNAuthorizationStatusNotDetermined -> requestContactsPermission()
            else -> {
                Logger.d("Logger", "Contacts write permission not granted (status: $status)")
                false
            }
        }
    }

    /**
     * Fetch all contacts from the iOS Contacts database.
     * Will request permission if needed.
     */
    suspend fun getAllContacts(): List<Contact> = withContext(Dispatchers.IO) {
        val contacts = mutableListOf<Contact>()

        // Request permission first (iOS will show dialog if not yet determined)
        val hasPermission = ensureReadPermission()
        if (!hasPermission) {
            error("Contacts permission is required to refresh")
        }

        try {
            // Maxwell's 2026 Best Practice: Fetch by Container
            // Instead of one big fetch, we iterate containers to know the SOURCE of each contact.
            
            val containers = mutableListOf<CNContainer>()
            memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                // Fetch all containers (iCloud, Gmail, Local, Exchange, etc.)
                val fetchedContainers = contactStore.containersMatchingPredicate(null, errorPtr.ptr)
                
                fetchedContainers?.forEach {
                    (it as? CNContainer)?.let { container -> containers.add(container) }
                }

                if (errorPtr.value != null) {
                    error("Cannot read all contact containers")
                }
            }

            val seenIdentifiers = HashSet<String>()

            // Iterate each container and fetch its raw non-unified contacts
            for (container in containers) {
                val containerId = objcStringOrEmpty(container.identifier)
                if (containerId.isEmpty()) continue
                // Determine Account Name & Type from Container (CNContainer.name can be nil at runtime!)
                val rawContainerName = objcStringOrEmpty(container.name).trim()
                val accountType = when (container.type) {
                    CNContainerTypeExchange -> "Exchange"
                    CNContainerTypeCardDAV -> "CardDAV" // Likely Gmail/Yahoo
                    CNContainerTypeLocal -> "Local"
                    else -> "iCloud" // Default assumption for unclassified remote
                }
                val safeAccountName = rawContainerName.ifEmpty {
                    when (container.type) {
                        CNContainerTypeLocal -> "On My iPhone"
                        CNContainerTypeExchange -> "Exchange"
                        CNContainerTypeCardDAV -> "CardDAV"
                        else -> "iCloud"
                    }
                }

                // Refine CardDAV/Exchange names if possible (e.g. from container name)
                val lowerAccountName = safeAccountName.lowercase()
                val refinedAccountType = when {
                    lowerAccountName.contains("gmail") -> "com.google"
                    lowerAccountName.contains("icloud") -> "com.apple.icloud"
                    lowerAccountName.contains("whatsapp") -> "com.whatsapp"
                    lowerAccountName.contains("telegram") -> "org.telegram"
                    else -> accountType
                }

                val predicate = CNContact.predicateForContactsInContainerWithIdentifier(containerId)
                val request = CNContactFetchRequest(keysToFetch = contactKeysToFetch)
                request.predicate = predicate
                request.unifyResults = false

                memScoped {
                    val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                    contactStore.enumerateContactsWithFetchRequest(
                        request,
                        error = errorPtr.ptr
                    ) { cnContact, _ ->
                        cnContact?.let {
                            val uid = objcStringOrEmpty(it.identifier)
                            if (uid.isNotEmpty() && seenIdentifiers.add(uid)) {
                                val contact = cnContactToContact(it, refinedAccountType, safeAccountName)
                                contacts.add(contact)
                            }
                        }
                    }

                    if (errorPtr.value != null) {
                        error("Incomplete contact read")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw e
        }

        contacts
    }

    /**
     * Convert a CNContact to our domain Contact model.
     */
    /**
     * Convert a CNContact to our domain Contact model.
     */
    private fun cnContactToContact(
        cnContact: CNContact,
        accountType: String,
        accountName: String
    ): Contact {
        val identifier = objcStringOrEmpty(cnContact.identifier)
        val namePrefix = objcStringOrEmpty(cnContact.namePrefix)
        val givenName = objcStringOrEmpty(cnContact.givenName)
        val middleName = objcStringOrEmpty(cnContact.middleName)
        val familyName = objcStringOrEmpty(cnContact.familyName)
        val nameSuffix = objcStringOrEmpty(cnContact.nameSuffix)
        val organizationName = objcStringOrEmpty(cnContact.organizationName)
        val nickname = objcStringOrEmpty(cnContact.nickname)
        val displayName = buildDisplayName(
            namePrefix = namePrefix,
            givenName = givenName,
            middleName = middleName,
            familyName = familyName,
            nameSuffix = nameSuffix,
            organizationName = organizationName,
            nickname = nickname
        )

        // WhatsApp/Telegram Detection - check multiple sources
        var isWhatsApp = false
        var isTelegram = false

        // 1. Check account type/name from container (passed as parameters)
        val accountLower = accountType.lowercase()
        val accountNameLower = accountName.lowercase()
        if (accountLower.contains("whatsapp") || accountNameLower.contains("whatsapp")) {
            isWhatsApp = true
        }
        if (accountLower.contains("telegram") || accountNameLower.contains("telegram")) {
            isTelegram = true
        }

        // Extract phone numbers AND check labels for WhatsApp/Telegram
        val phoneNumbers = mutableListOf<String>()
        @Suppress("UNCHECKED_CAST")
        val cnPhoneNumbers = cnContact.phoneNumbers as? List<CNLabeledValue> ?: emptyList()
        for (labeledValue in cnPhoneNumbers) {
            val phoneNumber = labeledValue.value as? CNPhoneNumber
            objcStringOrEmpty(phoneNumber?.stringValue).takeIf { it.isNotBlank() }?.let { phoneNumbers.add(it) }

            // 2. Check phone number labels for WhatsApp/Telegram
            val label = objcStringOrEmpty(labeledValue.label).lowercase()
            if (label.contains("whatsapp")) isWhatsApp = true
            if (label.contains("telegram")) isTelegram = true
        }

        // Extract emails - value is NSString, convert to Kotlin String
        val emails = mutableListOf<String>()
        @Suppress("UNCHECKED_CAST")
        val cnEmails = cnContact.emailAddresses as? List<CNLabeledValue> ?: emptyList()
        for (labeledValue in cnEmails) {
            // NSString.toString() converts to Kotlin String
            labeledValue.value?.toString()?.takeIf { it.isNotBlank() }?.let { emails.add(it) }
        }

        // 3. Check Instant Message Addresses
        @Suppress("UNCHECKED_CAST")
        val imAddresses = cnContact.instantMessageAddresses as? List<CNLabeledValue> ?: emptyList()
        for (im in imAddresses) {
            val value = im.value as? CNInstantMessageAddress ?: continue
            val service = objcStringOrEmpty(value.service).lowercase()
            val imLabel = objcStringOrEmpty(im.label).lowercase()
            if (service.contains("whatsapp") || imLabel.contains("whatsapp")) isWhatsApp = true
            if (service.contains("telegram") || imLabel.contains("telegram")) isTelegram = true
        }

        // 4. Check organization name (some synced contacts have app name as org)
        val orgName = organizationName.lowercase()
        if (orgName.contains("whatsapp")) isWhatsApp = true
        if (orgName.contains("telegram")) isTelegram = true

        // Deterministic 63-bit positive ID from the CNContact identifier
        val numericId = stableContactId(identifier)

        return Contact(
            id = numericId,
            name = displayName,
            numbers = phoneNumbers,
            emails = emails,
            normalizedNumber = phoneNumbers.firstOrNull()?.normalizePhoneNumber(),
            isWhatsApp = isWhatsApp,
            isTelegram = isTelegram,
            isJunk = false,
            junkType = null,
            duplicateType = null,
            accountType = accountType,
            accountName = accountName,
            platform_uid = identifier,
            isSensitive = false,
            sensitiveDescription = null,
            formatIssue = null
        )
    }

    private fun buildDisplayName(
        namePrefix: String,
        givenName: String,
        middleName: String,
        familyName: String,
        nameSuffix: String,
        organizationName: String,
        nickname: String
    ): String {
        val personalName = listOf(namePrefix, givenName, middleName, familyName, nameSuffix)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
            .trimStart('/')
            .trim()
        if (personalName.isNotEmpty()) return personalName

        val org = organizationName.trim().trimStart('/').trim()
        if (org.isNotEmpty()) return org

        return nickname.trim().trimStart('/').trim()
    }

    private fun fetchContactsForWriteChunked(
        uids: Collection<String>,
        keysToFetch: List<*>,
        allowUnifiedFallback: Boolean = true
    ): List<CNContact>? {
        if (uids.isEmpty()) return emptyList()
        val results = ArrayList<CNContact>(uids.size)
        val seen = HashSet<String>(uids.size)

        for (chunk in uids.distinct().chunked(MAX_IOS_BATCH_SIZE)) {
            val chunkOk = memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val request = CNContactFetchRequest(keysToFetch = keysToFetch)
                request.predicate = CNContact.predicateForContactsWithIdentifiers(chunk)
                request.unifyResults = false

                contactStore.enumerateContactsWithFetchRequest(request, error = errorPtr.ptr) { card, _ ->
                    if (card != null && seen.add(card.identifier)) {
                        results.add(card)
                    }
                }
                if (errorPtr.value != null) {
                    Logger.e("IosContactsSource", "Error fetching contacts chunk: ${errorPtr.value?.localizedDescription}")
                    return@memScoped false
                }

                if (allowUnifiedFallback) {
                    val missing = chunk.filterNot { it in seen }
                    if (missing.isNotEmpty()) {
                        val fallbackErrPtr = alloc<ObjCObjectVar<NSError?>>()
                        val unifiedFetched = contactStore.unifiedContactsMatchingPredicate(
                            CNContact.predicateForContactsWithIdentifiers(missing),
                            keysToFetch = keysToFetch,
                            error = fallbackErrPtr.ptr
                        )
                        if (fallbackErrPtr.value == null) {
                            unifiedFetched?.forEach { obj ->
                                val cn = obj as? CNContact ?: return@forEach
                                if (seen.add(cn.identifier)) {
                                    results.add(cn)
                                }
                            }
                        }
                    }
                }
                true
            }
            if (!chunkOk) return null
        }
        return results
    }

    private fun fetchSingleContactForWrite(
        platformUid: String,
        keysToFetch: List<*>
    ): CNContact? {
        return fetchContactsForWriteChunked(
            uids = listOf(platformUid),
            keysToFetch = keysToFetch,
            allowUnifiedFallback = true
        )?.firstOrNull()
    }

    private fun executeBatchedMutations(
        mutations: List<PendingContactMutation>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Int {
        if (mutations.isEmpty()) return 0
        var savedCount = 0

        for (chunk in mutations.chunked(MAX_IOS_BATCH_SIZE)) {
            savedCount += executeBatchedMutationsDetailed(chunk, onBatchCommitted).size
        }
        return savedCount
    }

    private fun executeBatchedMutationsDetailed(
        mutations: List<PendingContactMutation>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Set<String> {
        if (mutations.isEmpty()) return emptySet()
        val savedUids = LinkedHashSet<String>()

        for (chunk in mutations.chunked(MAX_IOS_BATCH_SIZE)) {
            val batchSaved = memScoped {
                val saveRequest = CNSaveRequest()
                var addedInChunk = 0
                for (mutation in chunk) {
                    val mutable = mutation.original.mutableCopy() as? CNMutableContact ?: continue
                    mutation.applyMutation(mutable)
                    saveRequest.updateContact(mutable)
                    addedInChunk++
                }
                if (addedInChunk != chunk.size || addedInChunk == 0) return@memScoped false
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val ok = contactStore.executeSaveRequest(saveRequest, error = errorPtr.ptr)
                ok && errorPtr.value == null
            }

            if (batchSaved) {
                for (mutation in chunk) {
                    savedUids.add(mutation.original.identifier)
                }
                onBatchCommitted(chunk.size)
            } else {
                // Per-contact fallback so a single read-only container contact does not abort the batch
                for (mutation in chunk) {
                    val singleSaved = memScoped {
                        val mutable = mutation.original.mutableCopy() as? CNMutableContact ?: return@memScoped false
                        mutation.applyMutation(mutable)
                        val singleReq = CNSaveRequest()
                        singleReq.updateContact(mutable)
                        val errPtr = alloc<ObjCObjectVar<NSError?>>()
                        val ok = contactStore.executeSaveRequest(singleReq, error = errPtr.ptr)
                        if (!ok || errPtr.value != null) {
                            Logger.w(
                                "IosContactsSource",
                                "Per-contact save skipped (likely read-only container): ${errPtr.value?.localizedDescription}"
                            )
                            false
                        } else {
                            true
                        }
                    }
                    if (singleSaved) {
                        savedUids.add(mutation.original.identifier)
                        onBatchCommitted(1)
                    }
                }
            }
        }
        return savedUids
    }

    /**
     * Delete contacts by their identifiers.
     */
    suspend fun deleteContacts(cards: List<Contact>): Boolean = withContext(Dispatchers.IO) {
        val uids = cards.mapNotNull { it.platform_uid }
        if (uids.isEmpty() || uids.distinct().size != cards.size) return@withContext false

        // 2026 Best Practice: Check permission before write operations
        if (!ensureWritePermission()) return@withContext false

        try {
            val byUid = cards.associateBy { it.platform_uid }
            val originals = fetchContactsForWriteChunked(
                uids = uids,
                keysToFetch = contactKeysToFetch,
                allowUnifiedFallback = false
            ) ?: return@withContext false

            if (originals.size != uids.size || originals.map { it.identifier }.toSet() != uids.toSet()) {
                return@withContext false
            }

            for (cnContact in originals) {
                val old = byUid[cnContact.identifier] ?: return@withContext false
                val live = cnContactToContact(cnContact, "Local", "Device")
                if (old.name != live.name || old.numbers != live.numbers || old.emails != live.emails) {
                    return@withContext false
                }
            }

            for (chunk in originals.chunked(MAX_IOS_BATCH_SIZE)) {
                val chunkDeleted = memScoped {
                    val saveRequest = CNSaveRequest()
                    for (cnContact in chunk) {
                        val mutable = cnContact.mutableCopy() as? CNMutableContact ?: return@memScoped false
                        saveRequest.deleteContact(mutable)
                    }
                    val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                    val ok = contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)
                    if (!ok || saveErrorPtr.value != null) {
                        Logger.e("Logger", "Error saving delete request: ${saveErrorPtr.value?.localizedDescription}")
                        false
                    } else {
                        true
                    }
                }
                if (!chunkDeleted) return@withContext false
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error deleting contacts: ${e.message}")
            false
        }
    }

    /**
     * Get contact count.
     */
    suspend fun getContactCount(): Int = withContext(Dispatchers.IO) {
        var count = 0
        val keysToFetch = listOf(CNContactIdentifierKey)
        val request = CNContactFetchRequest(keysToFetch = keysToFetch)

        try {
            memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                contactStore.enumerateContactsWithFetchRequest(
                    request,
                    error = errorPtr.ptr
                ) { _, _ ->
                    count++
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error counting contacts: ${e.message}")
        }

        count
    }

    /**
     * Restore contacts (add new contacts).
     */
    suspend fun restoreContacts(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        return insertContactsDetailed(contacts) == contacts.size
    }

    /**
     * Insert contacts in batches with per-contact fallback and return the exact number of
     * contacts committed to CNContactStore (or 0 if none were committed).
     */
    suspend fun insertContactsDetailed(contacts: List<Contact>): Int = withContext(Dispatchers.IO) {
        if (contacts.isEmpty()) return@withContext 0
        // 2026 Best Practice: Check permission before write operations
        if (!ensureWritePermission()) return@withContext 0

        fun buildNewMutableContact(contact: Contact): CNMutableContact {
            return CNMutableContact().apply {
                contact.name?.trim()?.takeIf { it.isNotEmpty() }?.let { name ->
                    val parts = name.split(Regex("\\s+"), limit = 2)
                    setGivenName(parts.getOrNull(0) ?: "")
                    setFamilyName(parts.getOrNull(1) ?: "")
                }

                val phoneNumbers = contact.numbers.mapNotNull { number ->
                    val trimmed = number.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val phoneNumber = CNPhoneNumber.phoneNumberWithStringValue(stringValue = trimmed)
                    CNLabeledValue.labeledValueWithLabel(
                        label = CNLabelPhoneNumberMobile,
                        value = phoneNumber
                    )
                }
                setPhoneNumbers(phoneNumbers)

                val emailAddresses = contact.emails.mapNotNull { email ->
                    val trimmed = email.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    CNLabeledValue.labeledValueWithLabel(
                        label = CNLabelHome,
                        value = NSString.create(string = trimmed)
                    )
                }
                setEmailAddresses(emailAddresses)
            }
        }

        var savedCount = 0
        try {
            for (chunk in contacts.chunked(MAX_IOS_BATCH_SIZE)) {
                val batchSaved = memScoped {
                    val saveRequest = CNSaveRequest()
                    for (contact in chunk) {
                        saveRequest.addContact(buildNewMutableContact(contact), toContainerWithIdentifier = null)
                    }
                    val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                    val saved = contactStore.executeSaveRequest(saveRequest, error = errorPtr.ptr)
                    saved && errorPtr.value == null
                }
                if (batchSaved) {
                    savedCount += chunk.size
                } else {
                    for (contact in chunk) {
                        val singleSaved = memScoped {
                            val singleReq = CNSaveRequest()
                            singleReq.addContact(buildNewMutableContact(contact), toContainerWithIdentifier = null)
                            val errPtr = alloc<ObjCObjectVar<NSError?>>()
                            val saved = contactStore.executeSaveRequest(singleReq, error = errPtr.ptr)
                            if (!saved || errPtr.value != null) {
                                Logger.e("Logger", "Error saving single contact: ${errPtr.value?.localizedDescription}")
                                false
                            } else {
                                true
                            }
                        }
                        if (singleSaved) savedCount++
                    }
                }
            }
            savedCount
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error restoring contacts: ${e.message}")
            savedCount
        }
    }

    /**
     * Update a contact's phone number.
     *
     * @param platformUid iOS CNContact identifier
     * @param newNumber New phone number to set
     */
    suspend fun updateContactNumber(platformUid: String, newNumber: String): Boolean = withContext(Dispatchers.IO) {
        // 2026 Best Practice: Check permission before write operations
        if (!ensureWritePermission()) return@withContext false

        try {
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactPhoneNumbersKey
            )

            val cnContact = fetchSingleContactForWrite(platformUid, keysToFetch)
            if (cnContact == null) {
                Logger.d("IosContactsSource", "Contact not found for update request: ${sanitizePlatformUid(platformUid)}")
                return@withContext false
            }

            // 2026 Fix: Extract result from memScoped to ensure proper propagation
            val success = memScoped {
                val mutableContact = cnContact.mutableCopy() as? CNMutableContact
                    ?: return@memScoped false

                // Update the first phone number
                val newPhoneNumbers = mutableListOf<Any?>()
                val newLabeledValue = CNLabeledValue.labeledValueWithLabel(
                    label = CNLabelPhoneNumberMobile,
                    value = CNPhoneNumber.phoneNumberWithStringValue(stringValue = newNumber)
                )
                newPhoneNumbers.add(newLabeledValue)

                // Keep other numbers
                @Suppress("UNCHECKED_CAST")
                val existingNumbers = cnContact.phoneNumbers as? List<CNLabeledValue> ?: emptyList()
                if (existingNumbers.size > 1) {
                    newPhoneNumbers.addAll(existingNumbers.drop(1))
                }

                mutableContact.setPhoneNumbers(newPhoneNumbers)

                val saveRequest = CNSaveRequest()
                saveRequest.updateContact(mutableContact)

                val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)

                saved && saveErrorPtr.value == null
            }
            success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error updating contact: ${e.message}")
            false
        }
    }

    /**
     * Normalize ALL phone numbers on a contact.
     * For each number, calls [normalizer] with the raw string value.
     * If [normalizer] returns a non-null value, the number is replaced (preserving its original label).
     * If [normalizer] returns null, the number is kept as-is.
     *
     * @param platformUid iOS CNContact identifier
     * @param normalizer Function that returns the normalized number, or null to keep original
     * @return true if the contact was updated successfully
     */
    suspend fun normalizeAllNumbers(
        platformUid: String,
        normalizer: (String) -> String?
    ): Boolean = withContext(Dispatchers.IO) {
        if (!ensureWritePermission()) return@withContext false

        try {
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactPhoneNumbersKey
            )

            val cnContact = fetchSingleContactForWrite(platformUid, keysToFetch)
            if (cnContact == null) {
                Logger.d("IosContactsSource", "Contact not found for normalization request: ${sanitizePlatformUid(platformUid)}")
                return@withContext false
            }

            val success = memScoped {
                val mutableContact = cnContact.mutableCopy() as? CNMutableContact
                    ?: return@memScoped false

                @Suppress("UNCHECKED_CAST")
                val existingNumbers = cnContact.phoneNumbers as? List<CNLabeledValue> ?: emptyList()
                if (existingNumbers.isEmpty()) return@memScoped false

                val (updatedNumbers, anyChanged) = mapNormalizedNumbers(existingNumbers, normalizer)

                if (!anyChanged) return@memScoped false

                mutableContact.setPhoneNumbers(updatedNumbers)

                val saveRequest = CNSaveRequest()
                saveRequest.updateContact(mutableContact)

                val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)

                saved && saveErrorPtr.value == null
            }
            success
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error normalizing contact numbers: ${e.message}")
            false
        }
    }

    /**
     * Helper to map and track changes during phone number normalization.
     * Reduces cognitive complexity of [normalizeAllNumbers].
     */
    private fun mapNormalizedNumbers(
        existingNumbers: List<CNLabeledValue>,
        normalizer: (String) -> String?
    ): Pair<List<CNLabeledValue>, Boolean> {
        var anyChanged = false
        val updatedNumbers = existingNumbers.map { labeledValue ->
            val phoneNumber = labeledValue.value as? CNPhoneNumber
            val rawValue = phoneNumber?.stringValue
            if (rawValue.isNullOrEmpty()) return@map labeledValue
            val normalized = normalizer(rawValue)

            if (normalized != null && normalized != rawValue) {
                anyChanged = true
                // Preserve the original label (e.g. Mobile, Home, Work)
                CNLabeledValue.labeledValueWithLabel(
                    label = labeledValue.label,
                    value = CNPhoneNumber.phoneNumberWithStringValue(stringValue = normalized)
                )
            } else {
                labeledValue
            }
        }
        return updatedNumbers to anyChanged
    }

    /**
     * Simple phone number normalization.
     */
    private fun String.normalizePhoneNumber(): String {
        return this.extractDigitsAndPlus()
    }

    /**
     * Get specific contacts by their identifiers.
     * Efficient O(1) fetch for refresh operations.
     *
     * 2026 Fix: Accept existing account metadata to preserve account info during refresh.
     * @param uids List of contact UIDs to fetch
     * @param existingAccountInfo Map of UID -> (accountType, accountName) pairs from existing contacts
     */
    suspend fun getContactsByUids(
        uids: List<String>,
        existingAccountInfo: Map<String, Pair<String?, String?>> = emptyMap()
    ): List<Contact> = getContactsByUidsOrNull(uids, existingAccountInfo) ?: emptyList()

    /**
     * Get specific contacts by their identifiers, or null if permission is denied or CNContactStore
     * encounters an error so callers (such as refreshContacts) never evict cached Room rows on read failure.
     */
    suspend fun getContactsByUidsOrNull(
        uids: List<String>,
        existingAccountInfo: Map<String, Pair<String?, String?>> = emptyMap()
    ): List<Contact>? = withContext(Dispatchers.IO) {
        if (uids.isEmpty()) return@withContext emptyList()

        // 2026 Best Practice: Check permission before read operations
        val hasPermission = ensureReadPermission()
        if (!hasPermission) {
            Logger.d("Logger", "Contacts permission not granted for fetching by UIDs")
            return@withContext null
        }

        val contacts = mutableListOf<Contact>()
        try {
            val seenIdentifiers = HashSet<String>(uids.size)
            for (chunk in uids.distinct().chunked(MAX_IOS_BATCH_SIZE)) {
                val chunkOk = memScoped {
                    val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                    val request = CNContactFetchRequest(keysToFetch = contactKeysToFetch)
                    request.predicate = CNContact.predicateForContactsWithIdentifiers(chunk)
                    request.unifyResults = false

                    val enumerated = contactStore.enumerateContactsWithFetchRequest(request, error = errorPtr.ptr) { cnContact, _ ->
                        if (cnContact == null || !seenIdentifiers.add(cnContact.identifier)) return@enumerateContactsWithFetchRequest
                        val uid = cnContact.identifier

                        // 2026 Fix: Preserve existing account metadata if available
                        val (accountType, accountName) = existingAccountInfo[uid]
                            ?: Pair("Local", "Device")

                        val contact = cnContactToContact(
                            cnContact,
                            accountType ?: "Local",
                            accountName ?: "Device"
                        )
                        contacts.add(contact)
                    }

                    if (!enumerated || errorPtr.value != null) {
                        Logger.e("Logger", "Error fetching contacts by UIDs: ${errorPtr.value?.localizedDescription}")
                        false
                    } else {
                        true
                    }
                }
                if (!chunkOk) return@withContext null
            }
            contacts
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error fetching contacts by UIDs: ${e.message}")
            null
        }
    }

    /**
     * Update display names in-place for existing iOS contacts by CNContact identifier.
     */
    suspend fun updateContactDisplayNames(
        uidToName: Map<String, String>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean {
        val nonBlank = uidToName.mapValues { (_, v) -> v.trim().takeIf { it.isNotEmpty() } }
            .filterValues { it != null }
        if (nonBlank.isEmpty()) return uidToName.isEmpty()
        return applyContactDisplayNames(
            uidToName = nonBlank,
            requireAllSaved = false,
            onBatchCommitted = onBatchCommitted
        )
    }

    /**
     * Restore or update display names in-place for iOS contacts by CNContact identifier.
     * Null or blank target names clear given/family/middle name fields so originally unnamed contacts can be restored.
     * Requires ALL targeted mutations to save so UndoUseCase never clears a snapshot on partial failure.
     */
    suspend fun restoreContactDisplayNames(uidToName: Map<String, String?>): Boolean =
        applyContactDisplayNames(uidToName = uidToName, requireAllSaved = true)

    private suspend fun applyContactDisplayNames(
        uidToName: Map<String, String?>,
        requireAllSaved: Boolean,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        if (uidToName.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactNamePrefixKey,
                CNContactGivenNameKey,
                CNContactMiddleNameKey,
                CNContactFamilyNameKey,
                CNContactNameSuffixKey,
                CNContactNicknameKey,
                CNContactOrganizationNameKey
            )

            val fetched = fetchContactsForWriteChunked(uidToName.keys, keysToFetch)
                ?: return@withContext false
            if (requireAllSaved) {
                val fetchedUids = fetched.mapTo(HashSet()) { it.identifier }
                if (!fetchedUids.containsAll(uidToName.keys)) {
                    Logger.w(
                        "IosContactsSource",
                        "Aborting restoreContactDisplayNames: only ${fetchedUids.size} of ${uidToName.size} contacts accessible"
                    )
                    return@withContext false
                }
            }

            val mutations = ArrayList<PendingContactMutation>(fetched.size)
            for (cnContact in fetched) {
                val uid = objcStringOrEmpty(cnContact.identifier)
                if (uid.isEmpty() || !uidToName.containsKey(uid)) continue
                val newName = uidToName[uid]?.trim()?.takeIf { it.isNotEmpty() }
                val rawPrefix = objcStringOrEmpty(cnContact.namePrefix)
                val rawGiven = objcStringOrEmpty(cnContact.givenName)
                val rawMiddle = objcStringOrEmpty(cnContact.middleName)
                val rawFamily = objcStringOrEmpty(cnContact.familyName)
                val rawSuffix = objcStringOrEmpty(cnContact.nameSuffix)
                val rawNickname = objcStringOrEmpty(cnContact.nickname)
                val rawOrg = objcStringOrEmpty(cnContact.organizationName)
                val existingPrefix = rawPrefix.trim()
                val existingSuffix = rawSuffix.trim()
                val existingOrg = rawOrg.trim()
                val hadPersonalName = rawGiven.isNotBlank() ||
                    rawMiddle.isNotBlank() ||
                    rawFamily.isNotBlank()

                if (requireAllSaved) {
                    val currentDisplayName = buildDisplayName(
                        namePrefix = rawPrefix,
                        givenName = rawGiven,
                        middleName = rawMiddle,
                        familyName = rawFamily,
                        nameSuffix = rawSuffix,
                        organizationName = rawOrg,
                        nickname = rawNickname
                    )
                    val isAlreadyRestored = if (newName == null) {
                        !hadPersonalName
                    } else {
                        currentDisplayName == newName
                    }
                    if (isAlreadyRestored) continue
                }

                mutations.add(
                    PendingContactMutation(cnContact) { mutable ->
                        // Preserve namePrefix, nameSuffix, and organizationName; only update personal name fields.
                        if (newName == null) {
                            mutable.setGivenName("")
                            mutable.setMiddleName("")
                            mutable.setFamilyName("")
                        } else {
                            var cleanTarget = newName
                            if (existingPrefix.isNotEmpty() &&
                                cleanTarget.startsWith("$existingPrefix ", ignoreCase = true)
                            ) {
                                cleanTarget = cleanTarget.substring(existingPrefix.length).trim()
                            }
                            if (existingSuffix.isNotEmpty() &&
                                cleanTarget.endsWith(" $existingSuffix", ignoreCase = true)
                            ) {
                                cleanTarget = cleanTarget.substring(0, cleanTarget.length - existingSuffix.length).trim()
                            }

                            if (!hadPersonalName && existingOrg.isNotEmpty() &&
                                cleanTarget.equals(existingOrg, ignoreCase = true)
                            ) {
                                // Keep pure Company-only contacts as organization-only without duplicating into given/family name
                                mutable.setGivenName("")
                                mutable.setMiddleName("")
                                mutable.setFamilyName("")
                            } else {
                                val parts = cleanTarget.split(Regex("\\s+"), limit = 2)
                                mutable.setGivenName(parts.getOrNull(0) ?: cleanTarget)
                                mutable.setFamilyName(parts.getOrNull(1) ?: "")
                                mutable.setMiddleName("")
                            }
                        }
                    }
                )
            }

            if (mutations.isEmpty()) return@withContext requireAllSaved
            val savedCount = executeBatchedMutations(mutations, onBatchCommitted)
            if (requireAllSaved) {
                savedCount == mutations.size
            } else {
                savedCount > 0
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error updating contact display names: ${e.message}")
            false
        }
    }

    internal data class IosBusinessEnrichmentSourceResult(
        val appliedUids: Set<String>,
        val alreadySatisfiedUids: Set<String>,
        val errorMessage: String? = null
    )

    /**
     * Enrich iOS contacts with verified WhatsApp Business profile metadata
     * (Organization, JobTitle/Category, Email, URLs, Street Address).
     * Note: CNContactNoteKey is intentionally omitted to avoid iOS 13+ restricted entitlement errors.
     */
    suspend fun enrichContactsWithBusinessProfiles(
        enrichmentsByUid: Map<String, ContactBusinessEnrichment>
    ): Boolean {
        val outcome = enrichContactsWithBusinessProfilesDetailed(enrichmentsByUid)
        if (outcome.errorMessage != null && outcome.appliedUids.isEmpty() && outcome.alreadySatisfiedUids.isEmpty()) {
            throw IllegalStateException(outcome.errorMessage)
        }
        if (outcome.errorMessage != null) {
            throw IllegalStateException(outcome.errorMessage)
        }
        return outcome.appliedUids.isNotEmpty()
    }

    internal suspend fun enrichContactsWithBusinessProfilesDetailed(
        enrichmentsByUid: Map<String, ContactBusinessEnrichment>
    ): IosBusinessEnrichmentSourceResult = withContext(Dispatchers.IO) {
        if (enrichmentsByUid.isEmpty()) {
            return@withContext IosBusinessEnrichmentSourceResult(emptySet(), emptySet())
        }
        if (!ensureWritePermission()) {
            return@withContext IosBusinessEnrichmentSourceResult(
                appliedUids = emptySet(),
                alreadySatisfiedUids = emptySet(),
                errorMessage = "Contacts write permission denied"
            )
        }

        try {
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactOrganizationNameKey,
                CNContactJobTitleKey,
                CNContactEmailAddressesKey,
                CNContactUrlAddressesKey,
                CNContactPostalAddressesKey
            )

            val fetched = fetchContactsForWriteChunked(enrichmentsByUid.keys, keysToFetch)
                ?: return@withContext IosBusinessEnrichmentSourceResult(
                    appliedUids = emptySet(),
                    alreadySatisfiedUids = emptySet(),
                    errorMessage = "Failed to fetch contacts for business profile enrichment"
                )
            if (fetched.isEmpty()) {
                return@withContext IosBusinessEnrichmentSourceResult(
                    appliedUids = emptySet(),
                    alreadySatisfiedUids = emptySet(),
                    errorMessage = "Selected contacts could not be found on device"
                )
            }

            val mutations = ArrayList<PendingContactMutation>()
            val alreadySatisfiedUids = LinkedHashSet<String>()
            for (cnContact in fetched) {
                val uid = objcStringOrEmpty(cnContact.identifier)
                val enrichment = enrichmentsByUid[uid] ?: continue

                val newOrg = if (objcStringOrEmpty(cnContact.organizationName).isBlank() && !enrichment.organization.isNullOrBlank()) {
                    enrichment.organization
                } else null

                val newJobTitle = if (objcStringOrEmpty(cnContact.jobTitle).isBlank() && !enrichment.categoryTitle.isNullOrBlank()) {
                    enrichment.categoryTitle
                } else null

                @Suppress("UNCHECKED_CAST")
                val existingEmails = (cnContact.emailAddresses as? List<CNLabeledValue>).orEmpty()
                val existingEmailSet = existingEmails
                    .mapNotNull { it.value?.toString()?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
                    .toMutableSet()
                val emailToAdd = enrichment.emailToAdd?.trim()?.takeIf { it.isNotEmpty() }
                    ?.takeIf { existingEmailSet.add(it.lowercase()) }

                @Suppress("UNCHECKED_CAST")
                val existingUrls = (cnContact.urlAddresses as? List<CNLabeledValue>).orEmpty()
                val existingUrlSet = existingUrls
                    .mapNotNull { it.value?.toString()?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
                    .toMutableSet()
                val urlsToAdd = ArrayList<String>()
                for (rawUrl in enrichment.websitesToAdd) {
                    val url = rawUrl.trim().takeIf { it.isNotEmpty() } ?: continue
                    if (existingUrlSet.add(url.lowercase())) {
                        urlsToAdd.add(url)
                    }
                }

                @Suppress("UNCHECKED_CAST")
                val existingAddresses = (cnContact.postalAddresses as? List<CNLabeledValue>).orEmpty()
                val addressToAdd = if (existingAddresses.isEmpty()) {
                    enrichment.addressToAdd?.trim()?.takeIf { it.isNotEmpty() }
                } else null

                val hasAnyModification = newOrg != null ||
                    newJobTitle != null ||
                    emailToAdd != null ||
                    urlsToAdd.isNotEmpty() ||
                    addressToAdd != null

                if (!hasAnyModification) {
                    alreadySatisfiedUids.add(cnContact.identifier)
                    continue
                }

                mutations.add(
                    PendingContactMutation(cnContact) { mutable ->
                        if (newOrg != null) {
                            mutable.setOrganizationName(newOrg)
                        }
                        if (newJobTitle != null) {
                            mutable.setJobTitle(newJobTitle)
                        }
                        if (emailToAdd != null) {
                            val newLabeledEmail = CNLabeledValue.labeledValueWithLabel(
                                label = CNLabelWork,
                                value = NSString.create(string = emailToAdd)
                            )
                            mutable.setEmailAddresses(existingEmails + newLabeledEmail)
                        }
                        if (urlsToAdd.isNotEmpty()) {
                            val addedLabeledUrls = urlsToAdd.map { url ->
                                CNLabeledValue.labeledValueWithLabel(
                                    label = CNLabelURLAddressHomePage,
                                    value = NSString.create(string = url)
                                )
                            }
                            mutable.setUrlAddresses(existingUrls + addedLabeledUrls)
                        }
                        if (addressToAdd != null) {
                            val postal = CNMutablePostalAddress().apply {
                                setStreet(addressToAdd)
                            }
                            mutable.setPostalAddresses(
                                listOf(
                                    CNLabeledValue.labeledValueWithLabel(
                                        label = CNLabelWork,
                                        value = postal
                                    )
                                )
                            )
                        }
                    }
                )
            }

            if (mutations.isEmpty()) {
                val missingCount = enrichmentsByUid.size - alreadySatisfiedUids.size
                return@withContext IosBusinessEnrichmentSourceResult(
                    appliedUids = emptySet(),
                    alreadySatisfiedUids = alreadySatisfiedUids,
                    errorMessage = if (missingCount > 0 && alreadySatisfiedUids.isEmpty()) {
                        "Selected contacts could not be found on device"
                    } else null
                )
            }
            val savedUids = executeBatchedMutationsDetailed(mutations)
            val failedCount = (enrichmentsByUid.size - alreadySatisfiedUids.size) - savedUids.size
            val errorMsg = if (failedCount > 0) {
                "Could not enrich $failedCount of ${enrichmentsByUid.size} contacts (read-only container or Contacts store error)"
            } else null
            IosBusinessEnrichmentSourceResult(
                appliedUids = savedUids,
                alreadySatisfiedUids = alreadySatisfiedUids,
                errorMessage = errorMsg
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error enriching iOS contacts: ${e.message}")
            IosBusinessEnrichmentSourceResult(
                appliedUids = emptySet(),
                alreadySatisfiedUids = emptySet(),
                errorMessage = "Failed to enrich contacts: ${e.message ?: "Contacts store error"}"
            )
        }
    }

    internal data class IosCategoryLabelSourceResult(
        val newlyAssignedUidsToLabels: Map<String, Set<String>>,
        val alreadyAssignedUidsToLabels: Map<String, Set<String>>,
        val failed: Boolean = false
    )

    /**
     * Create or reuse native iOS CNGroup labels per container and assign contacts safely.
     * Container-scoped group creation avoids cross-container and Exchange CNErrorDomain failures.
     */
    suspend fun assignBusinessCategoryLabels(
        labelsByUid: Map<String, Set<String>>
    ): Int {
        if (labelsByUid.isEmpty()) return 0
        val outcome = assignBusinessCategoryLabelsDetailed(labelsByUid)
        return when {
            outcome.newlyAssignedUidsToLabels.isNotEmpty() -> outcome.newlyAssignedUidsToLabels.size
            outcome.alreadyAssignedUidsToLabels.isNotEmpty() -> 0
            else -> -1
        }
    }

    internal suspend fun assignBusinessCategoryLabelsDetailed(
        labelsByUid: Map<String, Set<String>>
    ): IosCategoryLabelSourceResult = withContext(Dispatchers.IO) {
        if (labelsByUid.isEmpty()) {
            return@withContext IosCategoryLabelSourceResult(emptyMap(), emptyMap())
        }
        if (!ensureWritePermission()) {
            return@withContext IosCategoryLabelSourceResult(emptyMap(), emptyMap(), failed = true)
        }

        try {
            memScoped {
                val containerErrPtr = alloc<ObjCObjectVar<NSError?>>()
                val containers = contactStore.containersMatchingPredicate(null, containerErrPtr.ptr)
                    ?.mapNotNull { it as? CNContainer }
                    .orEmpty()
                if (containerErrPtr.value != null || containers.isEmpty()) {
                    return@withContext IosCategoryLabelSourceResult(emptyMap(), emptyMap(), failed = true)
                }

                val newlyAssigned = LinkedHashMap<String, MutableSet<String>>()
                val alreadyAssigned = LinkedHashMap<String, MutableSet<String>>()

                for (container in containers) {
                    if (container.type == CNContainerTypeExchange) continue

                    val containerContactPred = CNContact.predicateForContactsInContainerWithIdentifier(container.identifier)
                    val containerContactsErr = alloc<ObjCObjectVar<NSError?>>()
                    val containerContacts = ArrayList<CNContact>()
                    val containerReq = CNContactFetchRequest(keysToFetch = listOf(CNContactIdentifierKey))
                    containerReq.predicate = containerContactPred
                    containerReq.unifyResults = false
                    contactStore.enumerateContactsWithFetchRequest(containerReq, error = containerContactsErr.ptr) { cn, _ ->
                        if (cn != null && cn.identifier in labelsByUid) {
                            containerContacts.add(cn)
                        }
                    }

                    if (containerContactsErr.value != null || containerContacts.isEmpty()) continue

                    val groupPred = CNGroup.predicateForGroupsInContainerWithIdentifier(container.identifier)
                    val groupErrPtr = alloc<ObjCObjectVar<NSError?>>()
                    val groupsByLowerName = HashMap<String, CNGroup>()
                    contactStore.groupsMatchingPredicate(groupPred, error = groupErrPtr.ptr)?.forEach { obj ->
                        val group = obj as? CNGroup ?: return@forEach
                        val name = objcStringOrEmpty(group.name).trim()
                        if (name.isNotEmpty()) {
                            groupsByLowerName[name.lowercase()] = group
                        }
                    }
                    if (groupErrPtr.value != null) continue

                    val neededLabels = containerContacts
                        .flatMap { labelsByUid[objcStringOrEmpty(it.identifier)].orEmpty() }
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinctBy { it.lowercase() }

                    val missingLabels = neededLabels.filter { it.lowercase() !in groupsByLowerName }
                    if (missingLabels.isNotEmpty()) {
                        val createGroupReq = CNSaveRequest()
                        for (label in missingLabels) {
                            val mutableGroup = CNMutableGroup().apply { setName(label) }
                            createGroupReq.addGroup(mutableGroup, toContainerWithIdentifier = container.identifier)
                        }
                        val createErrPtr = alloc<ObjCObjectVar<NSError?>>()
                        val created = contactStore.executeSaveRequest(createGroupReq, error = createErrPtr.ptr)
                        if (created && createErrPtr.value == null) {
                            val refreshErrPtr = alloc<ObjCObjectVar<NSError?>>()
                            contactStore.groupsMatchingPredicate(groupPred, error = refreshErrPtr.ptr)?.forEach { obj ->
                                val group = obj as? CNGroup ?: return@forEach
                                val name = objcStringOrEmpty(group.name).trim()
                                if (name.isNotEmpty()) {
                                    groupsByLowerName[name.lowercase()] = group
                                }
                            }
                        } else {
                            continue
                        }
                    }

                    val existingMemberUidsByGroupId = HashMap<String, MutableSet<String>>()
                    for (label in neededLabels) {
                        val group = groupsByLowerName[label.lowercase()] ?: continue
                        if (existingMemberUidsByGroupId.containsKey(group.identifier)) continue
                        val memberUids = HashSet<String>()
                        val memberErrPtr = alloc<ObjCObjectVar<NSError?>>()
                        val memberReq = CNContactFetchRequest(keysToFetch = listOf(CNContactIdentifierKey))
                        memberReq.predicate = CNContact.predicateForContactsInGroupWithIdentifier(group.identifier)
                        memberReq.unifyResults = false
                        contactStore.enumerateContactsWithFetchRequest(memberReq, error = memberErrPtr.ptr) { member, _ ->
                            if (member != null) {
                                memberUids.add(member.identifier)
                            }
                        }
                        if (memberErrPtr.value == null) {
                            existingMemberUidsByGroupId[group.identifier] = memberUids
                        }
                    }

                    for (cnContact in containerContacts) {
                        val requestedLabels = labelsByUid[cnContact.identifier] ?: continue
                        val labelsToAdd = ArrayList<Pair<String, CNGroup>>()
                        for (rawLabel in requestedLabels) {
                            val trimmedLabel = rawLabel.trim()
                            if (trimmedLabel.isEmpty()) continue
                            val group = groupsByLowerName[trimmedLabel.lowercase()] ?: continue
                            val existingMembers = existingMemberUidsByGroupId[group.identifier]
                            if (existingMembers != null && cnContact.identifier in existingMembers) {
                                alreadyAssigned.getOrPut(cnContact.identifier) { LinkedHashSet() }.add(rawLabel)
                            } else {
                                labelsToAdd.add(rawLabel to group)
                            }
                        }

                        if (labelsToAdd.isEmpty()) continue

                        val distinctGroups = labelsToAdd.map { it.second }.distinctBy { it.identifier }
                        val memberReq = CNSaveRequest()
                        for (group in distinctGroups) {
                            memberReq.addMember(cnContact, toGroup = group)
                        }
                        val memberErrPtr = alloc<ObjCObjectVar<NSError?>>()
                        val saved = contactStore.executeSaveRequest(memberReq, error = memberErrPtr.ptr)
                        if (saved && memberErrPtr.value == null) {
                            val confirmedSet = newlyAssigned.getOrPut(cnContact.identifier) { LinkedHashSet() }
                            for ((originalLabel, group) in labelsToAdd) {
                                confirmedSet.add(originalLabel)
                                existingMemberUidsByGroupId.getOrPut(group.identifier) { HashSet() }
                                    .add(cnContact.identifier)
                            }
                        }
                    }
                }

                val anyConfirmed = newlyAssigned.isNotEmpty() || alreadyAssigned.isNotEmpty()
                IosCategoryLabelSourceResult(
                    newlyAssignedUidsToLabels = newlyAssigned,
                    alreadyAssignedUidsToLabels = alreadyAssigned,
                    failed = !anyConfirmed
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error assigning iOS category labels: ${e.message}")
            IosCategoryLabelSourceResult(emptyMap(), emptyMap(), failed = true)
        }
    }

    /**
     * Remove inactive secondary phone numbers on iOS contacts while keeping at least one phone number.
     */
    suspend fun pruneSecondaryNumbers(
        removalsByUid: Map<String, List<String>>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        if (removalsByUid.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val keysToFetch = listOf(CNContactIdentifierKey, CNContactPhoneNumbersKey)
            val fetched = fetchContactsForWriteChunked(removalsByUid.keys, keysToFetch)
                ?: return@withContext false

            val mutations = ArrayList<PendingContactMutation>()
            for (cnContact in fetched) {
                val removals = removalsByUid[cnContact.identifier] ?: continue
                @Suppress("UNCHECKED_CAST")
                val existing = (cnContact.phoneNumbers as? List<CNLabeledValue>).orEmpty()
                if (existing.size < 2) continue

                val targetRawSet = removals.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val targetDigitSet = targetRawSet.map { it.extractDigits() }.filter { it.isNotEmpty() }.toSet()

                val kept = existing.filterNot { labeled ->
                    val raw = (labeled.value as? CNPhoneNumber)?.stringValue?.trim().orEmpty()
                    val digits = raw.extractDigits()
                    raw in targetRawSet || (digits.isNotEmpty() && digits in targetDigitSet)
                }

                // Safety invariant: keep at least 1 phone number
                if (kept.isNotEmpty() && kept.size < existing.size) {
                    mutations.add(
                        PendingContactMutation(cnContact) { mutable ->
                            mutable.setPhoneNumbers(kept)
                        }
                    )
                }
            }

            if (mutations.isEmpty()) return@withContext false
            executeBatchedMutations(mutations, onBatchCommitted) > 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error pruning iOS secondary numbers: ${e.message}")
            false
        }
    }

    /**
     * Restore pruned phone numbers onto iOS contacts (Undo support for PRUNE_NUMBERS).
     */
    suspend fun restoreContactNumbers(
        numbersByUid: Map<String, List<String>>
    ): Boolean = withContext(Dispatchers.IO) {
        if (numbersByUid.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val keysToFetch = listOf(CNContactIdentifierKey, CNContactPhoneNumbersKey)
            val fetched = fetchContactsForWriteChunked(numbersByUid.keys, keysToFetch)
                ?: return@withContext false
            if (fetched.isEmpty()) return@withContext false
            val fetchedUids = fetched.mapTo(HashSet()) { it.identifier }
            if (!fetchedUids.containsAll(numbersByUid.keys)) {
                Logger.w(
                    "IosContactsSource",
                    "Aborting restoreContactNumbers: only ${fetchedUids.size} of ${numbersByUid.size} contacts accessible"
                )
                return@withContext false
            }

            val mutations = ArrayList<PendingContactMutation>()
            for (cnContact in fetched) {
                val desiredNumbers = numbersByUid[cnContact.identifier] ?: continue
                @Suppress("UNCHECKED_CAST")
                val existing = (cnContact.phoneNumbers as? List<CNLabeledValue>).orEmpty()
                val existingDigits = existing
                    .mapNotNull { (it.value as? CNPhoneNumber)?.stringValue?.extractDigits()?.takeIf { d -> d.isNotEmpty() } }
                    .toMutableSet()

                val additions = ArrayList<CNLabeledValue>()
                for (num in desiredNumbers) {
                    val trimmed = num.trim()
                    val digits = trimmed.extractDigits()
                    if (trimmed.isEmpty() || digits.isEmpty()) continue
                    if (existingDigits.add(digits)) {
                        additions.add(
                            CNLabeledValue.labeledValueWithLabel(
                                label = CNLabelPhoneNumberMobile,
                                value = CNPhoneNumber.phoneNumberWithStringValue(stringValue = trimmed)
                            )
                        )
                    }
                }

                if (additions.isNotEmpty()) {
                    mutations.add(
                        PendingContactMutation(cnContact) { mutable ->
                            mutable.setPhoneNumbers(existing + additions)
                        }
                    )
                }
            }

            if (mutations.isEmpty()) return@withContext true
            val savedCount = executeBatchedMutations(mutations)
            savedCount == mutations.size
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error restoring iOS phone numbers: ${e.message}")
            false
        }
    }
}
