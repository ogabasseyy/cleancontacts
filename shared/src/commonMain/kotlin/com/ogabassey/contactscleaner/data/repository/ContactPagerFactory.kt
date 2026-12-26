package com.ogabassey.contactscleaner.data.repository

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.map
import com.ogabassey.contactscleaner.data.db.dao.ContactDao
import com.ogabassey.contactscleaner.data.db.entity.LocalContact
import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.ContactType
import com.ogabassey.contactscleaner.domain.model.DuplicateType
import com.ogabassey.contactscleaner.domain.model.JunkType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Multiplatform Room Paging 3 factory for flat-list contact categories.
 *
 * Streams pages directly from SQLite on Android and iOS so 50k+ contact categories
 * never materialize the entire dataset into UI state.
 */
object ContactPagerFactory {

    const val DEFAULT_PAGE_SIZE = 80
    const val DEFAULT_PREFETCH_DISTANCE = 40
    const val DEFAULT_INITIAL_LOAD_SIZE = 120

    private val defaultConfig = PagingConfig(
        pageSize = DEFAULT_PAGE_SIZE,
        prefetchDistance = DEFAULT_PREFETCH_DISTANCE,
        initialLoadSize = DEFAULT_INITIAL_LOAD_SIZE,
        enablePlaceholders = false
    )

    /**
     * Returns true for flat-list categories backed by a Room [PagingSource].
     * Duplicate categories are grouped summaries rather than flat contact pages.
     */
    fun supportsPaging(type: ContactType): Boolean = when (type) {
        ContactType.ALL,
        ContactType.ACCOUNT,
        ContactType.WHATSAPP,
        ContactType.TELEGRAM,
        ContactType.NON_WHATSAPP,
        ContactType.JUNK,
        ContactType.FORMAT_ISSUE,
        ContactType.SENSITIVE,
        ContactType.JUNK_NO_NAME,
        ContactType.JUNK_NO_NUMBER,
        ContactType.JUNK_INVALID_CHAR,
        ContactType.JUNK_LONG_NUMBER,
        ContactType.JUNK_SHORT_NUMBER,
        ContactType.JUNK_REPETITIVE,
        ContactType.JUNK_SYMBOL,
        ContactType.JUNK_NUMERICAL_NAME,
        ContactType.JUNK_EMOJI_NAME,
        ContactType.JUNK_FANCY_FONT -> true
        ContactType.JUNK_SUSPICIOUS,
        ContactType.DUPLICATE,
        ContactType.DUP_NUMBER,
        ContactType.DUP_EMAIL,
        ContactType.DUP_NAME,
        ContactType.DUP_SIMILAR_NAME,
        ContactType.DUP_CROSS_ACCOUNT -> false
    }

    /**
     * Creates a [Flow] of [PagingData] mapped from [LocalContact] rows to domain [Contact] models.
     */
    fun create(
        contactDao: ContactDao,
        type: ContactType,
        mapper: (LocalContact) -> Contact
    ): Flow<PagingData<Contact>> {
        return Pager(
            config = defaultConfig,
            pagingSourceFactory = { pagingSourceFor(contactDao, type) }
        ).flow.map { pagingData ->
            pagingData.map(mapper)
        }
    }

    /**
     * Fast SQL count matching [type] without loading rows into memory.
     *
     * Note: [ContactType.ACCOUNT] uses [ContactDao.countTotal] so its count matches the rows
     * emitted by [pagingSourceFor] ([ContactDao.getAllContactsPagingSource]), whereas distinct
     * `(account_type, account_name)` group counts come from [ContactDao.countAccounts].
     */
    suspend fun countByType(contactDao: ContactDao, type: ContactType): Int = when (type) {
        ContactType.ALL,
        ContactType.ACCOUNT -> contactDao.countTotal()
        ContactType.WHATSAPP -> contactDao.countWhatsApp()
        ContactType.TELEGRAM -> contactDao.countTelegram()
        ContactType.NON_WHATSAPP -> contactDao.countNonWhatsApp()
        ContactType.JUNK -> contactDao.countJunk()
        ContactType.FORMAT_ISSUE -> contactDao.countFormatIssues()
        ContactType.SENSITIVE -> contactDao.countSensitive()
        ContactType.JUNK_NO_NAME -> contactDao.countNoName()
        ContactType.JUNK_NO_NUMBER -> contactDao.countNoNumber()
        ContactType.JUNK_INVALID_CHAR -> contactDao.countInvalidChar()
        ContactType.JUNK_LONG_NUMBER -> contactDao.countLongNumber()
        ContactType.JUNK_SHORT_NUMBER -> contactDao.countShortNumber()
        ContactType.JUNK_REPETITIVE -> contactDao.countRepetitiveNumber()
        ContactType.JUNK_SYMBOL -> contactDao.countSymbolName()
        ContactType.JUNK_NUMERICAL_NAME -> contactDao.countNumericalName()
        ContactType.JUNK_EMOJI_NAME -> contactDao.countEmojiName()
        ContactType.JUNK_FANCY_FONT -> contactDao.countFancyFontName()
        ContactType.JUNK_SUSPICIOUS -> 0
        ContactType.DUPLICATE -> contactDao.countDuplicateContactRows()
        ContactType.DUP_NUMBER -> contactDao.countDuplicateContactRowsByType(DuplicateType.NUMBER_MATCH.name)
        ContactType.DUP_EMAIL -> contactDao.countDuplicateContactRowsByType(DuplicateType.EMAIL_MATCH.name)
        ContactType.DUP_NAME -> contactDao.countDuplicateContactRowsByType(DuplicateType.NAME_MATCH.name)
        ContactType.DUP_SIMILAR_NAME -> contactDao.countDuplicateContactRowsByType(DuplicateType.SIMILAR_NAME_MATCH.name)
        ContactType.DUP_CROSS_ACCOUNT -> contactDao.countCrossAccountContactRows()
    }

    private fun pagingSourceFor(
        contactDao: ContactDao,
        type: ContactType
    ): PagingSource<Int, LocalContact> = when (type) {
        ContactType.ALL,
        ContactType.ACCOUNT -> contactDao.getAllContactsPagingSource()
        ContactType.WHATSAPP -> contactDao.getWhatsAppContactsPagingSource()
        ContactType.TELEGRAM -> contactDao.getTelegramContactsPagingSource()
        ContactType.NON_WHATSAPP -> contactDao.getNonWhatsAppContactsPagingSource()
        ContactType.JUNK -> contactDao.getJunkContactsPagingSource()
        ContactType.FORMAT_ISSUE -> contactDao.getFormatIssueContactsPagingSource()
        ContactType.SENSITIVE -> contactDao.getSensitiveContactsPagingSource()
        ContactType.JUNK_NO_NAME -> contactDao.getJunkByTypePagingSource(JunkType.NO_NAME.name)
        ContactType.JUNK_NO_NUMBER -> contactDao.getJunkByTypePagingSource(JunkType.NO_NUMBER.name)
        ContactType.JUNK_INVALID_CHAR -> contactDao.getJunkByTypePagingSource(JunkType.INVALID_CHAR.name)
        ContactType.JUNK_LONG_NUMBER -> contactDao.getJunkByTypePagingSource(JunkType.LONG_NUMBER.name)
        ContactType.JUNK_SHORT_NUMBER -> contactDao.getJunkByTypePagingSource(JunkType.SHORT_NUMBER.name)
        ContactType.JUNK_REPETITIVE -> contactDao.getJunkByTypePagingSource(JunkType.REPETITIVE_DIGITS.name)
        ContactType.JUNK_SYMBOL -> contactDao.getJunkByTypePagingSource(JunkType.SYMBOL_NAME.name)
        ContactType.JUNK_NUMERICAL_NAME -> contactDao.getJunkByTypePagingSource(JunkType.NUMERICAL_NAME.name)
        ContactType.JUNK_EMOJI_NAME -> contactDao.getJunkByTypePagingSource(JunkType.EMOJI_NAME.name)
        ContactType.JUNK_FANCY_FONT -> contactDao.getJunkByTypePagingSource(JunkType.FANCY_FONT_NAME.name)
        ContactType.JUNK_SUSPICIOUS,
        ContactType.DUPLICATE,
        ContactType.DUP_NUMBER,
        ContactType.DUP_EMAIL,
        ContactType.DUP_NAME,
        ContactType.DUP_SIMILAR_NAME,
        ContactType.DUP_CROSS_ACCOUNT -> EmptyPagingSource()
    }

    private class EmptyPagingSource : PagingSource<Int, LocalContact>() {
        override fun getRefreshKey(state: PagingState<Int, LocalContact>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, LocalContact> {
            return LoadResult.Page(
                data = emptyList(),
                prevKey = null,
                nextKey = null
            )
        }
    }
}
