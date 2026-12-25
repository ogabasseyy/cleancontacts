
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

/**
 * iOS contacts data source using CNContactStore.
 *
 * 2026 KMP Best Practice: Platform-specific data source for iOS.
 */
@OptIn(ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)
class IosContactsSource {
    private val contactStore = CNContactStore()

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

    /**
     * 2026 Best Practice: Check permission before write operations.
     * Returns false if permission not granted, preventing silent failures.
     */
    private suspend fun ensureWritePermission(): Boolean {
        val status = CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)
        return when (status) {
            CNAuthorizationStatusAuthorized -> true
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
        val hasPermission = requestContactsPermission()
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

            // Keys we need for the contacts (keep minimal set that works reliably)
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactGivenNameKey,
                CNContactFamilyNameKey,
                CNContactMiddleNameKey,
                CNContactPhoneNumbersKey,
                CNContactEmailAddressesKey,
                CNContactInstantMessageAddressesKey,
                CNContactOrganizationNameKey
            )

            // Iterate each container and fetch its contacts
            for (container in containers) {
                // Determine Account Name & Type from Container (handle nulls)
                val safeAccountName = container.name
                val accountType = when (container.type) {
                    CNContainerTypeExchange -> "Exchange"
                    CNContainerTypeCardDAV -> "CardDAV" // Likely Gmail/Yahoo
                    CNContainerTypeLocal -> "Local"
                    else -> "iCloud" // Default assumption for unclassified remote
                }

                // Refine CardDAV/Exchange names if possible (e.g. from container name)
                val refinedAccountType = when {
                    safeAccountName.lowercase().contains("gmail") -> "com.google"
                    safeAccountName.lowercase().contains("icloud") -> "com.apple.icloud"
                    safeAccountName.lowercase().contains("whatsapp") -> "com.whatsapp"
                    safeAccountName.lowercase().contains("telegram") -> "org.telegram"
                    else -> accountType
                }

                val predicate = CNContact.predicateForContactsInContainerWithIdentifier(container.identifier)
                val request = CNContactFetchRequest(keysToFetch = keysToFetch)
                request.predicate = predicate
                request.unifyResults = true // We still want unified view within the container context

                memScoped {
                    val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                    contactStore.enumerateContactsWithFetchRequest(
                        request,
                        error = errorPtr.ptr
                    ) { cnContact, _ ->
                        cnContact?.let {
                            val contact = cnContactToContact(it, refinedAccountType, safeAccountName)
                            contacts.add(contact)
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
        val identifier = cnContact.identifier
        val givenName = cnContact.givenName
        val familyName = cnContact.familyName
        val displayName = buildDisplayName(givenName, familyName)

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
            phoneNumber?.stringValue?.takeIf { it.isNotBlank() }?.let { phoneNumbers.add(it) }

            // 2. Check phone number labels for WhatsApp/Telegram
            val label = labeledValue.label?.lowercase() ?: ""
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
            val service = value.service.lowercase()
            val imLabel = im.label?.lowercase() ?: ""
            if (service.contains("whatsapp") || imLabel.contains("whatsapp")) isWhatsApp = true
            if (service.contains("telegram") || imLabel.contains("telegram")) isTelegram = true
        }

        // 4. Check organization name (some synced contacts have app name as org)
        val orgName = cnContact.organizationName.lowercase()
        if (orgName.contains("whatsapp")) isWhatsApp = true
        if (orgName.contains("telegram")) isTelegram = true

        // Generate a numeric ID from the identifier string
        val numericId = identifier.hashCode().toLong().let { if (it < 0) -it else it }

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

    private fun buildDisplayName(givenName: String, familyName: String): String {
        val rawName = when {
            givenName.isNotBlank() && familyName.isNotBlank() -> "$givenName $familyName"
            givenName.isNotBlank() -> givenName
            familyName.isNotBlank() -> familyName
            else -> ""
        }.trim()

        // 2026 Fix: Sanitize names starting with slashes (e.g., from certain sync sources or SIM imports)
        // Use trimStart('/') to handle multiple leading slashes (e.g., "///John" -> "John")
        return rawName.trimStart('/').trim()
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
            val saveRequest = CNSaveRequest()
            
            // 2026 Optimization: Fetch ONLY the contacts we want to delete using a predicate
            val predicate = CNContact.predicateForContactsWithIdentifiers(uids)
            val keysToFetch = listOf(CNContactIdentifierKey, CNContactGivenNameKey, CNContactFamilyNameKey,
                CNContactMiddleNameKey, CNContactPhoneNumbersKey, CNContactEmailAddressesKey,
                CNContactInstantMessageAddressesKey, CNContactOrganizationNameKey)
            val byUid = cards.associateBy { it.platform_uid }
            memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val contactsToDelete = mutableListOf<CNContact>()
                val request = CNContactFetchRequest(keysToFetch = keysToFetch)
                request.predicate = predicate
                request.unifyResults = false
                contactStore.enumerateContactsWithFetchRequest(request, error = errorPtr.ptr) { card, _ ->
                    if (card != null) contactsToDelete.add(card)
                }
                if (errorPtr.value != null) {
                    Logger.e("Logger", "Error fetching contacts for deletion: ${errorPtr.value?.localizedDescription}")
                    return@withContext false
                }
                
                val originals = contactsToDelete
                if (originals.size != uids.size || originals.map { it.identifier }.toSet() != uids.toSet()) return@withContext false
                originals.forEach {
                    val old = byUid[it.identifier] ?: return@withContext false
                    val live = cnContactToContact(it, "Local", "Device")
                    if (old.name != live.name || old.numbers != live.numbers || old.emails != live.emails) return@withContext false
                    val mutable = it.mutableCopy() as? CNMutableContact ?: return@withContext false
                    saveRequest.deleteContact(mutable)
                }
                val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                if (!contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)) return@withContext false
                saveErrorPtr.value?.let { error ->
                    Logger.e("Logger", "Error saving delete request: ${error.localizedDescription}")
                    return@withContext false
                }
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
    suspend fun restoreContacts(contacts: List<Contact>): Boolean = withContext(Dispatchers.IO) {
        // 2026 Best Practice: Check permission before write operations
        if (!ensureWritePermission()) return@withContext false

        try {
            val saveRequest = CNSaveRequest()

            for (contact in contacts) {
                val newContact = CNMutableContact()

                // Set name
                contact.name?.let { name ->
                    val parts = name.split(" ", limit = 2)
                    newContact.setGivenName(parts.getOrNull(0) ?: "")
                    newContact.setFamilyName(parts.getOrNull(1) ?: "")
                }

                // Set phone numbers
                val phoneNumbers = contact.numbers.mapNotNull { number ->
                    val phoneNumber = CNPhoneNumber.phoneNumberWithStringValue(stringValue = number)
                    CNLabeledValue.labeledValueWithLabel(
                        label = CNLabelPhoneNumberMobile,
                        value = phoneNumber
                    )
                }
                newContact.setPhoneNumbers(phoneNumbers)

                // Set emails
                val emailAddresses = contact.emails.mapNotNull { email ->
                    CNLabeledValue.labeledValueWithLabel(
                        label = CNLabelHome,
                        value = NSString.create(string = email)
                    )
                }
                newContact.setEmailAddresses(emailAddresses)

                saveRequest.addContact(newContact, toContainerWithIdentifier = null)
            }

            memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val saved = contactStore.executeSaveRequest(saveRequest, error = errorPtr.ptr)
                if (!saved || errorPtr.value != null) {
                    Logger.e("Logger", "Error saving contacts: ${errorPtr.value?.localizedDescription}")
                    return@withContext false
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error restoring contacts: ${e.message}")
            false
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

            // 2026 Fix: Extract result from memScoped to ensure proper propagation
            val success = memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val cnContact = contactStore.unifiedContactWithIdentifier(platformUid, keysToFetch, errorPtr.ptr)

                if (cnContact == null || errorPtr.value != null) {
                    Logger.d("IosContactsSource", "Contact not found for update request: ${sanitizePlatformUid(platformUid)}")
                    return@memScoped false
                }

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

            val success = memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val cnContact = contactStore.unifiedContactWithIdentifier(platformUid, keysToFetch, errorPtr.ptr)

                if (cnContact == null || errorPtr.value != null) {
                    Logger.d("IosContactsSource", "Contact not found for normalization request: ${sanitizePlatformUid(platformUid)}")
                    return@memScoped false
                }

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
    ): List<Contact> = withContext(Dispatchers.IO) {
        if (uids.isEmpty()) return@withContext emptyList()

        // 2026 Best Practice: Check permission before read operations
        val hasPermission = requestContactsPermission()
        if (!hasPermission) {
            Logger.d("Logger", "Contacts permission not granted for fetching by UIDs")
            return@withContext emptyList()
        }

        val contacts = mutableListOf<Contact>()
        try {
            val predicate = CNContact.predicateForContactsWithIdentifiers(uids)
            // Include all keys needed by cnContactToContact to avoid runtime crashes
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactGivenNameKey,
                CNContactFamilyNameKey,
                CNContactMiddleNameKey,
                CNContactPhoneNumbersKey,
                CNContactEmailAddressesKey,
                CNContactInstantMessageAddressesKey,
                CNContactOrganizationNameKey
            )

            memScoped {
                val errorPtr = alloc<ObjCObjectVar<NSError?>>()
                val fetchedContacts = contactStore.unifiedContactsMatchingPredicate(
                    predicate,
                    keysToFetch = keysToFetch,
                    error = errorPtr.ptr
                )

                if (errorPtr.value != null) {
                    Logger.e("Logger", "Error fetching contacts by UIDs: ${errorPtr.value?.localizedDescription}")
                    return@memScoped
                }

                fetchedContacts?.forEach { obj ->
                    val cnContact = obj as? CNContact ?: return@forEach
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
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error fetching contacts by UIDs: ${e.message}")
        }
        contacts
    }

    /**
     * Update display names in-place for existing iOS contacts by CNContact identifier.
     */
    suspend fun updateContactDisplayNames(uidToName: Map<String, String>): Boolean {
        val nonBlank = uidToName.mapValues { (_, v) -> v.trim().takeIf { it.isNotEmpty() } }
            .filterValues { it != null }
        if (nonBlank.isEmpty()) return uidToName.isEmpty()
        return restoreContactDisplayNames(nonBlank)
    }

    /**
     * Restore or update display names in-place for iOS contacts by CNContact identifier.
     * Null or blank target names clear given/family/middle name fields so originally unnamed contacts can be restored.
     */
    suspend fun restoreContactDisplayNames(uidToName: Map<String, String?>): Boolean = withContext(Dispatchers.IO) {
        if (uidToName.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val predicate = CNContact.predicateForContactsWithIdentifiers(uidToName.keys.toList())
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactGivenNameKey,
                CNContactFamilyNameKey,
                CNContactMiddleNameKey
            )

            memScoped {
                val fetchErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                val fetched = contactStore.unifiedContactsMatchingPredicate(
                    predicate,
                    keysToFetch = keysToFetch,
                    error = fetchErrorPtr.ptr
                )
                if (fetchErrorPtr.value != null) {
                    Logger.e("Logger", "Error fetching contacts for rename: ${fetchErrorPtr.value?.localizedDescription}")
                    return@withContext false
                }

                val saveRequest = CNSaveRequest()
                var queued = 0
                fetched?.forEach { obj ->
                    val cnContact = obj as? CNContact ?: return@forEach
                    if (!uidToName.containsKey(cnContact.identifier)) return@forEach
                    val newName = uidToName[cnContact.identifier]?.trim()?.takeIf { it.isNotEmpty() }
                    val mutable = cnContact.mutableCopy() as? CNMutableContact ?: return@forEach
                    if (newName == null) {
                        mutable.setGivenName("")
                        mutable.setFamilyName("")
                        mutable.setMiddleName("")
                    } else {
                        val parts = newName.split(" ", limit = 2)
                        mutable.setGivenName(parts.getOrNull(0) ?: newName)
                        mutable.setFamilyName(parts.getOrNull(1) ?: "")
                        mutable.setMiddleName("")
                    }
                    saveRequest.updateContact(mutable)
                    queued++
                }

                if (queued == 0) return@withContext false

                val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)
                if (!saved || saveErrorPtr.value != null) {
                    Logger.e("Logger", "Error updating contact names: ${saveErrorPtr.value?.localizedDescription}")
                    return@withContext false
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error updating contact display names: ${e.message}")
            false
        }
    }

    /**
     * Enrich iOS contacts with verified WhatsApp Business profile metadata
     * (Organization, JobTitle/Category, Email, URLs, Street Address).
     * Note: CNContactNoteKey is intentionally omitted to avoid iOS 13+ restricted entitlement errors.
     */
    suspend fun enrichContactsWithBusinessProfiles(
        enrichmentsByUid: Map<String, ContactBusinessEnrichment>
    ): Boolean = withContext(Dispatchers.IO) {
        if (enrichmentsByUid.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val predicate = CNContact.predicateForContactsWithIdentifiers(enrichmentsByUid.keys.toList())
            val keysToFetch = listOf(
                CNContactIdentifierKey,
                CNContactOrganizationNameKey,
                CNContactJobTitleKey,
                CNContactEmailAddressesKey,
                CNContactUrlAddressesKey,
                CNContactPostalAddressesKey
            )

            memScoped {
                val fetchErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                val fetched = contactStore.unifiedContactsMatchingPredicate(
                    predicate,
                    keysToFetch = keysToFetch,
                    error = fetchErrorPtr.ptr
                )
                if (fetchErrorPtr.value != null) {
                    Logger.e("Logger", "Error fetching contacts for enrichment: ${fetchErrorPtr.value?.localizedDescription}")
                    return@withContext false
                }

                val saveRequest = CNSaveRequest()
                var queued = 0

                fetched?.forEach { obj ->
                    val cnContact = obj as? CNContact ?: return@forEach
                    val enrichment = enrichmentsByUid[cnContact.identifier] ?: return@forEach
                    val mutable = cnContact.mutableCopy() as? CNMutableContact ?: return@forEach
                    var modified = false

                    if (cnContact.organizationName.isBlank() && !enrichment.organization.isNullOrBlank()) {
                        mutable.setOrganizationName(enrichment.organization)
                        modified = true
                    }
                    if (cnContact.jobTitle.isBlank() && !enrichment.categoryTitle.isNullOrBlank()) {
                        mutable.setJobTitle(enrichment.categoryTitle)
                        modified = true
                    }

                    @Suppress("UNCHECKED_CAST")
                    val existingEmails = (cnContact.emailAddresses as? List<CNLabeledValue>).orEmpty()
                    val existingEmailSet = existingEmails
                        .mapNotNull { it.value?.toString()?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
                        .toMutableSet()

                    val emailToAdd = enrichment.emailToAdd?.trim()?.takeIf { it.isNotEmpty() }
                    if (emailToAdd != null && existingEmailSet.add(emailToAdd.lowercase())) {
                        val newLabeledEmail = CNLabeledValue.labeledValueWithLabel(
                            label = CNLabelWork,
                            value = NSString.create(string = emailToAdd)
                        )
                        mutable.setEmailAddresses(existingEmails + newLabeledEmail)
                        modified = true
                    }

                    @Suppress("UNCHECKED_CAST")
                    val existingUrls = (cnContact.urlAddresses as? List<CNLabeledValue>).orEmpty()
                    val existingUrlSet = existingUrls
                        .mapNotNull { it.value?.toString()?.trim()?.lowercase()?.takeIf { s -> s.isNotEmpty() } }
                        .toMutableSet()

                    val addedUrls = ArrayList<CNLabeledValue>()
                    for (rawUrl in enrichment.websitesToAdd) {
                        val url = rawUrl.trim().takeIf { it.isNotEmpty() } ?: continue
                        if (existingUrlSet.add(url.lowercase())) {
                            addedUrls.add(
                                CNLabeledValue.labeledValueWithLabel(
                                    label = CNLabelURLAddressHomePage,
                                    value = NSString.create(string = url)
                                )
                            )
                        }
                    }
                    if (addedUrls.isNotEmpty()) {
                        mutable.setUrlAddresses(existingUrls + addedUrls)
                        modified = true
                    }

                    @Suppress("UNCHECKED_CAST")
                    val existingAddresses = (cnContact.postalAddresses as? List<CNLabeledValue>).orEmpty()
                    val addressToAdd = enrichment.addressToAdd?.trim()?.takeIf { it.isNotEmpty() }
                    if (existingAddresses.isEmpty() && addressToAdd != null) {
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
                        modified = true
                    }

                    if (modified) {
                        saveRequest.updateContact(mutable)
                        queued++
                    }
                }

                if (queued > 0) {
                    val saveErrorPtr = alloc<ObjCObjectVar<NSError?>>()
                    val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrorPtr.ptr)
                    if (!saved || saveErrorPtr.value != null) {
                        Logger.e("Logger", "Error saving business enrichments: ${saveErrorPtr.value?.localizedDescription}")
                        return@withContext false
                    }
                }
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error enriching iOS contacts: ${e.message}")
            false
        }
    }

    /**
     * Create or reuse native iOS CNGroup labels per container and assign contacts safely.
     * Container-scoped group creation avoids cross-container and Exchange CNErrorDomain failures.
     */
    suspend fun assignBusinessCategoryLabels(
        labelsByUid: Map<String, Set<String>>
    ): Int = withContext(Dispatchers.IO) {
        if (labelsByUid.isEmpty()) return@withContext 0
        if (!ensureWritePermission()) return@withContext -1

        try {
            memScoped {
                val containerErrPtr = alloc<ObjCObjectVar<NSError?>>()
                val containers = contactStore.containersMatchingPredicate(null, containerErrPtr.ptr)
                    ?.mapNotNull { it as? CNContainer }
                    .orEmpty()
                if (containerErrPtr.value != null || containers.isEmpty()) {
                    return@withContext -1
                }

                val assignedUids = HashSet<String>()

                for (container in containers) {
                    if (container.type == CNContainerTypeExchange) continue

                    val containerContactPred = CNContact.predicateForContactsInContainerWithIdentifier(container.identifier)
                    val containerContactsErr = alloc<ObjCObjectVar<NSError?>>()
                    val containerContacts = contactStore.unifiedContactsMatchingPredicate(
                        containerContactPred,
                        keysToFetch = listOf(CNContactIdentifierKey),
                        error = containerContactsErr.ptr
                    )?.mapNotNull { it as? CNContact }
                        ?.filter { it.identifier in labelsByUid }
                        .orEmpty()

                    if (containerContactsErr.value != null || containerContacts.isEmpty()) continue

                    val groupPred = CNGroup.predicateForGroupsInContainerWithIdentifier(container.identifier)
                    val groupErrPtr = alloc<ObjCObjectVar<NSError?>>()
                    val groupsByLowerName = HashMap<String, CNGroup>()
                    contactStore.groupsMatchingPredicate(groupPred, error = groupErrPtr.ptr)?.forEach { obj ->
                        val group = obj as? CNGroup ?: return@forEach
                        val name = group.name.trim()
                        if (name.isNotEmpty()) {
                            groupsByLowerName[name.lowercase()] = group
                        }
                    }

                    val neededLabels = containerContacts
                        .flatMap { labelsByUid[it.identifier].orEmpty() }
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
                                val name = group.name.trim()
                                if (name.isNotEmpty()) {
                                    groupsByLowerName[name.lowercase()] = group
                                }
                            }
                        } else {
                            continue
                        }
                    }

                    for (cnContact in containerContacts) {
                        val labels = labelsByUid[cnContact.identifier] ?: continue
                        val memberReq = CNSaveRequest()
                        var queuedForContact = false
                        for (label in labels) {
                            val group = groupsByLowerName[label.trim().lowercase()] ?: continue
                            memberReq.addMember(cnContact, toGroup = group)
                            queuedForContact = true
                        }
                        if (queuedForContact) {
                            val memberErrPtr = alloc<ObjCObjectVar<NSError?>>()
                            val saved = contactStore.executeSaveRequest(memberReq, error = memberErrPtr.ptr)
                            if (saved && memberErrPtr.value == null) {
                                assignedUids.add(cnContact.identifier)
                            }
                        }
                    }
                }

                assignedUids.size
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error assigning iOS category labels: ${e.message}")
            -1
        }
    }

    /**
     * Remove inactive secondary phone numbers on iOS contacts while keeping at least one phone number.
     */
    suspend fun pruneSecondaryNumbers(
        removalsByUid: Map<String, List<String>>
    ): Boolean = withContext(Dispatchers.IO) {
        if (removalsByUid.isEmpty()) return@withContext true
        if (!ensureWritePermission()) return@withContext false

        try {
            val predicate = CNContact.predicateForContactsWithIdentifiers(removalsByUid.keys.toList())
            val keysToFetch = listOf(CNContactIdentifierKey, CNContactPhoneNumbersKey)

            memScoped {
                val fetchErrPtr = alloc<ObjCObjectVar<NSError?>>()
                val fetched = contactStore.unifiedContactsMatchingPredicate(
                    predicate,
                    keysToFetch = keysToFetch,
                    error = fetchErrPtr.ptr
                )
                if (fetchErrPtr.value != null) return@withContext false

                val saveRequest = CNSaveRequest()
                var queued = 0

                fetched?.forEach { obj ->
                    val cnContact = obj as? CNContact ?: return@forEach
                    val removals = removalsByUid[cnContact.identifier] ?: return@forEach
                    @Suppress("UNCHECKED_CAST")
                    val existing = (cnContact.phoneNumbers as? List<CNLabeledValue>).orEmpty()
                    if (existing.size < 2) return@forEach

                    val targetRawSet = removals.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                    val targetDigitSet = targetRawSet.map { it.extractDigits() }.filter { it.isNotEmpty() }.toSet()

                    val kept = existing.filterNot { labeled ->
                        val raw = (labeled.value as? CNPhoneNumber)?.stringValue?.trim().orEmpty()
                        val digits = raw.extractDigits()
                        raw in targetRawSet || (digits.isNotEmpty() && digits in targetDigitSet)
                    }

                    // Safety invariant: keep at least 1 phone number
                    if (kept.isNotEmpty() && kept.size < existing.size) {
                        val mutable = cnContact.mutableCopy() as? CNMutableContact ?: return@forEach
                        mutable.setPhoneNumbers(kept)
                        saveRequest.updateContact(mutable)
                        queued++
                    }
                }

                if (queued == 0) return@withContext false

                val saveErrPtr = alloc<ObjCObjectVar<NSError?>>()
                val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrPtr.ptr)
                saved && saveErrPtr.value == null
            }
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
            val predicate = CNContact.predicateForContactsWithIdentifiers(numbersByUid.keys.toList())
            val keysToFetch = listOf(CNContactIdentifierKey, CNContactPhoneNumbersKey)

            memScoped {
                val fetchErrPtr = alloc<ObjCObjectVar<NSError?>>()
                val fetched = contactStore.unifiedContactsMatchingPredicate(
                    predicate,
                    keysToFetch = keysToFetch,
                    error = fetchErrPtr.ptr
                )
                if (fetchErrPtr.value != null) return@withContext false

                val saveRequest = CNSaveRequest()
                var queued = 0

                fetched?.forEach { obj ->
                    val cnContact = obj as? CNContact ?: return@forEach
                    val desiredNumbers = numbersByUid[cnContact.identifier] ?: return@forEach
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
                        val mutable = cnContact.mutableCopy() as? CNMutableContact ?: return@forEach
                        mutable.setPhoneNumbers(existing + additions)
                        saveRequest.updateContact(mutable)
                        queued++
                    }
                }

                if (queued > 0) {
                    val saveErrPtr = alloc<ObjCObjectVar<NSError?>>()
                    val saved = contactStore.executeSaveRequest(saveRequest, error = saveErrPtr.ptr)
                    if (!saved || saveErrPtr.value != null) return@withContext false
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("Logger", "Error restoring iOS phone numbers: ${e.message}")
            false
        }
    }
}
