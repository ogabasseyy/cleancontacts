package com.ogabassey.contactscleaner.data.source

import com.ogabassey.contactscleaner.platform.Logger

import android.Manifest
import android.content.ContentProviderOperation
import android.provider.ContactsContract.AggregationExceptions as Rules
import android.provider.ContactsContract.RawContacts as Raw
import com.ogabassey.contactscleaner.domain.model.singleRawIds
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.OperationApplicationException
import android.content.pm.PackageManager
import android.os.RemoteException
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryAssignmentOutcome
import com.ogabassey.contactscleaner.domain.model.BusinessCategoryLabelAssignment
import com.ogabassey.contactscleaner.domain.model.BusinessProfileEnrichmentOutcome
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactBusinessEnrichment
import com.ogabassey.contactscleaner.util.extractDigits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

class ContactsProviderSource(
    private val context: Context,
    private val contentResolver: ContentResolver
) {

    private companion object {
        const val MAX_PROVIDER_BATCH = 200
    }

    private data class RestoredContactResult(
        val contact: Contact,
        val contactId: Long?,
        val rawContactId: Long?
    )

    // 2026 Best Practice: Defensive permission checks in data layer
    // These are safety nets - UI layer should request permissions before calling these methods
    private fun hasReadPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasWritePermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun hasReadWritePermissions(operation: String): Boolean {
        val canRead = hasReadPermission()
        val canWrite = hasWritePermission()
        if (!canRead || !canWrite) {
            Logger.w(
                "ContactsProviderSource",
                "READ/WRITE_CONTACTS permission not granted for $operation canRead=$canRead canWrite=$canWrite"
            )
            return false
        }
        return true
    }

    suspend fun getAllContacts(): List<Contact> = withContext(Dispatchers.IO) {
        // 2026 Best Practice: Defensive permission check
        if (!hasReadPermission()) {
            Logger.w("ContactsProviderSource", "READ_CONTACTS permission not granted")
            return@withContext emptyList()
        }
        val whatsAppIds = getWhatsAppContactIds()
        // 2026 Best Practice: Removed unused getContactAccountTypes() call
        // Account types are now fetched atomically in getContactsStreaming() via RawContactsEntity

        val contactsMap = mutableMapOf<Long, Contact>()

        // 1. Fetch Main Contacts (Source of Truth)
        contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)

            // 2026 Best Practice: Validate column indices before use
            if (idIdx < 0) return@use

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                // 2026 Best Practice: Consistent null handling for cursor strings
                val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null

                contactsMap[id] = Contact(
                    id = id,
                    name = name,
                    numbers = mutableListOf(),
                    emails = mutableListOf(),
                    normalizedNumber = null
                )
            }
        }

        // 2. Fetch Phones
        contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val normIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)

            // 2026 Best Practice: Validate required column indices
            if (idIdx < 0) return@use

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                // 2026 Best Practice: Consistent null handling with index validation
                val number = if (numIdx >= 0) cursor.getString(numIdx) else null
                val normalized = if (normIdx >= 0) cursor.getString(normIdx) else null

                contactsMap[id]?.let { contact ->
                    // Store RAW number in numbers list (for format detection)
                    if (!number.isNullOrBlank()) {
                        (contact.numbers as MutableList).add(number)
                    }
                    // Set normalizedNumber from Provider if available
                    if (!normalized.isNullOrBlank() && contact.normalizedNumber == null) {
                        contactsMap[id] = contact.copy(normalizedNumber = normalized)
                    }
                }
            }
        }

        // 3. Fetch Emails
        contentResolver.query(
             ContactsContract.CommonDataKinds.Email.CONTENT_URI,
             arrayOf(
                 ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                 ContactsContract.CommonDataKinds.Email.ADDRESS
             ),
             null,
             null,
             null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
            val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)

            // 2026 Best Practice: Validate required column indices
            if (idIdx < 0) return@use

            while(cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                // 2026 Best Practice: Consistent null handling with index validation
                val address = if (addrIdx >= 0) cursor.getString(addrIdx) else null
                if (!address.isNullOrBlank()) {
                    contactsMap[id]?.let { contact ->
                        (contact.emails as MutableList).add(address)
                    }
                }
            }
        }

        contactsMap.values.map { contact ->
             if (contact.normalizedNumber == null && contact.numbers.isNotEmpty()) {
                 contact.copy(normalizedNumber = contact.numbers.first())
             } else {
                 contact
             }
        }
    }

    suspend fun getWhatsAppContactIds(): Set<Long> = withContext(Dispatchers.IO) {
        val whatsAppIds = mutableSetOf<Long>()

        // 1. Broad Account check (captures GBWhatsApp, FMWhatsApp, Business, etc.)
        contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} LIKE ? AND ${ContactsContract.RawContacts.DELETED} = 0",
            arrayOf("%whatsapp%"),
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                if (id > 0) whatsAppIds.add(id)
            }
        }

        // 2. Broad MIME type check
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID),
            "${ContactsContract.Data.MIMETYPE} LIKE ? AND ${ContactsContract.RawContacts.DELETED} = 0",
            arrayOf("%whatsapp%"),
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                if (id > 0) whatsAppIds.add(id)
            }
        }

        whatsAppIds
    }

    suspend fun getTelegramContactIds(): Set<Long> = withContext(Dispatchers.IO) {
        val telegramIds = mutableSetOf<Long>()

        // Account check (Broad)
        contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            "${ContactsContract.RawContacts.ACCOUNT_TYPE} LIKE ? AND ${ContactsContract.RawContacts.DELETED} = 0",
            arrayOf("%telegram%"),
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                if (id > 0) telegramIds.add(id)
            }
        }

        // MIME check (Broad)
        contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID),
            "${ContactsContract.Data.MIMETYPE} LIKE ? AND ${ContactsContract.RawContacts.DELETED} = 0",
            arrayOf("%telegram%"),
            null
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                if (id > 0) telegramIds.add(id)
            }
        }

        telegramIds
    }

    private suspend fun getContactAccountTypes(): Map<Long, Pair<String?, String?>> = withContext(Dispatchers.IO) {
        val accountTypes = mutableMapOf<Long, Pair<String?, String?>>()

        contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(
                ContactsContract.RawContacts.CONTACT_ID,
                ContactsContract.RawContacts.ACCOUNT_TYPE,
                ContactsContract.RawContacts.ACCOUNT_NAME
            ),
            "${ContactsContract.RawContacts.DELETED} = 0",
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
            val typeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
            val nameIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)
            if (idIdx < 0) return@use

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIdx)
                val type = if (typeIdx >= 0) cursor.getString(typeIdx)?.takeIf { it.isNotBlank() } else null
                val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() } else null
                val existing = accountTypes[id]
                val shouldAssign = when {
                    existing == null -> true
                    isReadOnlySyncedAccount(existing.first) && !isReadOnlySyncedAccount(type) -> true
                    existing.first == null && type != null && !isReadOnlySyncedAccount(type) -> true
                    else -> false
                }
                if (shouldAssign) {
                    accountTypes[id] = Pair(type, name)
                }
            }
        }
        accountTypes
    }

    suspend fun getVerifiedContactIds(): List<Long> = withContext(Dispatchers.IO) {
        val ids = mutableListOf<Long>()
        contentResolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID),
            null,
            null,
            "${ContactsContract.Contacts._ID} ASC"
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            while (cursor.moveToNext()) {
                ids.add(cursor.getLong(idIdx))
            }
        }
        ids
    }

    suspend fun getContactsSnapshot(
        batchIds: List<Long>,
        whatsAppIds: Set<Long>,
        telegramIds: Set<Long>
    ): List<Contact> = getContactsSnapshotOrNull(batchIds, whatsAppIds, telegramIds) ?: emptyList()

    suspend fun getContactsSnapshotOrNull(
        batchIds: List<Long>,
        whatsAppIds: Set<Long>,
        telegramIds: Set<Long>
    ): List<Contact>? = withContext(Dispatchers.IO) {
        if (batchIds.isEmpty()) return@withContext emptyList()

        // 2026 Best Practice: Defensive permission check - return null so callers never evict Room cache on denial
        if (!hasReadPermission()) {
            Logger.w("ContactsProviderSource", "READ_CONTACTS permission not granted for snapshot")
            return@withContext null
        }

        try {
            val accountTypes = getContactAccountTypes()
            val contactsMap = LinkedHashMap<Long, Contact>()
            val editableNameByContact = HashMap<Long, String>()
            val editableOrgByContact = HashMap<Long, String>()
            val editableNicknameByContact = HashMap<Long, String>()
            val readOnlyNameByContact = HashMap<Long, String>()
            val readOnlyOrgByContact = HashMap<Long, String>()
            val readOnlyNicknameByContact = HashMap<Long, String>()
            val readOnlyNumbersByContact = HashMap<Long, MutableList<String>>()
            val readOnlyNormalizedByContact = HashMap<Long, String>()

            for (idChunk in batchIds.distinct().chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = idChunk.joinToString(",") { "?" }
                val selectionArgs = idChunk.map { it.toString() }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Contacts.CONTENT_URI,
                    arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
                    "${ContactsContract.Contacts._ID} IN ($placeholders)",
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
                    val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME)
                    if (idIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                        val accountPair = accountTypes[id]
                        contactsMap[id] = Contact(
                            id = id,
                            name = name,
                            numbers = mutableListOf(),
                            emails = mutableListOf(),
                            normalizedNumber = null,
                            isWhatsApp = id in whatsAppIds,
                            isTelegram = id in telegramIds,
                            accountType = accountPair?.first,
                            accountName = accountPair?.second
                        )
                    }
                }

                val nameMimeArgs = arrayOf(
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                    ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE
                ) + selectionArgs
                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data.CONTACT_ID,
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.Data.DATA1,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    "${ContactsContract.Data.MIMETYPE} IN (?, ?, ?) AND ${ContactsContract.Data.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0",
                    nameMimeArgs,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                    val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                    val data1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                    val accTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                    if (idIdx < 0 || mimeIdx < 0 || data1Idx < 0) return@use
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val mime = cursor.getString(mimeIdx) ?: continue
                        val value = cursor.getString(data1Idx)?.takeIf { it.isNotBlank() } ?: continue
                        val rowAccType = if (accTypeIdx >= 0) cursor.getString(accTypeIdx) else null
                        val isReadOnly = isReadOnlySyncedAccount(rowAccType)
                        when (mime) {
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> {
                                if (!isReadOnly) {
                                    if (!editableNameByContact.containsKey(id)) {
                                        editableNameByContact[id] = value
                                    }
                                } else if (!readOnlyNameByContact.containsKey(id)) {
                                    readOnlyNameByContact[id] = value
                                }
                            }
                            ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                                if (!isReadOnly) {
                                    if (!editableOrgByContact.containsKey(id)) {
                                        editableOrgByContact[id] = value.trim()
                                    }
                                } else if (!readOnlyOrgByContact.containsKey(id)) {
                                    readOnlyOrgByContact[id] = value.trim()
                                }
                            }
                            ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> {
                                if (!isReadOnly) {
                                    if (!editableNicknameByContact.containsKey(id)) {
                                        editableNicknameByContact[id] = value.trim()
                                    }
                                } else if (!readOnlyNicknameByContact.containsKey(id)) {
                                    readOnlyNicknameByContact[id] = value.trim()
                                }
                            }
                        }
                    }
                }

                contentResolver.query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0",
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val normIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                    val accTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                    if (idIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val contact = contactsMap[id] ?: continue
                        val rowAccType = if (accTypeIdx >= 0) cursor.getString(accTypeIdx) else null
                        val contactIsReadOnlyOnly = isReadOnlySyncedAccount(contact.accountType)
                        val number = if (numIdx >= 0) cursor.getString(numIdx) else null
                        val normalized = if (normIdx >= 0) cursor.getString(normIdx) else null
                        if (number.isNullOrBlank()) continue

                        if (!contactIsReadOnlyOnly && isReadOnlySyncedAccount(rowAccType)) {
                            val fallbackList = readOnlyNumbersByContact.getOrPut(id) { ArrayList() }
                            fallbackList.add(number)
                            if (fallbackList.size == 1 && !normalized.isNullOrBlank()) {
                                readOnlyNormalizedByContact[id] = normalized
                            }
                            continue
                        }

                        val numbersList = contact.numbers as MutableList
                        numbersList.add(number)
                        if (numbersList.size == 1 && !normalized.isNullOrBlank()) {
                            contactsMap[id] = contact.copy(normalizedNumber = normalized)
                        }
                    }
                }

                contentResolver.query(
                    ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                    arrayOf(
                        ContactsContract.CommonDataKinds.Email.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Email.ADDRESS,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0",
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.CONTACT_ID)
                    val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
                    val accTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                    if (idIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idIdx)
                        val contact = contactsMap[id] ?: continue
                        val rowAccType = if (accTypeIdx >= 0) cursor.getString(accTypeIdx) else null
                        val contactIsReadOnlyOnly = isReadOnlySyncedAccount(contact.accountType)
                        if (!contactIsReadOnlyOnly && isReadOnlySyncedAccount(rowAccType)) continue

                        val address = if (addrIdx >= 0) cursor.getString(addrIdx) else null
                        if (!address.isNullOrBlank()) {
                            (contact.emails as MutableList).add(address)
                        }
                    }
                }
            }

            contactsMap.values.map { contact ->
                val contactIsReadOnlyOnly = isReadOnlySyncedAccount(contact.accountType)
                val resolvedName = if (!contactIsReadOnlyOnly) {
                    editableNameByContact[contact.id]
                        ?: editableOrgByContact[contact.id]
                        ?: editableNicknameByContact[contact.id]
                } else {
                    readOnlyNameByContact[contact.id]
                        ?: readOnlyOrgByContact[contact.id]
                        ?: readOnlyNicknameByContact[contact.id]
                        ?: contact.name
                }
                val resolvedNumbers = if (contact.numbers.isNotEmpty()) {
                    contact.numbers
                } else {
                    readOnlyNumbersByContact[contact.id] ?: contact.numbers
                }
                val resolvedNormalized = if (contact.numbers.isNotEmpty()) {
                    contact.normalizedNumber ?: resolvedNumbers.firstOrNull()
                } else {
                    readOnlyNormalizedByContact[contact.id] ?: resolvedNumbers.firstOrNull()
                }
                contact.copy(
                    name = resolvedName,
                    numbers = resolvedNumbers,
                    normalizedNumber = resolvedNormalized
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error fetching contacts snapshot", e)
            null
        }
    }

    // Optimized Single-Pass Cursor Streaming (2026 Best Practice)
    // Fixed: Added error handling and flowOn for proper IO dispatching
    // 2026 Best Practice: Uses RawContactsEntity for atomic contact+account reads (Bug 5.5 fix)
    fun getContactsStreaming(batchSize: Int = 1000): kotlinx.coroutines.flow.Flow<List<Contact>> = kotlinx.coroutines.flow.flow {
        // 2026 Best Practice: Defensive permission check
        if (!hasReadPermission()) {
            Logger.w("ContactsProviderSource", "READ_CONTACTS permission not granted for streaming")
            return@flow // Empty flow
        }

        try {
        // 2026 Best Practice: Use RawContactsEntity for atomic reads of contact data + account info
        // This eliminates the race condition where account info could become stale between queries
        val uri = ContactsContract.RawContactsEntity.CONTENT_URI
        val projection = arrayOf(
            ContactsContract.RawContactsEntity.CONTACT_ID,
            ContactsContract.RawContactsEntity.DATA1, // Generic data column (name, phone, email based on mimetype)
            ContactsContract.RawContactsEntity.MIMETYPE,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
            ContactsContract.CommonDataKinds.Email.ADDRESS,
            // 2026 Best Practice: Account info in same query - atomic read
            ContactsContract.RawContacts.ACCOUNT_TYPE,
            ContactsContract.RawContacts.ACCOUNT_NAME
        )
        // Sort by CONTACT_ID to group rows for the same contact together - CRITICAL for O(1) processing
        val sortOrder = "${ContactsContract.RawContactsEntity.CONTACT_ID} ASC"
        val selection = "${ContactsContract.RawContacts.DELETED} = 0 AND (" +
            "${ContactsContract.RawContactsEntity.MIMETYPE} IS NULL OR " +
            "${ContactsContract.RawContactsEntity.MIMETYPE} LIKE ? OR " +
            "${ContactsContract.RawContactsEntity.MIMETYPE} LIKE ? OR " +
            "${ContactsContract.RawContactsEntity.MIMETYPE} IN (?, ?, ?, ?, ?, ?, ?, ?)" +
            ")"
        val selectionArgs = arrayOf(
            "%whatsapp%",
            "%telegram%",
            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
            ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE
        )

        val batch = ArrayList<Contact>(batchSize)
        val whatsAppIds = getWhatsAppContactIds()
        val telegramIds = getTelegramContactIds()
        // 2026 Best Practice: No separate getContactAccountTypes() call needed - extracted atomically below

        var currentId = -1L
        var currentHasEditableRaw = false
        var currentName: String? = null
        var currentNameFromEditable = false
        var currentOrgName: String? = null
        var currentNickname: String? = null
        var readOnlyFallbackName: String? = null
        var readOnlyFallbackOrgName: String? = null
        var readOnlyFallbackNickname: String? = null
        val currentNumbers = mutableListOf<String>()
        var currentNormalizedNumber: String? = null
        val readOnlyNumbers = mutableListOf<String>()
        var readOnlyNormalizedNumber: String? = null
        val currentEmails = mutableListOf<String>()
        val readOnlyEmails = mutableListOf<String>()
        // 2026 Best Practice: Account info extracted atomically from same cursor
        var currentAccountType: String? = null
        var currentAccountName: String? = null

        fun buildCurrentContact(): Contact {
            val resolvedName = if (currentHasEditableRaw) {
                currentName?.takeIf { it.isNotBlank() }
                    ?: currentOrgName?.takeIf { it.isNotBlank() }
                    ?: currentNickname?.takeIf { it.isNotBlank() }
            } else {
                readOnlyFallbackName?.takeIf { it.isNotBlank() }
                    ?: readOnlyFallbackOrgName?.takeIf { it.isNotBlank() }
                    ?: readOnlyFallbackNickname?.takeIf { it.isNotBlank() }
            }
            val useEditableNumbers = currentHasEditableRaw && currentNumbers.isNotEmpty()
            val resolvedNumbers = if (useEditableNumbers) {
                ArrayList(currentNumbers)
            } else {
                ArrayList(readOnlyNumbers)
            }
            val resolvedNormalized = if (useEditableNumbers) {
                currentNormalizedNumber ?: resolvedNumbers.firstOrNull()
            } else {
                readOnlyNormalizedNumber ?: resolvedNumbers.firstOrNull()
            }
            val resolvedEmails = if (currentHasEditableRaw) {
                ArrayList(currentEmails)
            } else {
                ArrayList(readOnlyEmails)
            }
            return Contact(
                id = currentId,
                name = resolvedName,
                numbers = resolvedNumbers,
                emails = resolvedEmails,
                normalizedNumber = resolvedNormalized,
                isWhatsApp = currentId in whatsAppIds,
                isTelegram = currentId in telegramIds,
                isJunk = false,
                junkType = null,
                duplicateType = null,
                accountType = currentAccountType,
                accountName = currentAccountName,
                isSensitive = false,
                sensitiveDescription = null,
                formatIssue = null
            )
        }

        contentResolver.query(uri, projection, selection, selectionArgs, sortOrder)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.RawContactsEntity.CONTACT_ID)
            val data1Idx = cursor.getColumnIndex(ContactsContract.RawContactsEntity.DATA1)
            val mimeIdx = cursor.getColumnIndex(ContactsContract.RawContactsEntity.MIMETYPE)
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            val normIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
            val emailIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
            // 2026 Best Practice: Account indices for atomic read
            val accountTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
            val accountNameIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)

            // 2026 Best Practice: Cooperative cancellation counter for large cursor iterations
            var iterationCount = 0

            while (cursor.moveToNext()) {
                // 2026 Best Practice: Check for cancellation every 100 rows
                // This ensures the flow can be cancelled even during long cursor iterations
                if (++iterationCount % 100 == 0) {
                    currentCoroutineContext().ensureActive()
                }

                val id = cursor.getLong(idIdx)
                if (id <= 0L) continue

                if (id != currentId) {
                    // Emit previous contact
                    if (currentId != -1L) {
                        batch.add(buildCurrentContact())
                        if (batch.size >= batchSize) {
                            emit(ArrayList(batch))
                            batch.clear()
                        }
                    }
                    // Reset for new contact
                    currentId = id
                    currentHasEditableRaw = false
                    currentName = null
                    currentNameFromEditable = false
                    currentOrgName = null
                    currentNickname = null
                    readOnlyFallbackName = null
                    readOnlyFallbackOrgName = null
                    readOnlyFallbackNickname = null
                    currentNumbers.clear()
                    currentNormalizedNumber = null
                    readOnlyNumbers.clear()
                    readOnlyNormalizedNumber = null
                    currentEmails.clear()
                    readOnlyEmails.clear()
                    currentAccountType = null
                    currentAccountName = null
                }

                // Prefer editable non-WhatsApp/Telegram account metadata when an aggregated contact
                // links an editable Google/Local raw contact with a read-only messenger raw contact.
                val accType = if (accountTypeIdx >= 0) cursor.getString(accountTypeIdx) else null
                val accName = if (accountNameIdx >= 0) cursor.getString(accountNameIdx) else null
                val isReadOnlyRow = isReadOnlySyncedAccount(accType)
                if (!isReadOnlyRow) {
                    if (!currentHasEditableRaw && isReadOnlySyncedAccount(currentAccountType)) {
                        currentAccountType = null
                        currentAccountName = null
                    }
                    currentHasEditableRaw = true
                    if (!accType.isNullOrBlank() && currentAccountType == null) {
                        currentAccountType = accType
                        currentAccountName = accName
                    }
                } else if (!currentHasEditableRaw && currentAccountType == null && !accType.isNullOrBlank()) {
                    currentAccountType = accType
                    currentAccountName = accName
                }

                val mimeType = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                when (mimeType) {
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE -> {
                        val name = if (data1Idx >= 0) cursor.getString(data1Idx) else null
                        if (!name.isNullOrBlank()) {
                            if (!isReadOnlyRow) {
                                if (!currentNameFromEditable || currentName.isNullOrBlank()) {
                                    currentName = name
                                    currentNameFromEditable = true
                                }
                            } else if (readOnlyFallbackName.isNullOrBlank()) {
                                readOnlyFallbackName = name
                            }
                        }
                    }
                    ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                        val org = if (data1Idx >= 0) cursor.getString(data1Idx)?.trim() else null
                        if (!org.isNullOrBlank()) {
                            if (!isReadOnlyRow) {
                                if (currentOrgName.isNullOrBlank()) {
                                    currentOrgName = org
                                }
                            } else if (readOnlyFallbackOrgName.isNullOrBlank()) {
                                readOnlyFallbackOrgName = org
                            }
                        }
                    }
                    ContactsContract.CommonDataKinds.Nickname.CONTENT_ITEM_TYPE -> {
                        val nickname = if (data1Idx >= 0) cursor.getString(data1Idx)?.trim() else null
                        if (!nickname.isNullOrBlank()) {
                            if (!isReadOnlyRow) {
                                if (currentNickname.isNullOrBlank()) {
                                    currentNickname = nickname
                                }
                            } else if (readOnlyFallbackNickname.isNullOrBlank()) {
                                readOnlyFallbackNickname = nickname
                            }
                        }
                    }
                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> {
                        val num = if (numIdx >= 0) cursor.getString(numIdx) else null  // RAW number
                        val norm = if (normIdx >= 0) cursor.getString(normIdx) else null  // Normalized (with +)
                        if (!num.isNullOrBlank()) {
                            if (!isReadOnlyRow) {
                                currentNumbers.add(num)
                                // Only assign normalized number from the first primary phone row
                                if (currentNumbers.size == 1 && !norm.isNullOrBlank()) {
                                    currentNormalizedNumber = norm
                                }
                            } else {
                                readOnlyNumbers.add(num)
                                if (readOnlyNumbers.size == 1 && !norm.isNullOrBlank()) {
                                    readOnlyNormalizedNumber = norm
                                }
                            }
                        }
                    }
                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                        val email = if (emailIdx >= 0) cursor.getString(emailIdx) else null
                        if (!email.isNullOrBlank()) {
                            if (!isReadOnlyRow) {
                                currentEmails.add(email)
                            } else {
                                readOnlyEmails.add(email)
                            }
                        }
                    }
                }
            }

            // Emit last one
            if (currentId != -1L) {
                batch.add(buildCurrentContact())
            }
            if (batch.isNotEmpty()) {
                emit(batch)
            }
        }
        } catch (e: SecurityException) {
            Logger.e("ContactsProviderSource", "Permission denied: ${e.message}")
            // Don't emit - caller should handle empty flow
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error streaming contacts: ${e.message}")
            throw e // Re-throw for upstream handling
        }
    }.flowOn(Dispatchers.IO) // 2026 Best Practice: Ensure IO dispatcher for ContentProvider

    suspend fun getRawContactCount(): Int = withContext(Dispatchers.IO) {
        var count = 0
        try {
            contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                null,
                null,
                null,
                null
            )?.use { count = it.count }
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error counting raw contacts", e)
        }
        count
    }

    private fun lookupRawContactIdsByContactId(contactIds: List<Long>): Map<Long, List<Long>> {
        if (contactIds.isEmpty()) return emptyMap()

        val rawContactIdsByContactId = linkedMapOf<Long, MutableList<Long>>()
        for (idChunk in contactIds.distinct().chunked(MAX_PROVIDER_BATCH)) {
            val placeholders = idChunk.joinToString(",") { "?" }
            val selection = "${ContactsContract.RawContacts.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0"
            val selectionArgs = idChunk.map { it.toString() }.toTypedArray()

            contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.RawContacts._ID,
                    ContactsContract.RawContacts.CONTACT_ID
                ),
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val rawIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts._ID)
                val contactIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
                if (rawIdIdx < 0 || contactIdIdx < 0) return@use

                while (cursor.moveToNext()) {
                    val contactId = cursor.getLong(contactIdIdx)
                    val rawContactId = cursor.getLong(rawIdIdx)
                    rawContactIdsByContactId.getOrPut(contactId) { mutableListOf() }.add(rawContactId)
                }
            }
        }

        return rawContactIdsByContactId
    }

    // Pin the exact source row and version. An edited, synced or newly linked card
    // must be reviewed again before permanent removal.
    /** Null selects all live rows for the start of a full scan. */
    suspend fun trashTokens(ids: List<Long>? = null): Map<Long, String> = withContext(Dispatchers.IO) {
        val tokens = mutableMapOf<Long, String>()
        val batches = ids?.distinct()?.chunked(MAX_PROVIDER_BATCH) ?: listOf(null)
        batches.forEach { batch ->
            val selection = if (batch == null) "${Raw.DELETED}=0"
                else "${Raw.CONTACT_ID} IN (${batch.joinToString()}) AND ${Raw.DELETED}=0"
            contentResolver.query(Raw.CONTENT_URI, arrayOf(Raw.CONTACT_ID, Raw._ID, Raw.VERSION),
                selection, null, null)
                ?.use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        if (id in tokens) {
                            tokens[id] = ""
                            continue
                        }
                        tokens[id] = "${cursor.getLong(1)}:${cursor.getLong(2)}"
                    }
                } ?: return@withContext emptyMap()
        }
        tokens.filterValues { it.isNotBlank() }
    }

    suspend fun purge(cards: List<Contact>): Boolean = withContext(Dispatchers.IO) {
        if (!hasReadWritePermissions("purge") || cards.isEmpty()) return@withContext false

        val parsedTokens = ArrayList<Pair<String, String>>(cards.size)
        for (card in cards) {
            val token = card.platform_uid?.split(':') ?: return@withContext false
            if (token.size != 2 || token[0].isBlank() || token[1].isBlank()) return@withContext false
            parsedTokens.add(token[0] to token[1])
        }

        // Each card emits 1 assert + 1 delete = 2 ContentProviderOperations.
        // Keep each IPC transaction <= MAX_PROVIDER_BATCH (200 ops = 100 cards).
        val cardsPerBatch = MAX_PROVIDER_BATCH / 2
        try {
            var offset = 0
            while (offset < cards.size) {
                val end = minOf(offset + cardsPerBatch, cards.size)
                val ops = ArrayList<ContentProviderOperation>((end - offset) * 2)
                for (i in offset until end) {
                    val card = cards[i]
                    val (rawId, version) = parsedTokens[i]
                    ops += ContentProviderOperation.newAssertQuery(Raw.CONTENT_URI)
                        .withSelection("${Raw.CONTACT_ID}=? AND ${Raw.DELETED}=0", arrayOf(card.id.toString()))
                        .withExpectedCount(1)
                        .withValue(Raw._ID, rawId)
                        .withValue(Raw.VERSION, version)
                        .build()
                }
                for (i in offset until end) {
                    val (rawId, version) = parsedTokens[i]
                    ops += ContentProviderOperation.newDelete(Raw.CONTENT_URI)
                        .withSelection("${Raw._ID}=? AND ${Raw.VERSION}=?", arrayOf(rawId, version))
                        .withExpectedCount(1)
                        .build()
                }
                contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                offset = end
            }
            true
        } catch (_: OperationApplicationException) {
            // A source changed between the review and the provider transaction.
            false
        } catch (e: RemoteException) {
            Logger.e("ContactsProviderSource", "RemoteException during purge", e)
            false
        }
    }

    // Link source records, never copy fields or remove an account's card.
    suspend fun linkContacts(ids: List<Long>, tokens: Map<Long, String>, journal: suspend (List<Long>) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            if (!hasReadWritePermissions("link") || ids.size !in 2..20) return@withContext false
            val raw = singleRawIds(ids, lookupRawContactIdsByContactId(ids)) ?: return@withContext false
            if (tokens != trashTokens(ids) || raw.indices.any { tokens[ids[it]]?.substringBefore(':') != raw[it].toString() }) return@withContext false
            changeLinks(raw, ids, tokens, journal)
        }

    suspend fun unlinkContacts(raw: List<Long>): Boolean = withContext(Dispatchers.IO) {
        if (!hasReadWritePermissions("unlink") || raw.size !in 2..20 ||
            raw.distinct().size != raw.size || raw.any { it <= 0 }) return@withContext false
        changeLinks(raw, null, emptyMap()) {}
    }

    private fun parents(raw: List<Long>): List<Long>? {
        val result = mutableMapOf<Long, Long>()
        contentResolver.query(Raw.CONTENT_URI, arrayOf(Raw._ID, Raw.CONTACT_ID),
            "${Raw._ID} IN (${raw.joinToString()}) AND ${Raw.DELETED}=0", null, null)?.use { cursor ->
            while (cursor.moveToNext()) result[cursor.getLong(0)] = cursor.getLong(1)
        }
        return raw.map { result[it]?.takeIf { id -> id > 0 } ?: return null }
    }

    private suspend fun changeLinks(raw: List<Long>, expected: List<Long>?, tokens: Map<Long, String>, journal: suspend (List<Long>) -> Unit): Boolean {
        val linking = expected != null
        val before = parents(raw) ?: return false
        if (linking && expected != before) return false
        val members = lookupRawContactIdsByContactId(before.distinct()).values.flatten()
        if (members.toSet() != raw.toSet()) return false
        val operations = arrayListOf<ContentProviderOperation>()
        raw.forEachIndexed { index, id ->
            operations += ContentProviderOperation.newAssertQuery(Raw.CONTENT_URI)
                .withSelection("${Raw._ID}=? AND ${Raw.CONTACT_ID}=? AND ${Raw.DELETED}=0",
                    arrayOf(id.toString(), before[index].toString())).withExpectedCount(1)
                .apply { if (linking) withValue(Raw.VERSION, tokens.getValue(before[index]).substringAfter(':')) }
                .build()
        }
        val changes = arrayListOf<ContentProviderOperation>()
        for (i in raw.indices) for (j in i + 1 until raw.size) {
            val a = raw[i]
            val b = raw[j]
            val where = "(${Rules.RAW_CONTACT_ID1}=$a AND ${Rules.RAW_CONTACT_ID2}=$b) OR " +
                "(${Rules.RAW_CONTACT_ID1}=$b AND ${Rules.RAW_CONTACT_ID2}=$a)"
            val rule = contentResolver.query(Rules.CONTENT_URI, arrayOf(Rules.TYPE), where, null, null)
                ?.use { if (it.moveToFirst()) it.getInt(0) else Rules.TYPE_AUTOMATIC } ?: return false
            if (linking && rule != Rules.TYPE_AUTOMATIC) return false
            if (!linking && rule == Rules.TYPE_KEEP_SEPARATE) return false
            if (!linking && rule == Rules.TYPE_AUTOMATIC) continue
            operations += ContentProviderOperation.newAssertQuery(Rules.CONTENT_URI)
                .withSelection(where, null).withExpectedCount(if (linking) 0 else 1)
                .apply { if (!linking) withValue(Rules.TYPE, Rules.TYPE_KEEP_TOGETHER) }.build()
            changes += ContentProviderOperation.newUpdate(Rules.CONTENT_URI)
                .withValue(Rules.RAW_CONTACT_ID1, a).withValue(Rules.RAW_CONTACT_ID2, b)
                .withValue(Rules.TYPE, if (linking) Rules.TYPE_KEEP_TOGETHER else Rules.TYPE_AUTOMATIC)
                .withExpectedCount(1).build()
        }
        try {
            if (changes.isNotEmpty()) {
                contentResolver.applyBatch(ContactsContract.AUTHORITY, operations.apply { addAll(changes) })
            }
        } catch (_: OperationApplicationException) {
            return false
        } catch (e: RemoteException) {
            Logger.e("ContactsProviderSource", "RemoteException during changeLinks", e)
            return false
        } catch (e: SecurityException) {
            Logger.e("ContactsProviderSource", "SecurityException during changeLinks", e)
            return false
        }
        val after = parents(raw) ?: return false
        val succeeded = after.distinct().size == if (linking) 1 else raw.size
        if (succeeded && linking) {
            journal(raw)
        }
        return succeeded
    }

    suspend fun updateMultipleContactNumbers(updates: Map<Long, String>): Boolean = withContext(Dispatchers.IO) {
        if (updates.isEmpty()) return@withContext true

        // 2026 Best Practice: This write path also queries Data rows before updating.
        if (!hasReadWritePermissions("update")) {
            return@withContext false
        }

        val contactIds = updates.keys.toList()
        val allOps = ArrayList<android.content.ContentProviderOperation>()

        // 1. Process in chunks of 200 (Large enough for throughput, small enough for IPC limits)
        contactIds.chunked(200).forEach { batchIds ->
            // 2026 Best Practice: Use parameterized queries to prevent SQL injection
            val placeholders = batchIds.joinToString(",") { "?" }
            val selection = "${ContactsContract.Data.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.Data.MIMETYPE} = ?"
            val selectionArgs = batchIds.map { it.toString() }.toTypedArray() + ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE

            val ops = ArrayList<android.content.ContentProviderOperation>()

            contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(ContactsContract.Data._ID, ContactsContract.Data.CONTACT_ID),
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val dataIdIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                val contactIdIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)

                while (cursor.moveToNext()) {
                    val dataId = cursor.getLong(dataIdIdx)
                    val contactId = cursor.getLong(contactIdIdx)
                    val newNumber = updates[contactId]

                    if (newNumber != null) {
                        ops.add(
                            android.content.ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                                .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()))
                                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, newNumber)
                                .build()
                        )
                    }
                }
            }
            allOps.addAll(ops)
        }

        if (allOps.isEmpty()) {
            Logger.e("ContactsProviderSource", "No provider update operations were created for ${updates.size} requested contacts")
            return@withContext false
        }

        // 2. Apply in chunky batches of 400
        // 2026 Best Practice: Catch specific exceptions from applyBatch
        var success = true
        allOps.chunked(400).forEach { batch ->
            try {
                val results = contentResolver.applyBatch(ContactsContract.AUTHORITY, ArrayList(batch))
                val updatedRows = results.sumOf { result -> result.count ?: 0 }
                if (updatedRows != batch.size) {
                    Logger.e(
                        "ContactsProviderSource",
                        "Bulk update affected $updatedRows of ${batch.size} requested data rows"
                    )
                    success = false
                }
            } catch (e: RemoteException) {
                Logger.e("ContactsProviderSource", "Remote error in bulk update", e)
                success = false
            } catch (e: OperationApplicationException) {
                Logger.e("ContactsProviderSource", "Operation error in bulk update", e)
                success = false
            }
        }
        success
    }

    suspend fun normalizeContactNumbers(
        contactIds: List<Long>,
        normalizer: (rawNumber: String, providerNormalizedNumber: String?) -> String?
    ): Set<Long> = withContext(Dispatchers.IO) {
        val distinctContactIds = contactIds.distinct()
        if (distinctContactIds.isEmpty()) return@withContext emptySet()

        if (!hasReadWritePermissions("normalization")) {
            return@withContext emptySet()
        }

        val updatedContactIds = linkedSetOf<Long>()
        var processedCount = 0
        var rowsRead = 0
        var plannedUpdates = 0
        var affectedRows = 0

        Logger.i("ContactsProviderSource", "normalizeContactNumbers started requested=${distinctContactIds.size}")

        try {
            distinctContactIds.chunked(MAX_PROVIDER_BATCH).forEachIndexed { batchIndex, batchIds ->
                currentCoroutineContext().ensureActive()
                processedCount += batchIds.size

                val placeholders = batchIds.joinToString(",") { "?" }
                val selection = "${ContactsContract.Data.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.Data.MIMETYPE} = ?"
                val selectionArgs = batchIds.map { it.toString() }.toTypedArray() + ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                val rows = ArrayList<PhoneNumberUpdatePlanner.PhoneRow>(batchIds.size)

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data._ID,
                        ContactsContract.Data.CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER,
                        ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    selection,
                    selectionArgs,
                    null
                )?.use { cursor ->
                    val dataIdIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                    val contactIdIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                    val numberIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val normalizedIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                    val accountTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)

                    if (dataIdIdx < 0 || contactIdIdx < 0 || numberIdx < 0) {
                        Logger.e(
                            "ContactsProviderSource",
                            "normalizeContactNumbers missing required columns dataId=$dataIdIdx contactId=$contactIdIdx number=$numberIdx"
                        )
                        return@use
                    }

                    while (cursor.moveToNext()) {
                        val accountType = if (accountTypeIdx >= 0) cursor.getString(accountTypeIdx) else null
                        if (isReadOnlySyncedAccount(accountType)) continue
                        rows.add(
                            PhoneNumberUpdatePlanner.PhoneRow(
                                dataId = cursor.getLong(dataIdIdx),
                                contactId = cursor.getLong(contactIdIdx),
                                rawNumber = cursor.getString(numberIdx).orEmpty(),
                                providerNormalizedNumber = if (normalizedIdx >= 0) cursor.getString(normalizedIdx) else null
                            )
                        )
                    }
                }

                rowsRead += rows.size
                val updates = PhoneNumberUpdatePlanner.planUpdates(rows, normalizer)
                plannedUpdates += updates.size

                Logger.d(
                    "ContactsProviderSource",
                    "normalizeContactNumbers batch=${batchIndex + 1} requested=${batchIds.size} rows=${rows.size} planned=${updates.size}"
                )

                updates.chunked(400).forEach { updateChunk ->
                    currentCoroutineContext().ensureActive()

                    val operations = ArrayList<android.content.ContentProviderOperation>(updateChunk.size)
                    updateChunk.forEach { update ->
                        operations.add(
                            android.content.ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                                .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(update.dataId.toString()))
                                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, update.targetNumber)
                                .build()
                        )
                    }

                    try {
                        val results = contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                        var chunkAffectedRows = 0
                        results.forEachIndexed { index, result ->
                            val count = result.count ?: 0
                            chunkAffectedRows += count
                            if (count > 0) {
                                updatedContactIds.add(updateChunk[index].contactId)
                            }
                        }
                        affectedRows += chunkAffectedRows

                        if (chunkAffectedRows != updateChunk.size) {
                            Logger.w(
                                "ContactsProviderSource",
                                "Normalization partially updated $chunkAffectedRows of ${updateChunk.size} phone rows"
                            )
                        }
                    } catch (e: RemoteException) {
                        Logger.e("ContactsProviderSource", "Remote error normalizing ${updateChunk.size} phone rows", e)
                    } catch (e: OperationApplicationException) {
                        Logger.e("ContactsProviderSource", "Operation error normalizing ${updateChunk.size} phone rows", e)
                    }
                }
            }
        } catch (e: CancellationException) {
            Logger.w(
                "ContactsProviderSource",
                "normalizeContactNumbers cancelled processed=$processedCount/${distinctContactIds.size} rows=$rowsRead planned=$plannedUpdates updated=${updatedContactIds.size} reason=${e.message ?: "none"}"
            )
            throw e
        }

        Logger.i(
            "ContactsProviderSource",
            "normalizeContactNumbers finished requested=${distinctContactIds.size} processed=$processedCount rows=$rowsRead planned=$plannedUpdates affectedRows=$affectedRows updated=${updatedContactIds.size}"
        )

        updatedContactIds
    }

    suspend fun updateContactNumber(contactId: Long, newNumber: String): Boolean = updateMultipleContactNumbers(mapOf(contactId to newNumber))

    suspend fun restoreContacts(contacts: List<Contact>): Boolean = withContext(Dispatchers.IO) {
        if (contacts.isEmpty()) return@withContext true
        restoreContactsInternal(contacts) != null
    }

    private fun restoreContactsInternal(contacts: List<Contact>): List<RestoredContactResult>? {
        if (contacts.isEmpty()) return emptyList()

        if (!hasWritePermission()) {
            Logger.w("ContactsProviderSource", "WRITE_CONTACTS permission not granted for restore")
            return null
        }

        val results = mutableListOf<RestoredContactResult>()
        try {
            contacts.forEach { contact ->
                val operations = buildRestoreOperations(contact)
                val providerResults = contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                val rawContactId = providerResults.firstOrNull()?.uri?.lastPathSegment?.toLongOrNull()
                if (rawContactId == null) {
                    Logger.e("ContactsProviderSource", "Restore completed without a raw contact ID for ${contact.name ?: "unnamed contact"}")
                    rollbackRestoredContacts(results)
                    return null
                }
                val contactId = try {
                    lookupContactIdForRawContact(rawContactId)
                } catch (e: SecurityException) {
                    Logger.w("ContactsProviderSource", "READ_CONTACTS permission not granted for restored contact lookup; falling back to raw contact ID")
                    null
                }
                results.add(
                    RestoredContactResult(
                        contact = contact,
                        contactId = contactId,
                        rawContactId = rawContactId
                    )
                )
            }
        } catch (e: RemoteException) {
            Logger.e("ContactsProviderSource", "Remote error restoring contacts", e)
            rollbackRestoredContacts(results)
            return null
        } catch (e: OperationApplicationException) {
            Logger.e("ContactsProviderSource", "Operation error restoring contacts", e)
            rollbackRestoredContacts(results)
            return null
        }
        return results
    }

    private fun buildRestoreOperations(contact: Contact): ArrayList<android.content.ContentProviderOperation> {
        val operations = ArrayList<android.content.ContentProviderOperation>()

        val rawContactInsertIndex = operations.size
        operations.add(
            android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, contact.accountType)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, contact.accountName)
                .build()
        )

        if (!contact.name.isNullOrBlank()) {
            operations.add(
                android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactInsertIndex)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contact.name)
                    .build()
            )
        }

        contact.numbers.forEach { number ->
            operations.add(
                android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactInsertIndex)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build()
            )
        }

        contact.emails.forEach { email ->
            operations.add(
                android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawContactInsertIndex)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                    .withValue(ContactsContract.CommonDataKinds.Email.TYPE, ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                    .build()
            )
        }

        return operations
    }

    private fun lookupContactIdForRawContact(rawContactId: Long): Long? {
        return contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            "${ContactsContract.RawContacts._ID} = ?",
            arrayOf(rawContactId.toString()),
            null
        )?.use { cursor ->
            val contactIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
            if (contactIdIdx < 0 || !cursor.moveToFirst()) {
                null
            } else {
                cursor.getLong(contactIdIdx).takeIf { it > 0 }
            }
        }
    }

    private fun rollbackRestoredContacts(restoredContacts: List<RestoredContactResult>) {
        restoredContacts.asReversed().forEach { restoredContact ->
            val rawContactId = restoredContact.rawContactId
            if (rawContactId == null) {
                Logger.e(
                    "ContactsProviderSource",
                    "Unable to rollback restored contact ${restoredContact.contact.name ?: "unnamed contact"} because no raw contact ID was available"
                )
                return@forEach
            }

            val rawContactUri = ContactsContract.RawContacts.CONTENT_URI.buildUpon()
                .appendPath(rawContactId.toString())
                .build()
            try {
                val deletedRows = contentResolver.delete(rawContactUri, null, null)
                if (deletedRows > 0) {
                    Logger.i(
                        "ContactsProviderSource",
                        "Rolled back restored contact ${restoredContact.contact.name ?: "unnamed contact"} via raw contact delete"
                    )
                } else {
                    Logger.e(
                        "ContactsProviderSource",
                        "Rollback via raw contact delete failed for restored contact ${restoredContact.contact.name ?: "unnamed contact"}"
                    )
                }
            } catch (e: Exception) {
                Logger.e(
                    "ContactsProviderSource",
                    "Rollback via raw contact delete threw for restored contact ${restoredContact.contact.name ?: "unnamed contact"}",
                    e
                )
            }
        }
    }

    /**
     * Batch-insert new contacts efficiently using chunked ContentProviderOperation batches.
     * Avoids per-contact IPC overhead when saving hundreds or thousands of WhatsApp contacts.
     */
    suspend fun insertContactsBatch(contacts: List<Contact>): Boolean {
        if (contacts.isEmpty()) return true
        return insertContactsBatchDetailed(contacts) == contacts.size
    }

    /**
     * Batch-insert contacts with per-contact fallback if a batch fails, returning the exact
     * number of contacts committed to ContactsContract so partial commits can be reconciled.
     */
    suspend fun insertContactsBatchDetailed(contacts: List<Contact>): Int = withContext(Dispatchers.IO) {
        if (contacts.isEmpty()) return@withContext 0
        if (!hasWritePermission()) {
            Logger.w("ContactsProviderSource", "WRITE_CONTACTS permission not granted for insertContactsBatch")
            return@withContext 0
        }

        var committedContacts = 0
        val pendingChunkContacts = ArrayList<Contact>()
        val operations = ArrayList<android.content.ContentProviderOperation>()

        fun appendContactOperations(
            targetOps: ArrayList<android.content.ContentProviderOperation>,
            contact: Contact
        ) {
            val rawInsertIndex = targetOps.size
            targetOps.add(
                android.content.ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, contact.accountType)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, contact.accountName)
                    .build()
            )

            if (!contact.name.isNullOrBlank()) {
                targetOps.add(
                    android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawInsertIndex)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                        )
                        .withValue(
                            ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME,
                            contact.name
                        )
                        .build()
                )
            }

            for (number in contact.numbers) {
                if (number.isBlank()) continue
                targetOps.add(
                    android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawInsertIndex)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number)
                        .withValue(
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                        )
                        .build()
                )
            }

            for (email in contact.emails) {
                if (email.isBlank()) continue
                targetOps.add(
                    android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawInsertIndex)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                        .withValue(
                            ContactsContract.CommonDataKinds.Email.TYPE,
                            ContactsContract.CommonDataKinds.Email.TYPE_OTHER
                        )
                        .build()
                )
            }
        }

        fun flushPendingChunk() {
            if (operations.isEmpty()) return
            val chunkSnapshot = pendingChunkContacts.toList()
            val opsSnapshot = ArrayList(operations)
            operations.clear()
            pendingChunkContacts.clear()

            try {
                contentResolver.applyBatch(ContactsContract.AUTHORITY, opsSnapshot)
                committedContacts += chunkSnapshot.size
            } catch (batchErr: Exception) {
                if (batchErr is CancellationException) throw batchErr
                Logger.w("ContactsProviderSource", "Batch insert failed (${batchErr.message}); retrying per contact")
                for (single in chunkSnapshot) {
                    try {
                        val singleOps = ArrayList<android.content.ContentProviderOperation>()
                        appendContactOperations(singleOps, single)
                        contentResolver.applyBatch(ContactsContract.AUTHORITY, singleOps)
                        committedContacts++
                    } catch (singleErr: Exception) {
                        if (singleErr is CancellationException) throw singleErr
                        Logger.e("ContactsProviderSource", "Failed to insert single contact", singleErr)
                    }
                }
            }
        }

        try {
            for (contact in contacts) {
                currentCoroutineContext().ensureActive()
                val contactOpsCount = 2 + contact.numbers.size + contact.emails.size
                if (operations.isNotEmpty() && operations.size + contactOpsCount > MAX_PROVIDER_BATCH) {
                    flushPendingChunk()
                }
                appendContactOperations(operations, contact)
                pendingChunkContacts.add(contact)
            }

            if (operations.isNotEmpty()) {
                flushPendingChunk()
            }
            committedContacts
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            Logger.e("ContactsProviderSource", "Permission error batch inserting contacts", e)
            committedContacts
        }
    }

    /**
     * Update display names in-place for existing editable contacts (e.g. number-only saved contacts).
     */
    suspend fun updateContactDisplayNames(
        updates: Map<Long, String>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean {
        val nonBlank = updates.mapValues { (_, v) -> v.trim().takeIf { it.isNotEmpty() } }
            .filterValues { it != null }
        if (nonBlank.isEmpty()) return updates.isEmpty()
        return applyContactDisplayNames(
            updates = nonBlank,
            requireAllSaved = false,
            onBatchCommitted = onBatchCommitted
        )
    }

    /**
     * Restore or update display names in-place for editable contacts.
     * Null or blank target names delete StructuredName rows so originally unnamed contacts can be restored.
     */
    suspend fun restoreContactDisplayNames(
        updates: Map<Long, String?>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean = applyContactDisplayNames(
        updates = updates,
        requireAllSaved = true,
        onBatchCommitted = onBatchCommitted
    )

    private suspend fun applyContactDisplayNames(
        updates: Map<Long, String?>,
        requireAllSaved: Boolean,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        if (updates.isEmpty()) return@withContext true
        if (!hasReadWritePermissions("restoreContactDisplayNames")) return@withContext false

        try {
            val rawContactToNewName = LinkedHashMap<Long, String?>()
            val resolvedContactIds = HashSet<Long>()

            for (idChunk in updates.keys.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = idChunk.joinToString(",") { "?" }
                val args = idChunk.map { it.toString() }.toTypedArray()

                contentResolver.query(
                    ContactsContract.RawContacts.CONTENT_URI,
                    arrayOf(
                        ContactsContract.RawContacts._ID,
                        ContactsContract.RawContacts.CONTACT_ID,
                        ContactsContract.RawContacts.ACCOUNT_TYPE
                    ),
                    "${ContactsContract.RawContacts.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0",
                    args,
                    null
                )?.use { cursor ->
                    val rawIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts._ID)
                    val contactIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
                    val accountTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                    if (rawIdIdx < 0 || contactIdIdx < 0) return@use

                    while (cursor.moveToNext()) {
                        val rawId = cursor.getLong(rawIdIdx)
                        val contactId = cursor.getLong(contactIdIdx)
                        val accountType = if (accountTypeIdx >= 0) cursor.getString(accountTypeIdx) else null
                        if (isReadOnlySyncedAccount(accountType)) continue
                        if (!updates.containsKey(contactId)) continue

                        val targetName = updates[contactId]?.trim()?.takeIf { it.isNotEmpty() }
                        rawContactToNewName[rawId] = targetName
                        resolvedContactIds.add(contactId)
                    }
                }
            }

            if (rawContactToNewName.isEmpty()) return@withContext false
            if (requireAllSaved && !resolvedContactIds.containsAll(updates.keys)) {
                Logger.w(
                    "ContactsProviderSource",
                    "Aborting restoreContactDisplayNames: only ${resolvedContactIds.size} of ${updates.size} contacts had editable raw rows"
                )
                return@withContext false
            }

            val existingNameDataIdsByRawId = HashMap<Long, MutableList<Long>>()
            for (rawChunk in rawContactToNewName.keys.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = rawChunk.joinToString(",") { "?" }
                val args = ArrayList<String>(rawChunk.size + 1).apply {
                    add(ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    rawChunk.forEach { add(it.toString()) }
                }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data._ID,
                        ContactsContract.Data.RAW_CONTACT_ID
                    ),
                    "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.RAW_CONTACT_ID} IN ($placeholders)",
                    args,
                    null
                )?.use { cursor ->
                    val dataIdIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                    val rawIdIdx = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID)
                    if (dataIdIdx < 0 || rawIdIdx < 0) return@use

                    while (cursor.moveToNext()) {
                        val dataId = cursor.getLong(dataIdIdx)
                        val rawId = cursor.getLong(rawIdIdx)
                        existingNameDataIdsByRawId.getOrPut(rawId) { ArrayList() }.add(dataId)
                    }
                }
            }

            val operations = ArrayList<android.content.ContentProviderOperation>()
            fun flushNameOperations() {
                if (operations.isNotEmpty()) {
                    val count = operations.size
                    contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                    onBatchCommitted(count)
                    operations.clear()
                }
            }
            for ((rawId, newName) in rawContactToNewName) {
                currentCoroutineContext().ensureActive()
                val existingDataIds = existingNameDataIdsByRawId[rawId]
                if (newName == null) {
                    if (!existingDataIds.isNullOrEmpty()) {
                        for (dataId in existingDataIds) {
                            if (operations.size >= MAX_PROVIDER_BATCH) {
                                flushNameOperations()
                            }
                            operations.add(
                                android.content.ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                                    .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()))
                                    .build()
                            )
                        }
                    }
                } else if (!existingDataIds.isNullOrEmpty()) {
                    for (dataId in existingDataIds) {
                        if (operations.size >= MAX_PROVIDER_BATCH) {
                            flushNameOperations()
                        }
                        operations.add(
                            android.content.ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                                .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(dataId.toString()))
                                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, newName)
                                .build()
                        )
                    }
                } else {
                    if (operations.size >= MAX_PROVIDER_BATCH) {
                        flushNameOperations()
                    }
                    operations.add(
                        android.content.ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                            .withValue(
                                ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                            )
                            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, newName)
                            .build()
                    )
                }
            }

            flushNameOperations()

            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteException) {
            Logger.e("ContactsProviderSource", "Remote error updating contact names", e)
            false
        } catch (e: OperationApplicationException) {
            Logger.e("ContactsProviderSource", "Operation error updating contact names", e)
            false
        } catch (e: SecurityException) {
            Logger.e("ContactsProviderSource", "Permission error updating contact names", e)
            false
        }
    }

    private data class EditableRawContact(
        val rawId: Long,
        val contactId: Long,
        val accountType: String?,
        val accountName: String?
    )

    private suspend fun resolveEditableRawContacts(
        contactIds: Collection<Long>
    ): Map<Long, List<EditableRawContact>> {
        if (contactIds.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Long, MutableList<EditableRawContact>>()

        for (idChunk in contactIds.distinct().chunked(MAX_PROVIDER_BATCH)) {
            currentCoroutineContext().ensureActive()
            val placeholders = idChunk.joinToString(",") { "?" }
            val args = idChunk.map { it.toString() }.toTypedArray()

            contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.RawContacts._ID,
                    ContactsContract.RawContacts.CONTACT_ID,
                    ContactsContract.RawContacts.ACCOUNT_TYPE,
                    ContactsContract.RawContacts.ACCOUNT_NAME
                ),
                "${ContactsContract.RawContacts.CONTACT_ID} IN ($placeholders) AND ${ContactsContract.RawContacts.DELETED} = 0",
                args,
                null
            )?.use { cursor ->
                val rawIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts._ID)
                val contactIdIdx = cursor.getColumnIndex(ContactsContract.RawContacts.CONTACT_ID)
                val accountTypeIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_TYPE)
                val accountNameIdx = cursor.getColumnIndex(ContactsContract.RawContacts.ACCOUNT_NAME)
                if (rawIdIdx < 0 || contactIdIdx < 0) return@use

                while (cursor.moveToNext()) {
                    val rawId = cursor.getLong(rawIdIdx)
                    val contactId = cursor.getLong(contactIdIdx)
                    val accountType = if (accountTypeIdx >= 0) cursor.getString(accountTypeIdx) else null
                    val accountName = if (accountNameIdx >= 0) cursor.getString(accountNameIdx) else null
                    if (isReadOnlySyncedAccount(accountType)) continue

                    result.getOrPut(contactId) { ArrayList() }.add(
                        EditableRawContact(
                            rawId = rawId,
                            contactId = contactId,
                            accountType = accountType,
                            accountName = accountName
                        )
                    )
                }
            }
        }
        return result
    }

    /**
     * Populate missing Organization, Category/Title, Email, Website, Address, and Note rows
     * on existing editable contacts without overwriting existing user fields.
     */
    suspend fun enrichContactsWithBusinessProfiles(
        enrichments: List<ContactBusinessEnrichment>
    ): Boolean {
        val outcome = enrichContactsWithBusinessProfilesDetailed(enrichments)
        if (outcome.errorMessage != null) {
            throw IllegalStateException(outcome.errorMessage)
        }
        return outcome.appliedContactIds.isNotEmpty()
    }

    suspend fun enrichContactsWithBusinessProfilesDetailed(
        enrichments: List<ContactBusinessEnrichment>
    ): BusinessProfileEnrichmentOutcome = withContext(Dispatchers.IO) {
        val actionable = enrichments.filter { it.hasEnrichment }
        val nonActionableIds = enrichments
            .filterNot { it.hasEnrichment }
            .mapTo(LinkedHashSet()) { it.contactId }
        if (actionable.isEmpty()) {
            return@withContext BusinessProfileEnrichmentOutcome(
                appliedContactIds = emptySet(),
                alreadySatisfiedContactIds = nonActionableIds
            )
        }
        if (!hasReadWritePermissions("enrichContactsWithBusinessProfiles")) {
            return@withContext BusinessProfileEnrichmentOutcome(
                appliedContactIds = emptySet(),
                errorMessage = "Contacts permission denied"
            )
        }

        val committedContactIds = LinkedHashSet<Long>()
        val alreadySatisfiedIds = LinkedHashSet<Long>(nonActionableIds)

        try {
            val rawByContactId = resolveEditableRawContacts(actionable.map { it.contactId })
            if (rawByContactId.isEmpty()) {
                return@withContext BusinessProfileEnrichmentOutcome(
                    appliedContactIds = emptySet(),
                    errorMessage = "No editable contacts available for business profile enrichment"
                )
            }

            val targetRawIds = rawByContactId.values.mapNotNull { it.firstOrNull()?.rawId }
            if (targetRawIds.isEmpty()) {
                return@withContext BusinessProfileEnrichmentOutcome(
                    appliedContactIds = emptySet(),
                    errorMessage = "No editable contacts available for business profile enrichment"
                )
            }

            data class ExistingOrgState(
                val primaryDataId: Long,
                var hasCompany: Boolean,
                var hasTitle: Boolean
            )
            val orgStateByRaw = HashMap<Long, ExistingOrgState>()
            val hasCompany = HashSet<Long>()
            val hasTitle = HashSet<Long>()
            val hasPostal = HashSet<Long>()
            val hasNote = HashSet<Long>()
            val existingEmailsByRaw = HashMap<Long, MutableSet<String>>()
            val existingWebsitesByRaw = HashMap<Long, MutableSet<String>>()

            val mimeTypes = listOf(
                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
            )

            for (rawChunk in targetRawIds.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val rawPlaceholders = rawChunk.joinToString(",") { "?" }
                val mimePlaceholders = mimeTypes.joinToString(",") { "?" }
                val args = ArrayList<String>(mimeTypes.size + rawChunk.size).apply {
                    addAll(mimeTypes)
                    rawChunk.forEach { add(it.toString()) }
                }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data._ID,
                        ContactsContract.Data.RAW_CONTACT_ID,
                        ContactsContract.Data.MIMETYPE,
                        ContactsContract.Data.DATA1,
                        ContactsContract.Data.DATA4,
                        ContactsContract.Data.DATA5,
                        ContactsContract.Data.DATA7,
                        ContactsContract.Data.DATA10
                    ),
                    "${ContactsContract.Data.MIMETYPE} IN ($mimePlaceholders) AND ${ContactsContract.Data.RAW_CONTACT_ID} IN ($rawPlaceholders)",
                    args,
                    null
                )?.use { cursor ->
                    val dataIdIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                    val rawIdx = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID)
                    val mimeIdx = cursor.getColumnIndex(ContactsContract.Data.MIMETYPE)
                    val data1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                    val data4Idx = cursor.getColumnIndex(ContactsContract.Data.DATA4)
                    val data7Idx = cursor.getColumnIndex(ContactsContract.Data.DATA7)
                    val data10Idx = cursor.getColumnIndex(ContactsContract.Data.DATA10)
                    if (rawIdx < 0 || mimeIdx < 0) return@use

                    while (cursor.moveToNext()) {
                        val dataId = if (dataIdIdx >= 0) cursor.getLong(dataIdIdx) else 0L
                        val rawId = cursor.getLong(rawIdx)
                        val mime = cursor.getString(mimeIdx) ?: continue
                        val data1 = if (data1Idx >= 0) cursor.getString(data1Idx)?.trim() else null
                        val data4 = if (data4Idx >= 0) cursor.getString(data4Idx)?.trim() else null
                        val data7 = if (data7Idx >= 0) cursor.getString(data7Idx)?.trim() else null
                        val data10 = if (data10Idx >= 0) cursor.getString(data10Idx)?.trim() else null

                        when (mime) {
                            ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE -> {
                                val rowHasCompany = !data1.isNullOrEmpty()
                                val rowHasTitle = !data4.isNullOrEmpty()
                                if (rowHasCompany) hasCompany.add(rawId)
                                if (rowHasTitle) hasTitle.add(rawId)
                                if (dataId > 0L) {
                                    val prev = orgStateByRaw[rawId]
                                    if (prev == null) {
                                        orgStateByRaw[rawId] = ExistingOrgState(dataId, rowHasCompany, rowHasTitle)
                                    } else {
                                        prev.hasCompany = prev.hasCompany || rowHasCompany
                                        prev.hasTitle = prev.hasTitle || rowHasTitle
                                    }
                                }
                            }
                            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> {
                                if (!data1.isNullOrEmpty()) {
                                    existingEmailsByRaw.getOrPut(rawId) { HashSet() }.add(data1.lowercase())
                                }
                            }
                            ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE -> {
                                if (!data1.isNullOrEmpty()) {
                                    existingWebsitesByRaw.getOrPut(rawId) { HashSet() }.add(data1.lowercase())
                                }
                            }
                            ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE -> {
                                if (!data1.isNullOrEmpty() ||
                                    !data4.isNullOrEmpty() ||
                                    !data7.isNullOrEmpty() ||
                                    !data10.isNullOrEmpty()
                                ) {
                                    hasPostal.add(rawId)
                                }
                            }
                            ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE -> {
                                if (!data1.isNullOrEmpty()) hasNote.add(rawId)
                            }
                        }
                    }
                }
            }

            val operations = ArrayList<ContentProviderOperation>()
            val pendingChunkContactIds = LinkedHashSet<Long>()
            var skippedNonEditableCount = 0
            var failedBatchCount = 0

            fun flushEnrichmentBatch() {
                if (operations.isEmpty()) return
                val opsToApply = ArrayList(operations)
                val idsInChunk = LinkedHashSet(pendingChunkContactIds)
                operations.clear()
                pendingChunkContactIds.clear()
                try {
                    contentResolver.applyBatch(ContactsContract.AUTHORITY, opsToApply)
                    committedContactIds.addAll(idsInChunk)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failedBatchCount += idsInChunk.size
                    Logger.e("ContactsProviderSource", "Error applying enrichment batch", e)
                }
            }

            for (enrichment in actionable) {
                currentCoroutineContext().ensureActive()
                val rawId = rawByContactId[enrichment.contactId]?.firstOrNull()?.rawId
                if (rawId == null) {
                    skippedNonEditableCount++
                    continue
                }

                val contactOps = ArrayList<ContentProviderOperation>()

                val companyToAdd = enrichment.organization?.trim()?.takeIf { it.isNotEmpty() && rawId !in hasCompany }
                val titleToAdd = enrichment.categoryTitle?.trim()?.takeIf { it.isNotEmpty() && rawId !in hasTitle }
                if (companyToAdd != null || titleToAdd != null) {
                    val existingOrg = orgStateByRaw[rawId]
                    if (existingOrg != null && existingOrg.primaryDataId > 0L) {
                        val updateBuilder = ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                            .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(existingOrg.primaryDataId.toString()))
                        if (companyToAdd != null) {
                            updateBuilder.withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, companyToAdd)
                            hasCompany.add(rawId)
                            existingOrg.hasCompany = true
                        }
                        if (titleToAdd != null) {
                            updateBuilder.withValue(ContactsContract.CommonDataKinds.Organization.TITLE, titleToAdd)
                            hasTitle.add(rawId)
                            existingOrg.hasTitle = true
                        }
                        contactOps.add(updateBuilder.build())
                    } else {
                        val insertBuilder = ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                            .withValue(
                                ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE
                            )
                            .withValue(
                                ContactsContract.CommonDataKinds.Organization.TYPE,
                                ContactsContract.CommonDataKinds.Organization.TYPE_WORK
                            )
                        if (companyToAdd != null) {
                            insertBuilder.withValue(ContactsContract.CommonDataKinds.Organization.COMPANY, companyToAdd)
                            hasCompany.add(rawId)
                        }
                        if (titleToAdd != null) {
                            insertBuilder.withValue(ContactsContract.CommonDataKinds.Organization.TITLE, titleToAdd)
                            hasTitle.add(rawId)
                        }
                        contactOps.add(insertBuilder.build())
                    }
                }

                val email = enrichment.emailToAdd?.trim()?.takeIf { it.isNotEmpty() }
                if (email != null) {
                    val emails = existingEmailsByRaw.getOrPut(rawId) { HashSet() }
                    if (emails.add(email.lowercase())) {
                        contactOps.add(
                            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                                .withValue(
                                    ContactsContract.Data.MIMETYPE,
                                    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE
                                )
                                .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, email)
                                .withValue(
                                    ContactsContract.CommonDataKinds.Email.TYPE,
                                    ContactsContract.CommonDataKinds.Email.TYPE_WORK
                                )
                                .build()
                        )
                    }
                }

                for (rawUrl in enrichment.websitesToAdd) {
                    val url = rawUrl.trim().takeIf { it.isNotEmpty() } ?: continue
                    val urls = existingWebsitesByRaw.getOrPut(rawId) { HashSet() }
                    if (urls.add(url.lowercase())) {
                        contactOps.add(
                            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                                .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                                .withValue(
                                    ContactsContract.Data.MIMETYPE,
                                    ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE
                                )
                                .withValue(ContactsContract.CommonDataKinds.Website.URL, url)
                                .withValue(
                                    ContactsContract.CommonDataKinds.Website.TYPE,
                                    ContactsContract.CommonDataKinds.Website.TYPE_WORK
                                )
                                .build()
                        )
                    }
                }

                val address = enrichment.addressToAdd?.trim()?.takeIf { it.isNotEmpty() }
                if (address != null && rawId !in hasPostal) {
                    contactOps.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                            .withValue(
                                ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE
                            )
                            .withValue(ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS, address)
                            .withValue(ContactsContract.CommonDataKinds.StructuredPostal.STREET, address)
                            .withValue(
                                ContactsContract.CommonDataKinds.StructuredPostal.TYPE,
                                ContactsContract.CommonDataKinds.StructuredPostal.TYPE_WORK
                            )
                            .build()
                    )
                    hasPostal.add(rawId)
                }

                val note = enrichment.noteToAdd?.trim()?.takeIf { it.isNotEmpty() }
                if (note != null && rawId !in hasNote) {
                    contactOps.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                            .withValue(
                                ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE
                            )
                            .withValue(ContactsContract.CommonDataKinds.Note.NOTE, note)
                            .build()
                    )
                    hasNote.add(rawId)
                }

                if (contactOps.isEmpty()) {
                    alreadySatisfiedIds.add(enrichment.contactId)
                    continue
                }

                if (operations.isNotEmpty() && operations.size + contactOps.size > MAX_PROVIDER_BATCH) {
                    flushEnrichmentBatch()
                }
                operations.addAll(contactOps)
                pendingChunkContactIds.add(enrichment.contactId)
            }

            if (operations.isNotEmpty()) {
                flushEnrichmentBatch()
            }

            val incompleteCount = skippedNonEditableCount + failedBatchCount
            val errorMsg = if (incompleteCount > 0) {
                "Could not enrich $incompleteCount of ${actionable.size} contacts"
            } else null

            BusinessProfileEnrichmentOutcome(
                appliedContactIds = committedContactIds,
                alreadySatisfiedContactIds = alreadySatisfiedIds,
                errorMessage = errorMsg
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error enriching business profiles", e)
            BusinessProfileEnrichmentOutcome(
                appliedContactIds = committedContactIds,
                alreadySatisfiedContactIds = alreadySatisfiedIds,
                errorMessage = e.message ?: "Failed to enrich business profiles"
            )
        }
    }

    /**
     * Create or reuse native ContactsContract.Groups for WhatsApp Business categories
     * and assign contacts via CommonDataKinds.GroupMembership.
     */
    suspend fun assignBusinessCategoryLabels(
        assignments: List<BusinessCategoryLabelAssignment>
    ): Int {
        if (assignments.isEmpty()) return 0
        val outcome = assignBusinessCategoryLabelsDetailed(assignments)
        return when {
            outcome.failed && outcome.confirmedAssignmentKeys.isEmpty() -> -1
            outcome.newlyAssignedContactCount > 0 -> outcome.newlyAssignedContactCount
            else -> 0
        }
    }

    suspend fun assignBusinessCategoryLabelsDetailed(
        assignments: List<BusinessCategoryLabelAssignment>
    ): BusinessCategoryAssignmentOutcome = withContext(Dispatchers.IO) {
        if (assignments.isEmpty()) {
            return@withContext BusinessCategoryAssignmentOutcome(newlyAssignedKeys = emptySet())
        }
        if (!hasReadWritePermissions("assignBusinessCategoryLabels")) {
            return@withContext BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = emptySet(),
                failed = true
            )
        }

        val newlyAssignedKeys = LinkedHashSet<String>()
        val alreadyAssignedKeys = LinkedHashSet<String>()
        val newlyAssignedContactIds = LinkedHashSet<Long>()

        try {
            val rawByContactId = resolveEditableRawContacts(assignments.map { it.contactId })
            if (rawByContactId.isEmpty()) {
                return@withContext BusinessCategoryAssignmentOutcome(
                    newlyAssignedKeys = emptySet(),
                    failed = true
                )
            }

            data class GroupAccountKey(
                val accountType: String?,
                val accountName: String?,
                val normalizedTitle: String
            )

            val existingGroups = HashMap<GroupAccountKey, Long>()
            contentResolver.query(
                ContactsContract.Groups.CONTENT_URI,
                arrayOf(
                    ContactsContract.Groups._ID,
                    ContactsContract.Groups.TITLE,
                    ContactsContract.Groups.ACCOUNT_TYPE,
                    ContactsContract.Groups.ACCOUNT_NAME
                ),
                "${ContactsContract.Groups.DELETED} = 0",
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Groups._ID)
                val titleIdx = cursor.getColumnIndex(ContactsContract.Groups.TITLE)
                val typeIdx = cursor.getColumnIndex(ContactsContract.Groups.ACCOUNT_TYPE)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Groups.ACCOUNT_NAME)
                if (idIdx < 0 || titleIdx < 0) return@use

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val title = cursor.getString(titleIdx)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                    val rawType = if (typeIdx >= 0) cursor.getString(typeIdx) else null
                    val rawName = if (nameIdx >= 0) cursor.getString(nameIdx) else null
                    existingGroups[GroupAccountKey(rawType, rawName, title.lowercase())] = id
                }
            }

            fun getOrCreateGroupId(accountType: String?, accountName: String?, title: String): Long? {
                val cleanTitle = title.trim().takeIf { it.isNotEmpty() } ?: return null
                val key = GroupAccountKey(accountType, accountName, cleanTitle.lowercase())
                existingGroups[key]?.let { return it }

                val values = ContentValues().apply {
                    put(ContactsContract.Groups.TITLE, cleanTitle)
                    put(ContactsContract.Groups.GROUP_VISIBLE, 1)
                    if (accountType != null) {
                        put(ContactsContract.Groups.ACCOUNT_TYPE, accountType)
                    } else {
                        putNull(ContactsContract.Groups.ACCOUNT_TYPE)
                    }
                    if (accountName != null) {
                        put(ContactsContract.Groups.ACCOUNT_NAME, accountName)
                    } else {
                        putNull(ContactsContract.Groups.ACCOUNT_NAME)
                    }
                }
                val uri = contentResolver.insert(ContactsContract.Groups.CONTENT_URI, values) ?: return null
                val createdId = runCatching { ContentUris.parseId(uri) }.getOrNull()?.takeIf { it > 0L } ?: return null
                existingGroups[key] = createdId
                return createdId
            }

            val allRawIds = rawByContactId.values.mapNotNull { it.firstOrNull()?.rawId }
            val existingMemberships = HashSet<Pair<Long, Long>>()
            for (rawChunk in allRawIds.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = rawChunk.joinToString(",") { "?" }
                val args = ArrayList<String>(rawChunk.size + 1).apply {
                    add(ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE)
                    rawChunk.forEach { add(it.toString()) }
                }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data.RAW_CONTACT_ID,
                        ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID
                    ),
                    "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.RAW_CONTACT_ID} IN ($placeholders)",
                    args,
                    null
                )?.use { cursor ->
                    val rawIdx = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID)
                    val groupIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID)
                    if (rawIdx < 0 || groupIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        existingMemberships.add(cursor.getLong(rawIdx) to cursor.getLong(groupIdx))
                    }
                }
            }

            data class PendingMembership(
                val contactId: Long,
                val assignmentKey: String
            )

            val operations = ArrayList<ContentProviderOperation>()
            val pendingBatchItems = ArrayList<PendingMembership>()
            var hadBatchFailure = false

            fun flushLabelBatch() {
                if (operations.isEmpty()) return
                val opsToApply = ArrayList(operations)
                val itemsInBatch = pendingBatchItems.toList()
                operations.clear()
                pendingBatchItems.clear()
                try {
                    contentResolver.applyBatch(ContactsContract.AUTHORITY, opsToApply)
                    for (item in itemsInBatch) {
                        newlyAssignedKeys.add(item.assignmentKey)
                        newlyAssignedContactIds.add(item.contactId)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    hadBatchFailure = true
                    Logger.e("ContactsProviderSource", "Error applying group membership batch", e)
                }
            }

            for (assignment in assignments) {
                currentCoroutineContext().ensureActive()
                val rawContact = rawByContactId[assignment.contactId]?.firstOrNull() ?: continue
                val groupId = getOrCreateGroupId(
                    accountType = rawContact.accountType,
                    accountName = rawContact.accountName,
                    title = assignment.categoryLabel
                ) ?: continue

                val key = "${assignment.contactId}|${assignment.categoryLabel}"
                if (existingMemberships.add(rawContact.rawId to groupId)) {
                    if (operations.size >= MAX_PROVIDER_BATCH) {
                        flushLabelBatch()
                    }
                    operations.add(
                        ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                            .withValue(ContactsContract.Data.RAW_CONTACT_ID, rawContact.rawId)
                            .withValue(
                                ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE
                            )
                            .withValue(ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID, groupId)
                            .build()
                    )
                    pendingBatchItems.add(PendingMembership(assignment.contactId, key))
                } else {
                    alreadyAssignedKeys.add(key)
                }
            }

            if (operations.isNotEmpty()) {
                flushLabelBatch()
            }

            val anyConfirmed = newlyAssignedKeys.isNotEmpty() || alreadyAssignedKeys.isNotEmpty()
            BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = newlyAssignedKeys,
                alreadyAssignedKeys = alreadyAssignedKeys,
                newlyAssignedContactCount = newlyAssignedContactIds.size,
                failed = hadBatchFailure || !anyConfirmed
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error assigning business category labels", e)
            BusinessCategoryAssignmentOutcome(
                newlyAssignedKeys = newlyAssignedKeys,
                alreadyAssignedKeys = alreadyAssignedKeys,
                newlyAssignedContactCount = newlyAssignedContactIds.size,
                failed = true
            )
        }
    }

    /**
     * Prune specified inactive secondary phone numbers while guaranteeing at least one
     * phone number row remains on every modified editable raw contact.
     */
    suspend fun pruneSecondaryNumbers(
        removalsByContactId: Map<Long, List<String>>,
        onBatchCommitted: (Int) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        if (removalsByContactId.isEmpty()) return@withContext true
        if (!hasReadWritePermissions("pruneSecondaryNumbers")) return@withContext false

        try {
            val rawByContactId = resolveEditableRawContacts(removalsByContactId.keys)
            if (rawByContactId.isEmpty()) return@withContext false

            val rawIdToContactId = HashMap<Long, Long>()
            for ((contactId, raws) in rawByContactId) {
                for (raw in raws) {
                    rawIdToContactId[raw.rawId] = contactId
                }
            }

            data class PhoneDataRow(
                val dataId: Long,
                val rawId: Long,
                val rawNumber: String,
                val digits: String
            )
            val phoneRowsByContactId = HashMap<Long, MutableList<PhoneDataRow>>()

            for (rawChunk in rawIdToContactId.keys.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = rawChunk.joinToString(",") { "?" }
                val args = ArrayList<String>(rawChunk.size + 1).apply {
                    add(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    rawChunk.forEach { add(it.toString()) }
                }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data._ID,
                        ContactsContract.Data.RAW_CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.RAW_CONTACT_ID} IN ($placeholders)",
                    args,
                    null
                )?.use { cursor ->
                    val dataIdIdx = cursor.getColumnIndex(ContactsContract.Data._ID)
                    val rawIdx = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (dataIdIdx < 0 || rawIdx < 0 || numIdx < 0) return@use

                    while (cursor.moveToNext()) {
                        val dataId = cursor.getLong(dataIdIdx)
                        val rawId = cursor.getLong(rawIdx)
                        val contactId = rawIdToContactId[rawId] ?: continue
                        val num = cursor.getString(numIdx)?.trim().orEmpty()
                        phoneRowsByContactId.getOrPut(contactId) { ArrayList() }
                            .add(PhoneDataRow(dataId, rawId, num, num.extractDigits()))
                    }
                }
            }

            val operations = ArrayList<ContentProviderOperation>()
            var anyPruned = false

            for ((contactId, numbersToRemove) in removalsByContactId) {
                val rows = phoneRowsByContactId[contactId] ?: continue
                if (rows.size < 2) continue

                val targetRawSet = numbersToRemove.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                val targetDigitSet = targetRawSet.map { it.extractDigits() }.filter { it.isNotEmpty() }.toSet()

                // Enforce per-raw-contact safety so no editable raw contact is stripped of its sole phone number.
                for ((_, rowsForRaw) in rows.groupBy { it.rawId }) {
                    if (rowsForRaw.size < 2) continue
                    val (toDelete, toKeep) = rowsForRaw.partition { row ->
                        row.rawNumber in targetRawSet || (row.digits.isNotEmpty() && row.digits in targetDigitSet)
                    }
                    if (toDelete.isEmpty() || toKeep.isEmpty()) continue

                    for (row in toDelete) {
                        if (operations.size >= MAX_PROVIDER_BATCH) {
                            val count = operations.size
                            contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                            onBatchCommitted(count)
                            operations.clear()
                        }
                        operations.add(
                            ContentProviderOperation.newDelete(ContactsContract.Data.CONTENT_URI)
                                .withSelection("${ContactsContract.Data._ID} = ?", arrayOf(row.dataId.toString()))
                                .build()
                        )
                        anyPruned = true
                    }
                }
            }

            if (operations.isNotEmpty()) {
                val count = operations.size
                contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                onBatchCommitted(count)
            }

            anyPruned
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error pruning secondary phone numbers", e)
            false
        }
    }

    /**
     * Restore missing phone numbers onto existing editable contacts (Undo support for PRUNE_NUMBERS).
     */
    suspend fun restoreContactNumbers(contacts: List<Contact>): Boolean = withContext(Dispatchers.IO) {
        if (contacts.isEmpty()) return@withContext true
        if (!hasReadWritePermissions("restoreContactNumbers")) return@withContext false

        try {
            val requestedContactIds = contacts.mapTo(HashSet()) { it.id }
            val rawByContactId = resolveEditableRawContacts(requestedContactIds)
            if (rawByContactId.isEmpty() || !rawByContactId.keys.containsAll(requestedContactIds)) {
                Logger.w(
                    "ContactsProviderSource",
                    "Aborting restoreContactNumbers: only ${rawByContactId.size} of ${requestedContactIds.size} contacts had editable raw rows"
                )
                return@withContext false
            }

            val rawIdToContactId = HashMap<Long, Long>()
            for ((contactId, raws) in rawByContactId) {
                for (raw in raws) {
                    rawIdToContactId[raw.rawId] = contactId
                }
            }

            val existingDigitsByContact = HashMap<Long, MutableSet<String>>()
            for (rawChunk in rawIdToContactId.keys.chunked(MAX_PROVIDER_BATCH)) {
                currentCoroutineContext().ensureActive()
                val placeholders = rawChunk.joinToString(",") { "?" }
                val args = ArrayList<String>(rawChunk.size + 1).apply {
                    add(ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    rawChunk.forEach { add(it.toString()) }
                }.toTypedArray()

                contentResolver.query(
                    ContactsContract.Data.CONTENT_URI,
                    arrayOf(
                        ContactsContract.Data.RAW_CONTACT_ID,
                        ContactsContract.CommonDataKinds.Phone.NUMBER
                    ),
                    "${ContactsContract.Data.MIMETYPE} = ? AND ${ContactsContract.Data.RAW_CONTACT_ID} IN ($placeholders)",
                    args,
                    null
                )?.use { cursor ->
                    val rawIdx = cursor.getColumnIndex(ContactsContract.Data.RAW_CONTACT_ID)
                    val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    if (rawIdx < 0 || numIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val contactId = rawIdToContactId[cursor.getLong(rawIdx)] ?: continue
                        val digits = cursor.getString(numIdx)?.extractDigits().orEmpty()
                        if (digits.isNotEmpty()) {
                            existingDigitsByContact.getOrPut(contactId) { HashSet() }.add(digits)
                        }
                    }
                }
            }

            val operations = ArrayList<ContentProviderOperation>()
            for (contact in contacts) {
                val primaryRawId = rawByContactId[contact.id]?.firstOrNull()?.rawId ?: continue
                val existingDigits = existingDigitsByContact.getOrPut(contact.id) { HashSet() }
                for (number in contact.numbers) {
                    val trimmed = number.trim()
                    val digits = trimmed.extractDigits()
                    if (trimmed.isEmpty() || digits.isEmpty()) continue
                    if (existingDigits.add(digits)) {
                        if (operations.size >= MAX_PROVIDER_BATCH) {
                            contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
                            operations.clear()
                        }
                        operations.add(
                            ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                                .withValue(ContactsContract.Data.RAW_CONTACT_ID, primaryRawId)
                                .withValue(
                                    ContactsContract.Data.MIMETYPE,
                                    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                                )
                                .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, trimmed)
                                .withValue(
                                    ContactsContract.CommonDataKinds.Phone.TYPE,
                                    ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                                )
                                .build()
                        )
                    }
                }
            }

            if (operations.isNotEmpty()) {
                contentResolver.applyBatch(ContactsContract.AUTHORITY, operations)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("ContactsProviderSource", "Error restoring pruned phone numbers", e)
            false
        }
    }

    private fun isReadOnlySyncedAccount(accountType: String?): Boolean {
        if (accountType.isNullOrBlank()) return false
        return accountType.contains("whatsapp", ignoreCase = true) ||
            accountType.contains("telegram", ignoreCase = true)
    }

}
