package com.ogabassey.contactscleaner.data.db.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.AccountGroupSummary
import com.ogabassey.contactscleaner.domain.model.DuplicateGroupSummary
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for contact operations.
 *
 * 2026 KMP Best Practice: Room 2.8.x DAOs work across Android & iOS targets.
 * All methods use suspend, Flow, or multiplatform PagingSource for cross-platform compatibility.
 */
@Dao
interface ContactDao {

    // --- Consolidated Scan Stats Query (2026 Performance Optimization) ---
    /**
     * 2026 Best Practice: Single query to retrieve all scan statistics.
     * Consolidates 23 separate COUNT queries into one optimized query.
     * Uses CASE WHEN expressions for conditional counting.
     */
    @Query("""
        SELECT
            COUNT(*) as total,
            SUM(CASE WHEN is_whatsapp = 1 THEN 1 ELSE 0 END) as whatsAppCount,
            SUM(CASE WHEN is_telegram = 1 THEN 1 ELSE 0 END) as telegramCount,
            (SELECT COUNT(*) FROM contacts
                WHERE is_whatsapp = 0
                AND TRIM(raw_numbers) != ''
                AND is_sensitive = 0
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND TRIM(raw_numbers) NOT LIKE '*%'
                AND TRIM(raw_numbers) NOT LIKE '#%'
                AND (junk_type IS NULL OR junk_type NOT IN ('NO_NUMBER', 'SHORT_NUMBER'))
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            ) as nonWhatsAppCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as junkCount,
            (SELECT COUNT(*) FROM (
                SELECT duplicate_type, matching_key FROM contacts
                WHERE duplicate_type IS NOT NULL
                AND matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY duplicate_type, matching_key
                HAVING COUNT(*) > 1
            )) as duplicateCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as noNameCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as noNumberCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'INVALID_CHAR' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as invalidCharCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'LONG_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as longNumberCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SHORT_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as shortNumberCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'REPETITIVE_DIGITS' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as repetitiveNumberCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SYMBOL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as symbolNameCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NUMERICAL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as numericalNameCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'EMOJI_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as emojiNameCount,
            SUM(CASE WHEN is_junk = 1 AND is_sensitive = 0 AND junk_type = 'FANCY_FONT_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as fancyFontCount,
            (SELECT COUNT(DISTINCT account_type) FROM contacts WHERE account_type IS NOT NULL AND account_type != '') as accountCount,
            (SELECT COUNT(*) FROM (
                SELECT matching_key FROM contacts
                WHERE duplicate_type = 'NUMBER_MATCH'
                AND matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY matching_key
                HAVING COUNT(*) > 1
            )) as duplicateNumberCount,
            (SELECT COUNT(*) FROM (
                SELECT matching_key FROM contacts
                WHERE duplicate_type = 'EMAIL_MATCH'
                AND matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY matching_key
                HAVING COUNT(*) > 1
            )) as duplicateEmailCount,
            (SELECT COUNT(*) FROM (
                SELECT matching_key FROM contacts
                WHERE duplicate_type = 'NAME_MATCH'
                AND matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY matching_key
                HAVING COUNT(*) > 1
            )) as duplicateNameCount,
            SUM(CASE WHEN is_format_issue = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as formatIssueCount,
            SUM(CASE WHEN is_sensitive = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) THEN 1 ELSE 0 END) as sensitiveCount,
            (SELECT COUNT(*) FROM (
                SELECT matching_key FROM contacts
                WHERE duplicate_type = 'SIMILAR_NAME_MATCH'
                AND matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY matching_key
                HAVING COUNT(*) > 1
            )) as similarNameCount,
            (SELECT COUNT(*) FROM (
                SELECT matching_key FROM contacts
                WHERE matching_key IS NOT NULL AND matching_key != ''
                AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
                AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
                GROUP BY matching_key
                HAVING COUNT(DISTINCT COALESCE(account_type,'') || ':' || COALESCE(account_name,'')) > 1
            )) as crossAccountCount
        FROM contacts
    """)
    suspend fun getScanStats(): ScanStats

    // --- Count Queries (All Suspend for KMP) ---
    @Query("SELECT COUNT(*) FROM contacts")
    suspend fun countTotal(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_whatsapp = 1")
    suspend fun countWhatsApp(): Int

    @Query("""
        SELECT COUNT(*) FROM contacts
        WHERE is_whatsapp = 0
        AND TRIM(raw_numbers) != ''
        AND is_sensitive = 0
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND TRIM(raw_numbers) NOT LIKE '*%'
        AND TRIM(raw_numbers) NOT LIKE '#%'
        AND (junk_type IS NULL OR junk_type NOT IN ('NO_NUMBER', 'SHORT_NUMBER'))
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
    """)
    suspend fun countNonWhatsApp(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_telegram = 1")
    suspend fun countTelegram(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countJunk(): Int

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT duplicate_type, matching_key FROM contacts
            WHERE duplicate_type IS NOT NULL
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY duplicate_type, matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun countDuplicates(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countNoName(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countNoNumber(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'INVALID_CHAR' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countInvalidChar(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'LONG_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countLongNumber(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SHORT_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countShortNumber(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'REPETITIVE_DIGITS' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countRepetitiveNumber(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SYMBOL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countSymbolName(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NUMERICAL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countNumericalName(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'EMOJI_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countEmojiName(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'FANCY_FONT_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countFancyFontName(): Int

    @Query("SELECT COUNT(DISTINCT account_type) FROM contacts WHERE account_type IS NOT NULL AND account_type != ''")
    suspend fun countAccounts(): Int

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'NUMBER_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun countDuplicateNumbers(): Int

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'EMAIL_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun countDuplicateEmails(): Int

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'NAME_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun countDuplicateNames(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_format_issue = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countFormatIssues(): Int

    @Query("SELECT COUNT(*) FROM contacts WHERE is_sensitive = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun countSensitive(): Int

    @Query("""
        SELECT COUNT(*) FROM (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'SIMILAR_NAME_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun countSimilarNames(): Int

    // --- Cross-Account Duplicates Queries ---
    // 2026 Fix: Only detect cross-account duplicates between Google and iOS (local) accounts.
    // Excludes WhatsApp and Telegram since those are synced contacts, not user duplicates.

    /**
     * Count unique contacts that exist in multiple accounts.
     * A contact is considered cross-account if it has the same matching_key
     * but different account_type or account_name combinations.
     * Only counts Google (com.google) and iOS local (null/empty/Local) accounts.
     * 2026 Fix: Added account_type = 'Local' to include iOS local contacts.
     */
    @Query("""
        SELECT COUNT(*) FROM (
            SELECT matching_key FROM contacts
            WHERE matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(DISTINCT COALESCE(account_type,'') || ':' || COALESCE(account_name,'')) > 1
        )
    """)
    suspend fun countCrossAccountContacts(): Int

    /**
     * Get all contacts that exist in multiple editable accounts.
     */
    @Query("""
        SELECT * FROM contacts
        WHERE (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND matching_key IN (
            SELECT matching_key FROM contacts
            WHERE matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(DISTINCT COALESCE(account_type,'') || ':' || COALESCE(account_name,'')) > 1
        )
        ORDER BY display_name ASC, matching_key ASC
    """)
    suspend fun getCrossAccountContactsSnapshot(): List<LocalContact>

    /**
     * Get all instances of a contact across editable accounts by matching key.
     */
    @Query("""
        SELECT * FROM contacts
        WHERE matching_key = :matchingKey
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        ORDER BY account_type, account_name
    """)
    suspend fun getContactInstancesByMatchingKey(matchingKey: String): List<LocalContact>

    // --- Bulk Updates for Analysis ---
    @Query("UPDATE contacts SET duplicate_type = 'NUMBER_MATCH' WHERE normalized_number IN (SELECT normalized_number FROM contacts WHERE normalized_number IS NOT NULL AND normalized_number != '' GROUP BY normalized_number HAVING COUNT(*) > 1)")
    suspend fun markDuplicateNumbers()

    @Query("UPDATE contacts SET duplicate_type = 'EMAIL_MATCH' WHERE raw_emails IN (SELECT raw_emails FROM contacts WHERE raw_emails IS NOT NULL AND raw_emails != '' GROUP BY raw_emails HAVING COUNT(*) > 1) AND duplicate_type IS NULL")
    suspend fun markDuplicateEmails()

    @Query("UPDATE contacts SET duplicate_type = 'NAME_MATCH' WHERE display_name IN (SELECT display_name FROM contacts WHERE display_name IS NOT NULL AND display_name != '' GROUP BY display_name HAVING COUNT(*) > 1) AND duplicate_type IS NULL")
    suspend fun markDuplicateNames()

    // --- Grouped Queries for Duplicate Groups ---
    @Query("SELECT matching_key as groupKey, COUNT(*) as count, COALESCE(GROUP_CONCAT(display_name), '') as previewNames FROM contacts WHERE duplicate_type = 'NUMBER_MATCH' AND matching_key IS NOT NULL AND matching_key != '' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%')) GROUP BY matching_key HAVING COUNT(*) > 1 ORDER BY count DESC")
    suspend fun getDuplicateNumberGroups(): List<DuplicateGroupSummary>

    @Query("SELECT matching_key as groupKey, COUNT(*) as count, COALESCE(GROUP_CONCAT(display_name), '') as previewNames FROM contacts WHERE duplicate_type = 'EMAIL_MATCH' AND matching_key IS NOT NULL AND matching_key != '' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%')) GROUP BY matching_key HAVING COUNT(*) > 1 ORDER BY count DESC")
    suspend fun getDuplicateEmailGroups(): List<DuplicateGroupSummary>

    @Query("SELECT matching_key as groupKey, COUNT(*) as count, COALESCE(GROUP_CONCAT(display_name), '') as previewNames FROM contacts WHERE duplicate_type = 'NAME_MATCH' AND matching_key IS NOT NULL AND matching_key != '' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%')) GROUP BY matching_key HAVING COUNT(*) > 1 ORDER BY count DESC")
    suspend fun getDuplicateNameGroups(): List<DuplicateGroupSummary>

    @Query("SELECT matching_key as groupKey, COUNT(*) as count, COALESCE(GROUP_CONCAT(display_name), '') as previewNames FROM contacts WHERE duplicate_type = 'SIMILAR_NAME_MATCH' AND matching_key IS NOT NULL AND matching_key != '' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%')) GROUP BY matching_key HAVING COUNT(*) > 1 ORDER BY count DESC")
    suspend fun getSimilarNameGroups(): List<DuplicateGroupSummary>

    @Query("SELECT account_type as accountType, account_name as accountName, COUNT(*) as count FROM contacts WHERE account_type IS NOT NULL AND account_type != '' GROUP BY account_type, account_name ORDER BY count DESC")
    suspend fun getAccountGroups(): List<AccountGroupSummary>

    // --- Contacts by Key ---
    @Query("SELECT * FROM contacts WHERE matching_key = :key AND duplicate_type = 'NUMBER_MATCH' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))")
    suspend fun getContactsByNumberKey(key: String): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE matching_key = :key AND duplicate_type = 'EMAIL_MATCH' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))")
    suspend fun getContactsByEmailKey(key: String): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE matching_key = :key AND duplicate_type = 'NAME_MATCH' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))")
    suspend fun getContactsByNameKey(key: String): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE matching_key = :key AND duplicate_type = 'SIMILAR_NAME_MATCH' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))")
    suspend fun getContactsBySimilarNameKey(key: String): List<LocalContact>

    // --- ID Lists ---
    @Query("""
        SELECT id FROM contacts
        WHERE is_whatsapp = 0
        AND TRIM(raw_numbers) != ''
        AND is_sensitive = 0
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND TRIM(raw_numbers) NOT LIKE '*%'
        AND TRIM(raw_numbers) NOT LIKE '#%'
        AND (junk_type IS NULL OR junk_type NOT IN ('NO_NUMBER', 'SHORT_NUMBER'))
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
    """)
    suspend fun getNonWhatsAppContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getJunkContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getNoNameContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getNoNumberContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'INVALID_CHAR' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getInvalidCharContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'LONG_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getLongNumberContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SHORT_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getShortNumberContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'REPETITIVE_DIGITS' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getRepetitiveNumberContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SYMBOL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getSymbolNameContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NUMERICAL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getNumericalNameContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'EMOJI_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getEmojiNameContactIds(): List<Long>
    @Query("SELECT id FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'FANCY_FONT_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getFancyFontNameContactIds(): List<Long>

    @Query("SELECT id FROM contacts WHERE is_format_issue = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getFormatIssueIds(): List<Long>

    // --- Multiplatform Room Paging 3 Queries (Android + iOS KMP) ---
    // Case-insensitive A-Z ordering with unnamed contacts placed after named contacts and id tie-breaker.
    @Query("SELECT * FROM contacts ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC")
    fun getAllContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("SELECT * FROM contacts WHERE is_whatsapp = 1 ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC")
    fun getWhatsAppContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("SELECT * FROM contacts WHERE is_telegram = 1 ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC")
    fun getTelegramContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_whatsapp = 0
        AND TRIM(raw_numbers) != ''
        AND is_sensitive = 0
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND TRIM(raw_numbers) NOT LIKE '*%'
        AND TRIM(raw_numbers) NOT LIKE '#%'
        AND (junk_type IS NULL OR junk_type NOT IN ('NO_NUMBER', 'SHORT_NUMBER'))
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC
    """)
    fun getNonWhatsAppContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_junk = 1
        AND is_sensitive = 0
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC
    """)
    fun getJunkContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_format_issue = 1
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC
    """)
    fun getFormatIssueContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_sensitive = 1
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC
    """)
    fun getSensitiveContactsPagingSource(): PagingSource<Int, LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_junk = 1
        AND is_sensitive = 0
        AND junk_type = :junkType
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        ORDER BY CASE WHEN TRIM(COALESCE(display_name, '')) = '' THEN 1 ELSE 0 END ASC, COALESCE(display_name, '') COLLATE NOCASE ASC, id ASC
    """)
    fun getJunkByTypePagingSource(junkType: String): PagingSource<Int, LocalContact>

    // --- Snapshot Queries ---
    @Query("SELECT * FROM contacts WHERE is_format_issue = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY detected_region ASC, normalized_number ASC")
    suspend fun getFormatIssueContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE id IN (:ids)")
    suspend fun getContactsByIds(ids: List<Long>): List<LocalContact>

    @Query("SELECT platform_uid FROM contacts WHERE id IN (:ids) AND platform_uid IS NOT NULL")
    suspend fun getPlatformUidsByIds(ids: List<Long>): List<String>

    @Query("SELECT * FROM contacts WHERE id IN (:ids) AND is_format_issue = 1")
    suspend fun getFormatIssueContactsByIds(ids: List<Long>): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_whatsapp = 1")
    suspend fun getWhatsAppContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_telegram = 1")
    suspend fun getTelegramContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE is_whatsapp = 0
        AND TRIM(raw_numbers) != ''
        AND is_sensitive = 0
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND TRIM(raw_numbers) NOT LIKE '*%'
        AND TRIM(raw_numbers) NOT LIKE '#%'
        AND (junk_type IS NULL OR junk_type NOT IN ('NO_NUMBER', 'SHORT_NUMBER'))
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
    """)
    suspend fun getNonWhatsAppContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getJunkContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE duplicate_type IS NOT NULL
        AND matching_key IS NOT NULL AND matching_key != ''
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND duplicate_type || ':' || matching_key IN (
            SELECT duplicate_type || ':' || matching_key FROM contacts
            WHERE duplicate_type IS NOT NULL
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY duplicate_type, matching_key
            HAVING COUNT(*) > 1
        )
    """)
    suspend fun getDuplicateContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_sensitive = 1 AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)")
    suspend fun getSensitiveContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getNoNameContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NO_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getNoNumberContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'INVALID_CHAR' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getInvalidCharContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'LONG_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getLongNumberContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SHORT_NUMBER' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getShortNumberContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'REPETITIVE_DIGITS' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getRepetitiveNumberContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'SYMBOL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getSymbolNameContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'NUMERICAL_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getNumericalNameContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'EMOJI_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getEmojiNameContactsSnapshot(): List<LocalContact>
    @Query("SELECT * FROM contacts WHERE is_junk = 1 AND is_sensitive = 0 AND junk_type = 'FANCY_FONT_NAME' AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts) ORDER BY display_name ASC")
    suspend fun getFancyFontNameContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE duplicate_type = 'NUMBER_MATCH'
        AND matching_key IS NOT NULL AND matching_key != ''
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND matching_key IN (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'NUMBER_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
        ORDER BY display_name ASC
    """)
    suspend fun getDuplicateNumberContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE duplicate_type = 'EMAIL_MATCH'
        AND matching_key IS NOT NULL AND matching_key != ''
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND matching_key IN (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'EMAIL_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
        ORDER BY display_name ASC
    """)
    suspend fun getDuplicateEmailContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE duplicate_type = 'NAME_MATCH'
        AND matching_key IS NOT NULL AND matching_key != ''
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND matching_key IN (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'NAME_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
        ORDER BY display_name ASC
    """)
    suspend fun getDuplicateNameContactsSnapshot(): List<LocalContact>

    @Query("""
        SELECT * FROM contacts
        WHERE duplicate_type = 'SIMILAR_NAME_MATCH'
        AND matching_key IS NOT NULL AND matching_key != ''
        AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
        AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
        AND matching_key IN (
            SELECT matching_key FROM contacts
            WHERE duplicate_type = 'SIMILAR_NAME_MATCH'
            AND matching_key IS NOT NULL AND matching_key != ''
            AND CAST(id AS TEXT) NOT IN (SELECT id FROM ignored_contacts)
            AND (account_type IS NULL OR account_type = '' OR (LOWER(account_type) NOT LIKE '%whatsapp%' AND LOWER(account_type) NOT LIKE '%telegram%'))
            GROUP BY matching_key
            HAVING COUNT(*) > 1
        )
        ORDER BY display_name ASC
    """)
    suspend fun getSimilarNameContactsSnapshot(): List<LocalContact>

    @Query("SELECT * FROM contacts ORDER BY display_name ASC")
    suspend fun getAllContacts(): List<LocalContact>

    /**
     * 2026 Best Practice: Paginated contact query to prevent OOM on large datasets.
     * Use this for batch processing of 50k+ contacts.
     */
    @Query("SELECT * FROM contacts ORDER BY id ASC LIMIT :limit OFFSET :offset")
    suspend fun getContactsBatch(limit: Int, offset: Int): List<LocalContact>

    // Note: Use countTotal() for total contact count - no duplicate method needed

    // --- Flow Queries (KMP Compatible) ---
    @Query("SELECT * FROM contacts ORDER BY display_name ASC")
    fun getAllContactsFlow(): Flow<List<LocalContact>>

    @Query("SELECT * FROM contacts WHERE is_whatsapp = 1 ORDER BY display_name ASC")
    fun getWhatsAppContactsFlow(): Flow<List<LocalContact>>

    @Query("SELECT * FROM contacts WHERE is_junk = 1 ORDER BY display_name ASC")
    fun getJunkContactsFlow(): Flow<List<LocalContact>>

    // --- CRUD Operations ---
    // 2026 Fix: Use @Upsert for semantically correct insert-or-update behavior
    // @Upsert is cleaner than REPLACE (which does DELETE then INSERT)
    @Upsert
    suspend fun insertContacts(contacts: List<LocalContact>)

    @Query("DELETE FROM contacts WHERE id IN (:contactIds)")
    suspend fun deleteContacts(contactIds: List<Long>)

    @Query("DELETE FROM contacts")
    suspend fun deleteAll()

    @Query("UPDATE contacts SET is_sensitive = 0 WHERE id = :id")
    suspend fun resetSensitiveFlag(id: Long)

    @Query("UPDATE contacts SET is_sensitive = 0, sensitive_description = NULL, is_junk = 0, junk_type = NULL, is_format_issue = 0, duplicate_type = NULL WHERE id = :id")
    suspend fun clearAllIssueFlagsForIgnored(id: Long)

    @Query("UPDATE contacts SET is_format_issue = 0 WHERE id = :id")
    suspend fun clearFormatIssueFlag(id: Long)

    @Query("UPDATE contacts SET is_format_issue = 0 WHERE id IN (:ids)")
    suspend fun clearFormatIssueFlags(ids: List<Long>)

    @Query("UPDATE contacts SET is_whatsapp = 0 WHERE is_whatsapp = 1")
    suspend fun clearWhatsAppFlags(): Int

    @Query("SELECT COUNT(*) FROM contacts")
    suspend fun getCount(): Int

    // --- 2026 Best Practice: Transaction Methods for Atomic Operations ---

    /**
     * Atomically replace all contacts - deletes existing and inserts new in single transaction.
     * Prevents data loss if insert fails after delete.
     */
    @Transaction
    suspend fun replaceAllContacts(contacts: List<LocalContact>) {
        deleteAll()
        insertContacts(contacts)
    }

    /**
     * Atomically mark duplicates after detection.
     * Ensures all duplicate types are marked together.
     */
    @Transaction
    suspend fun markAllDuplicates() {
        markDuplicateNumbers()
        markDuplicateEmails()
        markDuplicateNames()
    }
}
