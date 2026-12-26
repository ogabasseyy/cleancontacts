package com.ogabassey.contactscleaner.platform

import com.ogabassey.contactscleaner.util.decodeRawContactList
import com.ogabassey.contactscleaner.util.encodeRawContactList
import com.ogabassey.contactscleaner.util.hasDialPauseOrExtension
import com.ogabassey.contactscleaner.util.stripPostDialOrExtension
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CommonPhoneNumberEngineTest {

    @Test
    fun `covers at least 220 countries and territories with unique ISO codes`() {
        val specs = CommonPhoneNumberEngine.allSpecs
        assertTrue(specs.size >= 220, "Expected 220+ country specs, found ${specs.size}")
        assertEquals(specs.size, CommonPhoneNumberEngine.supportedRegions.size)
        for (spec in specs) {
            assertEquals(2, spec.regionIso.length)
            assertTrue(spec.countryCode.isNotEmpty() && spec.countryCode.all { it in '0'..'9' })
            assertTrue(spec.nationalLengths.first <= spec.nationalLengths.last)
            assertTrue(spec.englishName.isNotBlank())
        }
    }

    @Test
    fun `normalizes and validates 30+ countries across Africa, Europe, Americas, Middle East, and APAC`() {
        data class Case(
            val iso: String,
            val callingCode: String,
            val localInput: String,
            val expectedE164: String,
            val expectedRegion: String = iso
        )

        val cases = listOf(
            // Africa
            Case("NG", "234", "0803 123 4567", "+2348031234567"),
            Case("GH", "233", "024 123 4567", "+233241234567"),
            Case("KE", "254", "0712 345 678", "+254712345678"),
            Case("ZA", "27", "082 123 4567", "+27821234567"),
            Case("EG", "20", "010 1234 5678", "+201012345678"),
            Case("MA", "212", "06 12 34 56 78", "+212612345678"),
            Case("DZ", "213", "0551 23 45 67", "+213551234567"),
            Case("TN", "216", "20 123 456", "+21620123456"),
            Case("ET", "251", "0911 234 567", "+251911234567"),
            Case("TZ", "255", "0712 345 678", "+255712345678"),
            Case("UG", "256", "0772 123 456", "+256772123456"),
            Case("RW", "250", "0788 123 456", "+250788123456"),
            Case("CI", "225", "07 07 12 34 56", "+2250707123456"), // keeps leading 0
            Case("SN", "221", "77 123 45 67", "+221771234567"),
            Case("CM", "237", "677 12 34 56", "+237677123456"),
            Case("AO", "244", "923 123 456", "+244923123456"),
            Case("ZM", "260", "097 123 4567", "+260971234567"),
            Case("ZW", "263", "077 123 4567", "+263771234567"),
            // Europe
            Case("GB", "44", "07700 900123", "+447700900123"),
            Case("DE", "49", "0170 1234567", "+491701234567"),
            Case("FR", "33", "06 12 34 56 78", "+33612345678"),
            Case("IT", "39", "02 1234 5678", "+390212345678"), // keeps leading 0 on landline
            Case("ES", "34", "612 345 678", "+34612345678"),
            Case("NO", "47", "912 34 567", "+4791234567"),
            Case("DK", "45", "20 12 34 56", "+4520123456"),
            Case("NL", "31", "06 12345678", "+31612345678"),
            Case("CH", "41", "079 123 45 67", "+41791234567"),
            Case("UA", "380", "050 123 4567", "+380501234567"),
            Case("HU", "36", "06 20 123 4567", "+36201234567"), // trunk prefix 06
            Case("RU", "7", "8 916 123 45 67", "+79161234567"), // trunk prefix 8
            Case("KZ", "7", "8 701 123 45 67", "+77011234567"), // trunk prefix 8
            // Americas
            Case("US", "1", "(202) 555-0123", "+12025550123"),
            Case("CA", "1", "(416) 555-0199", "+14165550199"),
            Case("BS", "1", "242-322-1234", "+12423221234"),
            Case("JM", "1", "876-555-0123", "+18765550123"),
            Case("MX", "52", "55 1234 5678", "+525512345678"),
            Case("BR", "55", "11 98765-4321", "+5511987654321"),
            Case("CO", "57", "300 123 4567", "+573001234567"),
            // Middle East
            Case("AE", "971", "050 123 4567", "+971501234567"),
            Case("SA", "966", "050 123 4567", "+966501234567"),
            Case("KW", "965", "5012 3456", "+96550123456"),
            Case("QA", "974", "3312 3456", "+97433123456"),
            Case("OM", "968", "9123 4567", "+96891234567"),
            Case("BH", "973", "3612 3456", "+97336123456"),
            Case("TR", "90", "0532 123 4567", "+905321234567"),
            // APAC
            Case("IN", "91", "098765 43210", "+919876543210"),
            Case("JP", "81", "090-1234-5678", "+819012345678"),
            Case("CN", "86", "138 0013 8000", "+8613800138000"),
            Case("SG", "65", "8123 4567", "+6581234567"),
            Case("HK", "852", "9123 4567", "+85291234567"),
            Case("AU", "61", "0412 345 678", "+61412345678"),
            Case("PH", "63", "0917 123 4567", "+639171234567")
        )

        for (case in cases) {
            assertEquals(
                case.expectedE164,
                CommonPhoneNumberEngine.normalizeToE164(case.localInput, case.iso),
                "normalizeToE164 failed for ${case.iso}: ${case.localInput}"
            )
            assertTrue(
                CommonPhoneNumberEngine.isValidNumber(case.localInput, case.iso),
                "isValidNumber(local) failed for ${case.iso}: ${case.localInput}"
            )
            assertTrue(
                CommonPhoneNumberEngine.isValidNumber(case.expectedE164, "ZZ"),
                "isValidNumber(E.164, ZZ) failed for ${case.iso}: ${case.expectedE164}"
            )
            assertEquals(
                case.expectedRegion,
                CommonPhoneNumberEngine.getRegionCode(case.expectedE164, "US"),
                "getRegionCode failed for ${case.iso}: ${case.expectedE164}"
            )
            assertTrue(
                CommonPhoneNumberEngine.getCountryName(case.expectedE164).endsWith("(+${case.callingCode})"),
                "getCountryName failed for ${case.iso}: ${case.expectedE164}"
            )
        }
    }

    @Test
    fun `disambiguates shared calling codes +1, +7, and +44`() {
        // NANP (+1)
        assertEquals("US", CommonPhoneNumberEngine.getRegionCode("+12025550123", "ZZ"))
        assertEquals("CA", CommonPhoneNumberEngine.getRegionCode("+14165550199", "ZZ"))
        assertEquals("CA", CommonPhoneNumberEngine.getRegionCode("+16045550199", "ZZ"))
        assertEquals("CA", CommonPhoneNumberEngine.getRegionCode("+18735550199", "ZZ"))
        assertEquals("BS", CommonPhoneNumberEngine.getRegionCode("+12423221234", "ZZ"))
        assertEquals("JM", CommonPhoneNumberEngine.getRegionCode("+16585550123", "ZZ"))
        assertEquals("JM", CommonPhoneNumberEngine.getRegionCode("+18765550123", "ZZ"))
        assertEquals("PR", CommonPhoneNumberEngine.getRegionCode("+17875550123", "ZZ"))
        assertEquals("PR", CommonPhoneNumberEngine.getRegionCode("+19395550123", "ZZ"))
        assertEquals("DO", CommonPhoneNumberEngine.getRegionCode("+18095550123", "ZZ"))
        assertEquals("TT", CommonPhoneNumberEngine.getRegionCode("+18685550123", "ZZ"))

        // Strict NANP NPA/NXX validation
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+11025550123", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+12021550123", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+19115550123", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+12029110123", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+1202555012", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+120255501234", "US"))

        // +7 RU vs KZ
        assertEquals("KZ", CommonPhoneNumberEngine.getRegionCode("+77601234567", "ZZ"))
        assertEquals("KZ", CommonPhoneNumberEngine.getRegionCode("+77751234567", "ZZ"))
        assertEquals("RU", CommonPhoneNumberEngine.getRegionCode("+74951234567", "ZZ"))
        assertEquals("RU", CommonPhoneNumberEngine.getRegionCode("+79161234567", "ZZ"))

        // +44 GB + Crown dependencies
        assertEquals("GB", CommonPhoneNumberEngine.getRegionCode("+447700900123", "ZZ"))
        assertEquals("JE", CommonPhoneNumberEngine.getRegionCode("+441534123456", "ZZ"))
        assertEquals("GG", CommonPhoneNumberEngine.getRegionCode("+441481123456", "ZZ"))
        assertEquals("IM", CommonPhoneNumberEngine.getRegionCode("+441624123456", "ZZ"))
    }

    @Test
    fun `protects NANP 220, 231, 234, and 242 area codes from foreign hijacking`() {
        val nanpNumbers = listOf(
            "2205550123" to "+12205550123", // Ohio (not Gambia +220)
            "2315550123" to "+12315550123", // Michigan (not Liberia +231)
            "2345550123" to "+12345550123", // Ohio (not Nigeria +234)
            "2425550123" to "+12425550123"  // Bahamas (not Congo +242)
        )

        for ((raw, expectedE164) in nanpNumbers) {
            assertEquals(expectedE164, CommonPhoneNumberEngine.normalizeToE164(raw, "US"))
            assertEquals(expectedE164, CommonPhoneNumberEngine.normalizeToE164(raw, "CA"))
            assertTrue(CommonPhoneNumberEngine.isValidNumber(raw, "US"))
            assertNull(
                CommonPhoneNumberEngine.analyzeFormatIssue(raw, "US"),
                "10-digit NANP number $raw must not be flagged as missing foreign +"
            )
            assertNull(CommonPhoneNumberEngine.analyzeFormatIssue(raw, "CA"))
        }

        // Explicit +220 / +231 / +234 / +242 international numbers still resolve properly
        assertEquals("GM", CommonPhoneNumberEngine.getRegionCode("+2207123456", "US"))
        assertEquals("LR", CommonPhoneNumberEngine.getRegionCode("+231771234567", "US"))
        assertEquals("NG", CommonPhoneNumberEngine.getRegionCode("+2348031234567", "US"))
        assertEquals("CG", CommonPhoneNumberEngine.getRegionCode("+242061234567", "US"))

        // Unprefixed local mobile numbers in IN, CN, BR, IT, and ES must not collide with foreign calling codes
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("9601234567", "IN")) // IN Airtel, not +960 Maldives
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("13825550123", "CN")) // CN mobile, not +1-382 Canada
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("22987654321", "BR")) // BR Rio mobile, not +229 Benin
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("3471234567", "IT")) // IT mobile
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("678123456", "ES")) // ES mobile

        // Same-country bare international numbers still get flagged as missing '+'
        assertEquals("+919601234567", CommonPhoneNumberEngine.analyzeFormatIssue("919601234567", "IN")?.normalizedNumber)
        assertEquals("+8613825550123", CommonPhoneNumberEngine.analyzeFormatIssue("8613825550123", "CN")?.normalizedNumber)
        assertEquals("+34678123456", CommonPhoneNumberEngine.analyzeFormatIssue("34678123456", "ES")?.normalizedNumber)

        // Bare foreign international numbers on wide-range trunk-prefix countries (DE 6..12, AT 7..13)
        // must resolve to the foreign country rather than being hijacked as trunkless local numbers
        assertEquals("+33612345678", CommonPhoneNumberEngine.normalizeToE164("33612345678", "DE"))
        assertEquals("FR", CommonPhoneNumberEngine.getRegionCode("33612345678", "DE"))
        assertEquals("+447700900123", CommonPhoneNumberEngine.normalizeToE164("447700900123", "DE"))
        assertEquals("GB", CommonPhoneNumberEngine.getRegionCode("447700900123", "DE"))
        assertEquals("+2348031234567", CommonPhoneNumberEngine.normalizeToE164("2348031234567", "AT"))
        assertEquals("NG", CommonPhoneNumberEngine.getRegionCode("2348031234567", "AT"))
        // Trunk-omitted local fallback still works when not matching a foreign country code
        assertEquals("+447700900123", CommonPhoneNumberEngine.normalizeToE164("7700900123", "GB"))
    }

    @Test
    fun `preserves leading zero for Italy landlines and Cote dIvoire numbers`() {
        // Italy
        assertEquals("+390212345678", CommonPhoneNumberEngine.normalizeToE164("02 1234 5678", "IT"))
        assertEquals("+390612345678", CommonPhoneNumberEngine.normalizeToE164("0612345678", "IT"))
        assertEquals("+393471234567", CommonPhoneNumberEngine.normalizeToE164("347 123 4567", "IT"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+390212345678", "IT"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("0212345678", "IT"))
        val itIssue = CommonPhoneNumberEngine.analyzeFormatIssue("0212345678", "IT")
        assertNotNull(itIssue)
        assertEquals("+390212345678", itIssue.normalizedNumber)
        assertEquals("IT", itIssue.regionCode)

        // Côte d'Ivoire (10-digit NSN starting with 01/05/07)
        assertEquals("+2250707123456", CommonPhoneNumberEngine.normalizeToE164("0707123456", "CI"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+2250707123456", "ZZ"))
    }

    @Test
    fun `enforces strict ZZ validation so bare digits never match as foreign numbers`() {
        // Explicit '+' succeeds
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+2348031234567", "ZZ"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+12025550123", "ZZ"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+447700900123", "ZZ"))

        // Bare digits MUST return false under "ZZ" (protects Nigerian 11-digit NIN/BVN detection)
        assertFalse(CommonPhoneNumberEngine.isValidNumber("12025550123", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("22151801930", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("2348031234567", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("08031234567", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("002348031234567", "ZZ"))

        // Senegal length mismatch (+221 + 8 = 11 digits instead of 12) must fail
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+22151801930", "ZZ"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+221771234567", "ZZ"))

        // Unknown region must never silently fall back to Nigerian +234
        assertEquals("08031234567", CommonPhoneNumberEngine.normalizeToE164("08031234567", "ZZ"))
        assertEquals("08031234567", CommonPhoneNumberEngine.normalizeToE164("08031234567", "XX"))
        assertEquals("08031234567", CommonPhoneNumberEngine.normalizeToE164("08031234567", ""))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("08031234567", "ZZ"))
    }

    @Test
    fun `handles leading whitespace, USSD codes, and 00 or 011 IDD prefixes safely`() {
        // analyzeFormatIssue must ignore leading whitespace before +, *, #, 00, and NANP 011
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("  +2348031234567", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("  *123#", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("\t#31#08031234567", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("  002348031234567", "GB"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("00447700900123", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("  011447700900123", "US"))

        // normalizeToE164 handles valid 00 and NANP 011 IDD prefixes cleanly
        assertEquals("+2348031234567", CommonPhoneNumberEngine.normalizeToE164("002348031234567", "GB"))
        assertEquals("+447700900123", CommonPhoneNumberEngine.normalizeToE164("  00 44 7700 900123", "NG"))
        assertEquals("+2348031234567", CommonPhoneNumberEngine.normalizeToE164("0112348031234567", "US"))
        assertEquals("+390212345678", CommonPhoneNumberEngine.normalizeToE164("00390212345678", "FR"))

        // USSD/service codes never become +31...
        assertEquals("3108031234567", CommonPhoneNumberEngine.normalizeToE164(" #31#08031234567", "NG"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber(" #31#08031234567", "NG"))
    }

    @Test
    fun `rescues 11-digit Nigerian mobile numbers on US and CA locales`() {
        val usNormalized = CommonPhoneNumberEngine.normalizeToE164("08031234567", "US")
        val caNormalized = CommonPhoneNumberEngine.normalizeToE164("09012345678", "CA")
        assertEquals("+2348031234567", usNormalized)
        assertEquals("+2349012345678", caNormalized)

        val usIssue = CommonPhoneNumberEngine.analyzeFormatIssue("0803 123 4567", "US")
        assertNotNull(usIssue)
        assertEquals("+2348031234567", usIssue.normalizedNumber)
        assertEquals(234, usIssue.countryCode)
        assertEquals("NG", usIssue.regionCode)
        assertEquals("Nigeria", usIssue.displayCountry)

        val caIssue = CommonPhoneNumberEngine.analyzeFormatIssue("07061234567", "CA")
        assertNotNull(caIssue)
        assertEquals("+2347061234567", caIssue.normalizedNumber)
        assertEquals("NG", caIssue.regionCode)

        // 11-digit number not matching NG mobile prefix (0[789][01]) is not rescued
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("01234567890", "US"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("08031234567", "US"))

        // Missing '+' 13-digit Nigerian number resolves globally
        val bareNg = CommonPhoneNumberEngine.analyzeFormatIssue("2348031234567", "US")
        assertNotNull(bareNg)
        assertEquals("+2348031234567", bareNg.normalizedNumber)
        assertEquals("NG", bareNg.regionCode)
    }

    @Test
    fun `supports custom localized country name provider with English fallback`() {
        val issue = CommonPhoneNumberEngine.analyzeFormatIssue(
            rawNumber = "2348031234567",
            defaultRegion = "US",
            countryNameProvider = { iso -> if (iso == "NG") "Nigéria" else "" }
        )
        assertNotNull(issue)
        assertEquals("Nigéria", issue.displayCountry)

        val fallbackName = CommonPhoneNumberEngine.getCountryName(
            e164Number = "+491701234567",
            countryNameProvider = { "" }
        )
        assertEquals("Germany (+49)", fallbackName)
    }

    @Test
    fun `handles dial pauses and extensions safely without overwriting extensions in format issues`() {
        assertTrue("+1 (202) 555-0146,102#".hasDialPauseOrExtension())
        assertTrue("(202) 555-0146;102".hasDialPauseOrExtension())
        assertTrue("202-555-0146 ext. 102".hasDialPauseOrExtension())
        assertTrue("202-555-0146 x102".hasDialPauseOrExtension())
        assertTrue("202-555-0146#102".hasDialPauseOrExtension())
        assertFalse("+1 (202) 555-0146".hasDialPauseOrExtension())

        // Format standardization MUST return null so extensions are never stripped from contacts
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("202-555-0146,102#", "US"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("2348031234567,102", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("0803 123 4567;99", "NG"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("202-555-0146 ext 102", "US"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("202-555-0146 x102", "US"))

        // E.164 normalization and validation strip post-dial suffix cleanly for duplicate/WhatsApp matching
        assertEquals("+12025550146", CommonPhoneNumberEngine.normalizeToE164("+1 (202) 555-0146,102#", "US"))
        assertEquals("+12025550146", CommonPhoneNumberEngine.normalizeToE164("(202) 555-0146 ext. 102", "US"))
        assertEquals("+12025550146", CommonPhoneNumberEngine.normalizeToE164("202-555-0146;102", "US"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+1 (202) 555-0146,102#", "ZZ"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("(202) 555-0146 ext 102", "US"))
    }

    @Test
    fun `encodes and decodes raw contact lists safely across dial pauses and legacy comma strings`() {
        val singleWithPause = listOf("+1 (202) 555-0146,102#")
        val encodedSingle = encodeRawContactList(singleWithPause)
        assertTrue(encodedSingle.contains('\n'))
        assertEquals(singleWithPause, encodedSingle.decodeRawContactList())

        val multiWithPause = listOf("+1 (202) 555-0146,102#", "+1 202 555 0199")
        val encodedMulti = encodeRawContactList(multiWithPause)
        assertEquals(multiWithPause, encodedMulti.decodeRawContactList())

        // Legacy comma-encoded strings
        assertEquals(
            listOf("+1 (202) 555-0146,102#"),
            "+1 (202) 555-0146,102#".decodeRawContactList()
        )
        assertEquals(
            listOf("+1 (202) 555-0146,,102#"),
            "+1 (202) 555-0146,,102#".decodeRawContactList()
        )
        assertEquals(
            listOf("+2348031112222", "+2348093334444"),
            "+2348031112222,+2348093334444".decodeRawContactList()
        )
        assertEquals(
            listOf("ada@example.com", "work@example.com"),
            "ada@example.com, work@example.com".decodeRawContactList()
        )
    }

    @Test
    fun `supports Gabon, Slovakia, Lithuania dual trunk, Vatican City, Monaco, fixed lines, and +590 or new CA NPAs`() {
        // Gabon (GA): keeps mandatory leading '0' (8 digits)
        assertEquals("+24106031234", CommonPhoneNumberEngine.normalizeToE164("06 03 12 34", "GA"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("06 03 12 34", "GA"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+24106031234", "ZZ"))
        assertEquals("+24106031234", CommonPhoneNumberEngine.analyzeFormatIssue("06 03 12 34", "GA")?.normalizedNumber)

        // Slovakia (SK): trunk prefix "0"
        assertEquals("+421905123456", CommonPhoneNumberEngine.normalizeToE164("0905 123 456", "SK"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("0905 123 456", "SK"))
        assertEquals("+421905123456", CommonPhoneNumberEngine.analyzeFormatIssue("0905 123 456", "SK")?.normalizedNumber)

        // Lithuania (LT): accepts both "0" and legacy "8" trunk prefixes
        assertEquals("+37061234567", CommonPhoneNumberEngine.normalizeToE164("0 612 34567", "LT"))
        assertEquals("+37061234567", CommonPhoneNumberEngine.normalizeToE164("8 612 34567", "LT"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("061234567", "LT"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("861234567", "LT"))
        assertEquals("+37061234567", CommonPhoneNumberEngine.analyzeFormatIssue("061234567", "LT")?.normalizedNumber)
        assertEquals("+37061234567", CommonPhoneNumberEngine.analyzeFormatIssue("861234567", "LT")?.normalizedNumber)

        // Vatican City (VA) under +39 06698...
        assertEquals("VA", CommonPhoneNumberEngine.getRegionCode("+390669812345", "ZZ"))
        assertEquals("IT", CommonPhoneNumberEngine.getRegionCode("+390612345678", "ZZ"))
        assertEquals("+390669812345", CommonPhoneNumberEngine.normalizeToE164("06 698 12345", "VA"))
        assertEquals("VA", CommonPhoneNumberEngine.analyzeFormatIssue("0669812345", "IT")?.regionCode)

        // Monaco (MC): 8..9 digits + optional '0' trunk on 10-digit 06... mobile
        assertEquals("+37793152600", CommonPhoneNumberEngine.normalizeToE164("93 15 26 00", "MC"))
        assertEquals("+377612345678", CommonPhoneNumberEngine.normalizeToE164("06 12 34 56 78", "MC"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("06 12 34 56 78", "MC"))
        assertEquals("+377612345678", CommonPhoneNumberEngine.analyzeFormatIssue("06 12 34 56 78", "MC")?.normalizedNumber)

        // Fixed-line ranges: DZ (8..9), PE (8..9), BG (7..9), ZW (7..9), BD (8..10)
        assertEquals("+21321123456", CommonPhoneNumberEngine.normalizeToE164("021 12 34 56", "DZ"))
        assertEquals("+5112345678", CommonPhoneNumberEngine.normalizeToE164("01 234 5678", "PE"))
        assertEquals("+3592123456", CommonPhoneNumberEngine.normalizeToE164("02 123 456", "BG"))
        assertEquals("+2632421234", CommonPhoneNumberEngine.normalizeToE164("024 21234", "ZW"))
        assertEquals("+88029123456", CommonPhoneNumberEngine.normalizeToE164("02 9123456", "BD"))

        // New Canadian NPAs (257, 942, 600, 622, 633)
        for (npa in listOf("257", "942", "600", "622", "633")) {
            assertEquals("CA", CommonPhoneNumberEngine.getRegionCode("+1${npa}5550123", "ZZ"))
        }

        // +590 disambiguation (GP, BL, MF)
        assertEquals("GP", CommonPhoneNumberEngine.getRegionCode("+590590201234", "ZZ"))
        assertEquals("BL", CommonPhoneNumberEngine.getRegionCode("+590590271234", "ZZ"))
        assertEquals("MF", CommonPhoneNumberEngine.getRegionCode("+590590771234", "ZZ"))
    }

    @Test
    fun `prevents Italian 39x WindTre mobile self-cannibalization and strips redundant trunk zero after plus`() {
        // 10-digit Italian 392 mobile is local, NOT +39 + 8 digits
        assertEquals("+393921234567", CommonPhoneNumberEngine.normalizeToE164("392 123 4567", "IT"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("392 123 4567", "IT"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("392 123 4567", "IT"))
        assertNull(CommonPhoneNumberEngine.analyzeFormatIssue("390 123 4567", "IT"))

        // Genuine bare +39 international numbers on IT still normalize & detect missing '+'
        assertEquals("+393921234567", CommonPhoneNumberEngine.analyzeFormatIssue("39 392 123 4567", "IT")?.normalizedNumber)
        assertEquals("+390212345678", CommonPhoneNumberEngine.analyzeFormatIssue("39 02 1234 5678", "IT")?.normalizedNumber)

        // Explicit '+' handling: reject +0... or invalid lengths, and strip redundant trunk '0' after calling code
        assertEquals("08031234567", CommonPhoneNumberEngine.normalizeToE164("+08031234567", "NG"))
        assertEquals("123", CommonPhoneNumberEngine.normalizeToE164("+123", "US"))
        assertEquals("1234567890123456", CommonPhoneNumberEngine.normalizeToE164("+1234567890123456", "US"))
        assertEquals("+2348031234567", CommonPhoneNumberEngine.normalizeToE164("+234 0803 123 4567", "NG"))
        assertEquals("+447700900123", CommonPhoneNumberEngine.normalizeToE164("+44 (0) 7700 900123", "GB"))
        assertEquals("+491701234567", CommonPhoneNumberEngine.normalizeToE164("+49 (0) 170 1234567", "DE"))
    }

    @Test
    fun `handles Pass-4 trunkless bare international, multi-char trunk stripping, USSD extensions, and legacy list edge cases`() {
        // Trunkless countries (LU, AD, SM, BJ, GW) bare international numbers do not double-prefix
        assertEquals("+35227123456", CommonPhoneNumberEngine.normalizeToE164("352 27 12 34 56", "LU"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("352 27 12 34 56", "LU"))
        assertEquals("+376812345", CommonPhoneNumberEngine.normalizeToE164("376 812 345", "AD"))
        assertEquals("+3780549881234", CommonPhoneNumberEngine.normalizeToE164("378 0549 881234", "SM"))
        assertEquals("+2290197123456", CommonPhoneNumberEngine.normalizeToE164("229 01 97 12 34 56", "BJ"))
        assertEquals("+2459551234", CommonPhoneNumberEngine.normalizeToE164("245 955 1234", "GW"))

        // Multi-char trunk prefixes (HU "06", BY "80") stripped after '+' and accepted by isValidNumber
        assertEquals("+36201234567", CommonPhoneNumberEngine.normalizeToE164("+36 06 20 123 4567", "HU"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+36 06 20 123 4567", "ZZ"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+44 (0) 7700 900123", "ZZ"))
        assertEquals("+375291234567", CommonPhoneNumberEngine.normalizeToE164("+375 80 29 123 4567", "BY"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("+375 80 29 123 4567", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+36061234567", "ZZ"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("+3758017123456", "ZZ"))

        // Same-country bare international numbers accepted by isValidNumber in their region (never in ZZ)
        assertTrue(CommonPhoneNumberEngine.isValidNumber("491701234567", "DE"))
        assertTrue(CommonPhoneNumberEngine.isValidNumber("447700900123", "GB"))
        assertFalse(CommonPhoneNumberEngine.isValidNumber("491701234567", "ZZ"))

        // StringUtils: USSD/CLIR preservation + hyphen/word extension stripping + newline sanitization
        assertFalse("#31#08031234567".hasDialPauseOrExtension())
        assertFalse("*672025550146".hasDialPauseOrExtension())
        assertEquals("#31#08031234567", "#31#08031234567".stripPostDialOrExtension())
        assertEquals("*672025550146", "*672025550146".stripPostDialOrExtension())
        assertTrue("49-170-123456-x99".hasDialPauseOrExtension())
        assertEquals("49-170-123456", "49-170-123456-x99".stripPostDialOrExtension())
        assertTrue("(202) 555-0146 extension 102".hasDialPauseOrExtension())
        assertEquals("(202) 555-0146", "(202) 555-0146 extension 102".stripPostDialOrExtension())

        assertEquals(
            listOf("+1 202 555 0146", "+1 202 555 0199"),
            encodeRawContactList(listOf("+1 202\n555\r0146", "+1 202 555 0199")).decodeRawContactList()
        )
        assertEquals(listOf("131", "180"), "131, 180".decodeRawContactList())
        assertEquals(
            listOf("+2348031234567", "#31#08091234567"),
            "+2348031234567, #31#08091234567".decodeRawContactList()
        )
        assertEquals(
            listOf("+12025550146", "*672025550199"),
            "+12025550146, *672025550199".decodeRawContactList()
        )
        // Legacy comma-delimited 7-digit and 8-digit local numbers must remain separate numbers,
        // while explicit '#' or double-comma ',,' conference PINs still attach to the base number.
        assertEquals(
            listOf("21234567", "29876543"),
            "21234567,29876543".decodeRawContactList()
        )
        assertEquals(
            listOf("81234567", "91234567"),
            "81234567, 91234567".decodeRawContactList()
        )
        assertEquals(
            listOf("555-0146", "555-0199"),
            "555-0146,555-0199".decodeRawContactList()
        )
        assertEquals(
            listOf("+1 (202) 555-0146,8887777#"),
            "+1 (202) 555-0146,8887777#".decodeRawContactList()
        )
        assertEquals(
            listOf("+1 (202) 555-0146,,8887777"),
            "+1 (202) 555-0146,,8887777".decodeRawContactList()
        )
    }
}
