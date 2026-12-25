package com.ogabassey.contactscleaner.data.repository

import com.ogabassey.contactscleaner.domain.model.ContactType
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContactPagerFactoryTest {

    @Test
    fun `supportsPaging enables SQLite paging for flat categories and disables grouped duplicates`() {
        val pagedTypes = listOf(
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
            ContactType.JUNK_FANCY_FONT
        )
        for (type in pagedTypes) {
            assertTrue(ContactPagerFactory.supportsPaging(type), "Expected $type to support SQLite paging")
        }

        val groupedOrUnsupportedTypes = listOf(
            ContactType.DUPLICATE,
            ContactType.DUP_NUMBER,
            ContactType.DUP_EMAIL,
            ContactType.DUP_NAME,
            ContactType.DUP_SIMILAR_NAME,
            ContactType.DUP_CROSS_ACCOUNT,
            ContactType.JUNK_SUSPICIOUS
        )
        for (type in groupedOrUnsupportedTypes) {
            assertFalse(ContactPagerFactory.supportsPaging(type), "Expected $type not to use flat paging")
        }
    }

    @Test
    fun `BaseContactRepository isNormalizable blocks international and service prefixes`() {
        assertFalse(BaseContactRepository.isNormalizable("+2348031234567"))
        assertFalse(BaseContactRepository.isNormalizable("00447700900123"))
        assertFalse(BaseContactRepository.isNormalizable("*123#"))
        assertFalse(BaseContactRepository.isNormalizable("#31#08031234567"))
        assertFalse(BaseContactRepository.isNormalizable("12345"))
        assertTrue(BaseContactRepository.isNormalizable("08031234567"))
        assertTrue(BaseContactRepository.isNormalizable("2348031234567"))
    }
}
