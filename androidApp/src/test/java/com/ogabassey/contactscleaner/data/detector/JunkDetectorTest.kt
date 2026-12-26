package com.ogabassey.contactscleaner.data.detector

import com.ogabassey.contactscleaner.domain.model.Contact
import com.ogabassey.contactscleaner.domain.model.JunkType
import com.ogabassey.contactscleaner.platform.TextAnalyzer
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class JunkDetectorTest {

    private lateinit var junkDetector: JunkDetector

    @Before
    fun setup() {
        // Use the actual Android TextAnalyzer implementation
        junkDetector = JunkDetector(TextAnalyzer())
    }

    @Test
    fun `detect blank contact with no name and no number`() {
        val contacts = listOf(
            Contact(id = 1, name = null, numbers = emptyList(), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(1, result.size)
        assertEquals(JunkType.NO_NAME, result[0].type)
    }

    @Test
    fun `detect invalid characters in phone number`() {
        val contacts = listOf(
            Contact(id = 1, name = "Test", numbers = listOf("08@@@33"), normalizedNumber = null),
            Contact(id = 2, name = "Test2", numbers = listOf("+234!!33"), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(2, result.size)
        assertTrue(result.all { it.type == JunkType.INVALID_CHAR })
    }

    @Test
    fun `detect phone number too short`() {
        val contacts = listOf(
            Contact(id = 1, name = "Test", numbers = listOf("12345"), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(1, result.size)
        assertEquals(JunkType.SHORT_NUMBER, result[0].type)
    }

    @Test
    fun `detect phone number too long`() {
        val contacts = listOf(
            Contact(id = 1, name = "Test", numbers = listOf("12345678901234567890"), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(1, result.size)
        assertEquals(JunkType.LONG_NUMBER, result[0].type)
    }

    @Test
    fun `detect emoji-only names`() {
        val contacts = listOf(
            Contact(id = 1, name = "😀😀😀", numbers = listOf("+1234567890"), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(1, result.size)
        // JunkDetector checks for EMOJI_NAME before SYMBOL_NAME
        assertEquals(JunkType.EMOJI_NAME, result[0].type)
    }

    @Test
    fun `valid contact should not be detected as junk`() {
        val contacts = listOf(
            Contact(id = 1, name = "John Doe", numbers = listOf("+1234567890"), normalizedNumber = null)
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(0, result.size)
    }

    @Test
    fun `detect fancy font names`() {
        val contacts = listOf(
            Contact(id = 1, name = "𝕽", numbers = listOf("+1234567890"), normalizedNumber = null), // Math Symbol
            Contact(id = 2, name = "①", numbers = listOf("+1234567890"), normalizedNumber = null), // Enclosed
            Contact(id = 3, name = "Ａ", numbers = listOf("+1234567890"), normalizedNumber = null)  // Fullwidth
        )

        val result = junkDetector.detectJunk(contacts)

        assertEquals(3, result.size)
        assertTrue(result.all { it.type == JunkType.FANCY_FONT_NAME })
    }

    @Test
    fun `allows valid post-dial pauses and extensions while catching mid-number symbols and alpha suffixes`() {
        assertNull(junkDetector.getJunkType("Office", "+1 (202) 555-0146,102#"))
        assertNull(junkDetector.getJunkType("Conference", "+1 (202) 555-0146,,1234#"))
        assertNull(junkDetector.getJunkType("Bridge PIN", "+1 (202) 555-0146,8887777"))
        assertNull(junkDetector.getJunkType("Wait Ext", "+1 (202) 555-0146;99"))
        assertNull(junkDetector.getJunkType("Ext Dot", "+1 (202) 555-0146 ext. 102"))
        assertNull(junkDetector.getJunkType("Extension Word", "+1 (202) 555-0146 extension 9"))
        assertNull(junkDetector.getJunkType("Short X", "+1 (202) 555-0146 x102"))
        assertNull(junkDetector.getJunkType("Hyphen X", "49-170-123456-x99"))
        assertNull(junkDetector.getJunkType("Dots", "202.555.0146"))

        assertEquals(JunkType.INVALID_CHAR, junkDetector.getJunkType("Vanity", "202-555-ABCD"))
        assertEquals(JunkType.INVALID_CHAR, junkDetector.getJunkType("Mid Star", "0803*123*4567"))
        assertEquals(JunkType.INVALID_CHAR, junkDetector.getJunkType("Bad Suffix", "+1 (202) 555-0146,ABCD"))
    }

    @Test
    fun `requires at least two digits for USSD service code short-number exemption`() {
        assertNull(junkDetector.getJunkType("GTBank", "*737#"))
        assertNull(junkDetector.getJunkType("Balance", "*310#"))
        assertNull(junkDetector.getJunkType("CLIR", "#31#08031234567"))
        assertEquals(JunkType.SHORT_NUMBER, junkDetector.getJunkType("Too Short USSD", "*1"))
    }
}
