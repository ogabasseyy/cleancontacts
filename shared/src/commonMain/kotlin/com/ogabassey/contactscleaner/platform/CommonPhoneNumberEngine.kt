package com.ogabassey.contactscleaner.platform

import com.ogabassey.contactscleaner.util.extractDigits
import com.ogabassey.contactscleaner.util.extractDigitsAndPlus
import com.ogabassey.contactscleaner.util.hasDialPauseOrExtension
import com.ogabassey.contactscleaner.util.stripPostDialOrExtension

/**
 * Per-country ITU-T E.164 numbering plan specification.
 */
data class CountryPhoneSpec(
    val regionIso: String,
    val countryCode: String,
    val nationalLengths: IntRange,
    val trunkPrefix: String? = "0",
    val englishName: String
)

/**
 * Pure-Kotlin Multiplatform ITU-T E.164 phone number engine covering 240+ countries & territories.
 *
 * Designed for O(1) lookups (hash maps + longest-prefix calling code match 3 -> 2 -> 1 digits)
 * with zero platform dependencies so iOS (and common tests) match Android's libphonenumber
 * invariants without adding heavy binary frameworks.
 */
object CommonPhoneNumberEngine {

    private const val UNKNOWN_REGION = "ZZ"
    private const val UNKNOWN_REGION_DISPLAY = "Unknown Region"
    private const val MIN_E164_DIGITS = 7
    private const val MAX_E164_DIGITS = 15

    // Canadian NANP area codes (distinct from US under shared calling code +1)
    private val CANADIAN_AREA_CODES: Set<String> = setOf(
        "204", "226", "236", "249", "250", "257", "263", "289", "306", "343", "354",
        "365", "367", "368", "382", "387", "403", "416", "418", "428", "431",
        "437", "438", "450", "468", "474", "506", "514", "519", "548", "579",
        "581", "584", "587", "600", "604", "613", "622", "633", "639", "647",
        "672", "683", "705", "709", "742", "753", "778", "780", "782", "807",
        "819", "825", "867", "873", "879", "902", "905", "942"
    )

    // Caribbean and Pacific NANP territory area codes under shared calling code +1
    private val NANP_TERRITORY_BY_AREA_CODE: Map<String, String> = mapOf(
        "242" to "BS",
        "246" to "BB",
        "264" to "AI",
        "268" to "AG",
        "284" to "VG",
        "340" to "VI",
        "345" to "KY",
        "441" to "BM",
        "473" to "GD",
        "649" to "TC",
        "658" to "JM",
        "876" to "JM",
        "664" to "MS",
        "670" to "MP",
        "671" to "GU",
        "684" to "AS",
        "721" to "SX",
        "758" to "LC",
        "767" to "DM",
        "784" to "VC",
        "787" to "PR",
        "939" to "PR",
        "809" to "DO",
        "829" to "DO",
        "849" to "DO",
        "868" to "TT",
        "869" to "KN"
    )

    val allSpecs: List<CountryPhoneSpec> = listOf(
        // --- Africa (58 entries + IO/AC) ---
        CountryPhoneSpec("DZ", "213", 8..9, "0", "Algeria"),
        CountryPhoneSpec("AO", "244", 9..9, null, "Angola"),
        CountryPhoneSpec("AC", "247", 4..5, null, "Ascension Island"),
        CountryPhoneSpec("BJ", "229", 8..10, null, "Benin"),
        CountryPhoneSpec("BW", "267", 7..8, null, "Botswana"),
        CountryPhoneSpec("IO", "246", 7..7, null, "British Indian Ocean Territory"),
        CountryPhoneSpec("BF", "226", 8..8, null, "Burkina Faso"),
        CountryPhoneSpec("BI", "257", 8..8, null, "Burundi"),
        CountryPhoneSpec("CV", "238", 7..7, null, "Cabo Verde"),
        CountryPhoneSpec("CM", "237", 9..9, null, "Cameroon"),
        CountryPhoneSpec("CF", "236", 8..8, null, "Central African Republic"),
        CountryPhoneSpec("TD", "235", 8..8, null, "Chad"),
        CountryPhoneSpec("KM", "269", 7..7, null, "Comoros"),
        CountryPhoneSpec("CG", "242", 9..9, null, "Congo"),
        CountryPhoneSpec("CD", "243", 7..9, "0", "DR Congo"),
        CountryPhoneSpec("CI", "225", 10..10, null, "Côte d'Ivoire"),
        CountryPhoneSpec("DJ", "253", 8..8, null, "Djibouti"),
        CountryPhoneSpec("EG", "20", 8..10, "0", "Egypt"),
        CountryPhoneSpec("GQ", "240", 9..9, null, "Equatorial Guinea"),
        CountryPhoneSpec("ER", "291", 7..7, "0", "Eritrea"),
        CountryPhoneSpec("SZ", "268", 8..8, null, "Eswatini"),
        CountryPhoneSpec("ET", "251", 9..9, "0", "Ethiopia"),
        CountryPhoneSpec("GA", "241", 8..8, null, "Gabon"),
        CountryPhoneSpec("GM", "220", 7..7, null, "Gambia"),
        CountryPhoneSpec("GH", "233", 9..9, "0", "Ghana"),
        CountryPhoneSpec("GN", "224", 8..9, null, "Guinea"),
        CountryPhoneSpec("GW", "245", 7..9, null, "Guinea-Bissau"),
        CountryPhoneSpec("KE", "254", 9..10, "0", "Kenya"),
        CountryPhoneSpec("LS", "266", 8..8, null, "Lesotho"),
        CountryPhoneSpec("LR", "231", 7..9, "0", "Liberia"),
        CountryPhoneSpec("LY", "218", 9..9, "0", "Libya"),
        CountryPhoneSpec("MG", "261", 9..9, "0", "Madagascar"),
        CountryPhoneSpec("MW", "265", 7..9, "0", "Malawi"),
        CountryPhoneSpec("ML", "223", 8..8, null, "Mali"),
        CountryPhoneSpec("MR", "222", 8..8, null, "Mauritania"),
        CountryPhoneSpec("MU", "230", 7..8, null, "Mauritius"),
        CountryPhoneSpec("YT", "262", 9..9, "0", "Mayotte"),
        CountryPhoneSpec("MA", "212", 9..9, "0", "Morocco"),
        CountryPhoneSpec("MZ", "258", 8..9, null, "Mozambique"),
        CountryPhoneSpec("NA", "264", 8..9, "0", "Namibia"),
        CountryPhoneSpec("NE", "227", 8..8, null, "Niger"),
        CountryPhoneSpec("NG", "234", 10..10, "0", "Nigeria"),
        CountryPhoneSpec("RE", "262", 9..9, "0", "Réunion"),
        CountryPhoneSpec("RW", "250", 9..9, "0", "Rwanda"),
        CountryPhoneSpec("SH", "290", 4..5, null, "Saint Helena"),
        CountryPhoneSpec("ST", "239", 7..7, null, "São Tomé and Príncipe"),
        CountryPhoneSpec("SN", "221", 9..9, null, "Senegal"),
        CountryPhoneSpec("SC", "248", 7..7, null, "Seychelles"),
        CountryPhoneSpec("SL", "232", 8..8, "0", "Sierra Leone"),
        CountryPhoneSpec("SO", "252", 7..9, "0", "Somalia"),
        CountryPhoneSpec("ZA", "27", 9..9, "0", "South Africa"),
        CountryPhoneSpec("SS", "211", 9..9, "0", "South Sudan"),
        CountryPhoneSpec("SD", "249", 9..9, "0", "Sudan"),
        CountryPhoneSpec("TZ", "255", 9..9, "0", "Tanzania"),
        CountryPhoneSpec("TG", "228", 8..8, null, "Togo"),
        CountryPhoneSpec("TN", "216", 8..8, null, "Tunisia"),
        CountryPhoneSpec("UG", "256", 9..9, "0", "Uganda"),
        CountryPhoneSpec("EH", "212", 9..9, "0", "Western Sahara"),
        CountryPhoneSpec("ZM", "260", 9..9, "0", "Zambia"),
        CountryPhoneSpec("ZW", "263", 7..9, "0", "Zimbabwe"),

        // --- Europe (53 entries) ---
        CountryPhoneSpec("AX", "358", 5..12, "0", "Åland Islands"),
        CountryPhoneSpec("AL", "355", 8..9, "0", "Albania"),
        CountryPhoneSpec("AD", "376", 6..9, null, "Andorra"),
        CountryPhoneSpec("AT", "43", 7..13, "0", "Austria"),
        CountryPhoneSpec("BY", "375", 9..10, "80", "Belarus"),
        CountryPhoneSpec("BE", "32", 8..9, "0", "Belgium"),
        CountryPhoneSpec("BA", "387", 8..9, "0", "Bosnia and Herzegovina"),
        CountryPhoneSpec("BG", "359", 7..9, "0", "Bulgaria"),
        CountryPhoneSpec("HR", "385", 8..9, "0", "Croatia"),
        CountryPhoneSpec("CY", "357", 8..8, null, "Cyprus"),
        CountryPhoneSpec("CZ", "420", 9..9, null, "Czechia"),
        CountryPhoneSpec("DK", "45", 8..8, null, "Denmark"),
        CountryPhoneSpec("EE", "372", 7..8, null, "Estonia"),
        CountryPhoneSpec("FO", "298", 6..6, null, "Faroe Islands"),
        CountryPhoneSpec("FI", "358", 5..12, "0", "Finland"),
        CountryPhoneSpec("FR", "33", 9..9, "0", "France"),
        CountryPhoneSpec("DE", "49", 6..12, "0", "Germany"),
        CountryPhoneSpec("GI", "350", 8..8, null, "Gibraltar"),
        CountryPhoneSpec("GR", "30", 10..10, null, "Greece"),
        CountryPhoneSpec("GG", "44", 10..10, "0", "Guernsey"),
        CountryPhoneSpec("HU", "36", 8..9, "06", "Hungary"),
        CountryPhoneSpec("IS", "354", 7..7, null, "Iceland"),
        CountryPhoneSpec("IE", "353", 7..9, "0", "Ireland"),
        CountryPhoneSpec("IM", "44", 10..10, "0", "Isle of Man"),
        // Italy MUST keep leading '0' on geographic landlines (e.g. 02 1234 5678 -> +390212345678)
        CountryPhoneSpec("IT", "39", 8..11, null, "Italy"),
        CountryPhoneSpec("JE", "44", 10..10, "0", "Jersey"),
        CountryPhoneSpec("XK", "383", 8..9, "0", "Kosovo"),
        CountryPhoneSpec("LV", "371", 8..8, null, "Latvia"),
        CountryPhoneSpec("LI", "423", 7..9, null, "Liechtenstein"),
        CountryPhoneSpec("LT", "370", 8..8, "0", "Lithuania"),
        CountryPhoneSpec("LU", "352", 6..11, null, "Luxembourg"),
        CountryPhoneSpec("MT", "356", 8..8, null, "Malta"),
        CountryPhoneSpec("MD", "373", 8..8, "0", "Moldova"),
        CountryPhoneSpec("MC", "377", 8..9, null, "Monaco"),
        CountryPhoneSpec("ME", "382", 8..8, "0", "Montenegro"),
        CountryPhoneSpec("NL", "31", 9..9, "0", "Netherlands"),
        CountryPhoneSpec("MK", "389", 8..8, "0", "North Macedonia"),
        CountryPhoneSpec("NO", "47", 8..8, null, "Norway"),
        CountryPhoneSpec("PL", "48", 9..9, null, "Poland"),
        CountryPhoneSpec("PT", "351", 9..9, null, "Portugal"),
        CountryPhoneSpec("RO", "40", 9..9, "0", "Romania"),
        CountryPhoneSpec("RU", "7", 10..10, "8", "Russia"),
        CountryPhoneSpec("SM", "378", 6..10, null, "San Marino"),
        CountryPhoneSpec("RS", "381", 8..9, "0", "Serbia"),
        CountryPhoneSpec("SK", "421", 9..9, "0", "Slovakia"),
        CountryPhoneSpec("SI", "386", 8..8, "0", "Slovenia"),
        CountryPhoneSpec("ES", "34", 9..9, null, "Spain"),
        CountryPhoneSpec("SJ", "47", 8..8, null, "Svalbard and Jan Mayen"),
        CountryPhoneSpec("SE", "46", 7..10, "0", "Sweden"),
        CountryPhoneSpec("CH", "41", 9..9, "0", "Switzerland"),
        CountryPhoneSpec("UA", "380", 9..9, "0", "Ukraine"),
        CountryPhoneSpec("GB", "44", 9..10, "0", "United Kingdom"),
        CountryPhoneSpec("VA", "39", 8..11, null, "Vatican City"),

        // --- Americas: NANP (+1, 25 entries) ---
        CountryPhoneSpec("US", "1", 10..10, "1", "United States"),
        CountryPhoneSpec("CA", "1", 10..10, "1", "Canada"),
        CountryPhoneSpec("AS", "1", 10..10, "1", "American Samoa"),
        CountryPhoneSpec("AI", "1", 10..10, "1", "Anguilla"),
        CountryPhoneSpec("AG", "1", 10..10, "1", "Antigua and Barbuda"),
        CountryPhoneSpec("BS", "1", 10..10, "1", "Bahamas"),
        CountryPhoneSpec("BB", "1", 10..10, "1", "Barbados"),
        CountryPhoneSpec("BM", "1", 10..10, "1", "Bermuda"),
        CountryPhoneSpec("VG", "1", 10..10, "1", "British Virgin Islands"),
        CountryPhoneSpec("KY", "1", 10..10, "1", "Cayman Islands"),
        CountryPhoneSpec("DM", "1", 10..10, "1", "Dominica"),
        CountryPhoneSpec("DO", "1", 10..10, "1", "Dominican Republic"),
        CountryPhoneSpec("GD", "1", 10..10, "1", "Grenada"),
        CountryPhoneSpec("GU", "1", 10..10, "1", "Guam"),
        CountryPhoneSpec("JM", "1", 10..10, "1", "Jamaica"),
        CountryPhoneSpec("MS", "1", 10..10, "1", "Montserrat"),
        CountryPhoneSpec("MP", "1", 10..10, "1", "Northern Mariana Islands"),
        CountryPhoneSpec("PR", "1", 10..10, "1", "Puerto Rico"),
        CountryPhoneSpec("KN", "1", 10..10, "1", "Saint Kitts and Nevis"),
        CountryPhoneSpec("LC", "1", 10..10, "1", "Saint Lucia"),
        CountryPhoneSpec("VC", "1", 10..10, "1", "Saint Vincent and the Grenadines"),
        CountryPhoneSpec("SX", "1", 10..10, "1", "Sint Maarten"),
        CountryPhoneSpec("TT", "1", 10..10, "1", "Trinidad and Tobago"),
        CountryPhoneSpec("TC", "1", 10..10, "1", "Turks and Caicos Islands"),
        CountryPhoneSpec("VI", "1", 10..10, "1", "U.S. Virgin Islands"),

        // --- Americas: Latin America & Non-NANP Caribbean (33 entries) ---
        CountryPhoneSpec("AR", "54", 10..11, "0", "Argentina"),
        CountryPhoneSpec("AW", "297", 7..7, null, "Aruba"),
        CountryPhoneSpec("BZ", "501", 7..7, null, "Belize"),
        CountryPhoneSpec("BO", "591", 8..8, "0", "Bolivia"),
        CountryPhoneSpec("BQ", "599", 7..7, null, "Caribbean Netherlands"),
        CountryPhoneSpec("BR", "55", 10..11, "0", "Brazil"),
        CountryPhoneSpec("CL", "56", 9..9, null, "Chile"),
        CountryPhoneSpec("CO", "57", 10..10, null, "Colombia"),
        CountryPhoneSpec("CR", "506", 8..8, null, "Costa Rica"),
        CountryPhoneSpec("CU", "53", 8..8, "0", "Cuba"),
        CountryPhoneSpec("CW", "599", 7..8, null, "Curaçao"),
        CountryPhoneSpec("EC", "593", 8..9, "0", "Ecuador"),
        CountryPhoneSpec("SV", "503", 8..8, null, "El Salvador"),
        CountryPhoneSpec("FK", "500", 5..5, null, "Falkland Islands"),
        CountryPhoneSpec("GF", "594", 9..9, "0", "French Guiana"),
        CountryPhoneSpec("GL", "299", 6..6, null, "Greenland"),
        CountryPhoneSpec("GP", "590", 9..9, "0", "Guadeloupe"),
        CountryPhoneSpec("GT", "502", 8..8, null, "Guatemala"),
        CountryPhoneSpec("GY", "592", 7..7, null, "Guyana"),
        CountryPhoneSpec("HT", "509", 8..8, null, "Haiti"),
        CountryPhoneSpec("HN", "504", 8..8, null, "Honduras"),
        CountryPhoneSpec("MQ", "596", 9..9, "0", "Martinique"),
        CountryPhoneSpec("MX", "52", 10..10, null, "Mexico"),
        CountryPhoneSpec("NI", "505", 8..8, null, "Nicaragua"),
        CountryPhoneSpec("PA", "507", 7..8, null, "Panama"),
        CountryPhoneSpec("PY", "595", 9..9, "0", "Paraguay"),
        CountryPhoneSpec("PE", "51", 8..9, "0", "Peru"),
        CountryPhoneSpec("BL", "590", 9..9, "0", "Saint Barthélemy"),
        CountryPhoneSpec("MF", "590", 9..9, "0", "Saint Martin"),
        CountryPhoneSpec("PM", "508", 6..6, "0", "Saint Pierre and Miquelon"),
        CountryPhoneSpec("SR", "597", 6..7, null, "Suriname"),
        CountryPhoneSpec("UY", "598", 8..8, "0", "Uruguay"),
        CountryPhoneSpec("VE", "58", 10..10, "0", "Venezuela"),

        // --- Middle East (15 entries) ---
        CountryPhoneSpec("BH", "973", 8..8, null, "Bahrain"),
        CountryPhoneSpec("IR", "98", 10..10, "0", "Iran"),
        CountryPhoneSpec("IQ", "964", 8..10, "0", "Iraq"),
        CountryPhoneSpec("IL", "972", 8..9, "0", "Israel"),
        CountryPhoneSpec("JO", "962", 8..9, "0", "Jordan"),
        CountryPhoneSpec("KW", "965", 8..8, null, "Kuwait"),
        CountryPhoneSpec("LB", "961", 7..8, "0", "Lebanon"),
        CountryPhoneSpec("OM", "968", 8..8, null, "Oman"),
        CountryPhoneSpec("PS", "970", 8..9, "0", "Palestine"),
        CountryPhoneSpec("QA", "974", 8..8, null, "Qatar"),
        CountryPhoneSpec("SA", "966", 9..9, "0", "Saudi Arabia"),
        CountryPhoneSpec("SY", "963", 8..9, "0", "Syria"),
        CountryPhoneSpec("TR", "90", 10..10, "0", "Turkey"),
        CountryPhoneSpec("AE", "971", 8..9, "0", "United Arab Emirates"),
        CountryPhoneSpec("YE", "967", 7..9, "0", "Yemen"),

        // --- Asia (35 entries) ---
        CountryPhoneSpec("AF", "93", 9..9, "0", "Afghanistan"),
        CountryPhoneSpec("AM", "374", 8..8, "0", "Armenia"),
        CountryPhoneSpec("AZ", "994", 9..9, "0", "Azerbaijan"),
        CountryPhoneSpec("BD", "880", 8..10, "0", "Bangladesh"),
        CountryPhoneSpec("BT", "975", 7..8, null, "Bhutan"),
        CountryPhoneSpec("BN", "673", 7..7, null, "Brunei"),
        CountryPhoneSpec("KH", "855", 8..9, "0", "Cambodia"),
        CountryPhoneSpec("CN", "86", 10..11, "0", "China"),
        CountryPhoneSpec("GE", "995", 9..9, "0", "Georgia"),
        CountryPhoneSpec("HK", "852", 8..8, null, "Hong Kong"),
        CountryPhoneSpec("IN", "91", 10..10, "0", "India"),
        CountryPhoneSpec("ID", "62", 8..12, "0", "Indonesia"),
        CountryPhoneSpec("JP", "81", 9..10, "0", "Japan"),
        CountryPhoneSpec("KZ", "7", 10..10, "8", "Kazakhstan"),
        CountryPhoneSpec("KG", "996", 9..9, "0", "Kyrgyzstan"),
        CountryPhoneSpec("LA", "856", 8..10, "0", "Laos"),
        CountryPhoneSpec("MO", "853", 8..8, null, "Macau"),
        CountryPhoneSpec("MY", "60", 8..10, "0", "Malaysia"),
        CountryPhoneSpec("MV", "960", 7..7, null, "Maldives"),
        CountryPhoneSpec("MN", "976", 8..8, "0", "Mongolia"),
        CountryPhoneSpec("MM", "95", 7..10, "0", "Myanmar"),
        CountryPhoneSpec("NP", "977", 8..10, "0", "Nepal"),
        CountryPhoneSpec("KP", "850", 8..10, "0", "North Korea"),
        CountryPhoneSpec("PK", "92", 9..10, "0", "Pakistan"),
        CountryPhoneSpec("PH", "63", 8..10, "0", "Philippines"),
        CountryPhoneSpec("SG", "65", 8..8, null, "Singapore"),
        CountryPhoneSpec("KR", "82", 8..10, "0", "South Korea"),
        CountryPhoneSpec("LK", "94", 9..9, "0", "Sri Lanka"),
        CountryPhoneSpec("TW", "886", 8..9, "0", "Taiwan"),
        CountryPhoneSpec("TJ", "992", 9..9, "8", "Tajikistan"),
        CountryPhoneSpec("TH", "66", 8..9, "0", "Thailand"),
        CountryPhoneSpec("TL", "670", 7..8, null, "Timor-Leste"),
        CountryPhoneSpec("TM", "993", 8..8, "8", "Turkmenistan"),
        CountryPhoneSpec("UZ", "998", 9..9, "8", "Uzbekistan"),
        CountryPhoneSpec("VN", "84", 9..10, "0", "Vietnam"),

        // --- Oceania (23 entries) ---
        CountryPhoneSpec("AU", "61", 9..9, "0", "Australia"),
        CountryPhoneSpec("CX", "61", 9..9, "0", "Christmas Island"),
        CountryPhoneSpec("CC", "61", 9..9, "0", "Cocos (Keeling) Islands"),
        CountryPhoneSpec("CK", "682", 5..5, null, "Cook Islands"),
        CountryPhoneSpec("FJ", "679", 7..7, null, "Fiji"),
        CountryPhoneSpec("PF", "689", 6..8, null, "French Polynesia"),
        CountryPhoneSpec("KI", "686", 5..8, null, "Kiribati"),
        CountryPhoneSpec("MH", "692", 7..7, "1", "Marshall Islands"),
        CountryPhoneSpec("FM", "691", 7..7, "1", "Micronesia"),
        CountryPhoneSpec("NR", "674", 7..7, null, "Nauru"),
        CountryPhoneSpec("NC", "687", 6..6, null, "New Caledonia"),
        CountryPhoneSpec("NZ", "64", 8..10, "0", "New Zealand"),
        CountryPhoneSpec("NU", "683", 4..7, null, "Niue"),
        CountryPhoneSpec("NF", "672", 6..6, null, "Norfolk Island"),
        CountryPhoneSpec("PW", "680", 7..7, null, "Palau"),
        CountryPhoneSpec("PG", "675", 7..8, null, "Papua New Guinea"),
        CountryPhoneSpec("WS", "685", 5..7, null, "Samoa"),
        CountryPhoneSpec("SB", "677", 5..7, null, "Solomon Islands"),
        CountryPhoneSpec("TK", "690", 4..7, null, "Tokelau"),
        CountryPhoneSpec("TO", "676", 5..7, null, "Tonga"),
        CountryPhoneSpec("TV", "688", 5..6, null, "Tuvalu"),
        CountryPhoneSpec("VU", "678", 5..7, null, "Vanuatu"),
        CountryPhoneSpec("WF", "681", 6..6, null, "Wallis and Futuna")
    )

    // O(1) lookup by uppercase ISO 3166-1 alpha-2 code
    private val byRegionIso: Map<String, CountryPhoneSpec> = allSpecs.associateBy { it.regionIso }

    // O(1) lookup by ITU-T calling code (prefix-free; queried longest 3 -> 2 -> 1 digits)
    private val byCallingCode: Map<String, List<CountryPhoneSpec>> = allSpecs.groupBy { it.countryCode }

    private val nanpRegions: Set<String> = allSpecs
        .filter { it.countryCode == "1" }
        .mapTo(HashSet()) { it.regionIso }

    val supportedRegions: Set<String> get() = byRegionIso.keys

    fun getSpec(regionIso: String): CountryPhoneSpec? = byRegionIso[normalizeRegionIso(regionIso)]

    fun isNanpRegion(regionIso: String): Boolean = normalizeRegionIso(regionIso) in nanpRegions

    fun isValidNanpNational(national: String): Boolean {
        if (national.length != 10) return false
        val npa0 = national[0]
        val nxx0 = national[3]
        if (npa0 !in '2'..'9' || nxx0 !in '2'..'9') return false
        // Reject N11 service codes (e.g. 211, 311, 411, 511, 611, 711, 811, 911) in NPA or NXX
        if (national[1] == '1' && national[2] == '1') return false
        if (national[4] == '1' && national[5] == '1') return false
        return true
    }

    fun getEnglishCountryName(regionIso: String): String {
        val normalized = normalizeRegionIso(regionIso)
        if (normalized.isEmpty() || normalized == UNKNOWN_REGION) return UNKNOWN_REGION_DISPLAY
        return byRegionIso[normalized]?.englishName ?: "Region $normalized"
    }

    fun normalizeToE164(number: String, defaultRegion: String): String {
        if (number.isBlank()) return ""
        val firstChar = firstNonWhitespaceChar(number) ?: return ""

        // Preserve carrier/USSD codes (never normalize #31#... or *123# as phone numbers)
        if (firstChar == '*' || firstChar == '#') {
            return number.extractDigits()
        }

        val baseNumber = number.stripPostDialOrExtension()
        val cleaned = baseNumber.extractDigitsAndPlus()
        if (cleaned.isEmpty()) return ""
        val digits = cleaned.extractDigits()
        if (digits.isEmpty()) return ""

        // 1. Explicit '+' international number
        if (firstChar == '+') {
            if (digits.startsWith("0") || digits.length < 4) return digits
            if (digits.length <= MAX_E164_DIGITS && resolveInternational(digits) != null) {
                return "+$digits"
            }
            val stripped = stripRedundantTrunkAfterCallingCode(digits)
            if (stripped != null) {
                return "+$stripped"
            }
            return if (digits.length in 4..MAX_E164_DIGITS) "+$digits" else digits
        }

        val region = normalizeRegionIso(defaultRegion)

        // 2. International dialing prefixes: 00 (ITU) or 011 (NANP)
        val withoutIdd = stripIddPrefix(digits, region)
        if (withoutIdd != null) {
            return if (resolveInternational(withoutIdd) != null) "+$withoutIdd" else digits
        }

        // 3. Primary local/national rules for defaultRegion (NANP, explicit trunk prefix,
        //    trunkless numbering plans, same-country bare international, and IN/CN/BR mobile)
        //    run BEFORE foreign calling-code resolution so NANP 220/231/234/242 and IN 960 / CN 138
        //    are never hijacked by foreign country codes.
        val spec = byRegionIso[region]
        if (spec != null) {
            val localNormalized = normalizePrimaryLocalForSpec(digits, spec)
            if (localNormalized != null) return localNormalized
        }

        // 4. Cross-region Nigerian mobile rescue for US/CA devices (11-digit 0[789][01]xxxxxxxx)
        if ((region == "US" || region == "CA") && isNigerianLocalMobile(digits)) {
            return "+234${digits.substring(1)}"
        }

        // 5. Bare international number matching a valid country calling code + length
        //    (runs before trunk-omitted fallback so e.g. FR "33612345678" or GB "447700900123"
        //    on a German DE 6..12 device resolves to +33 / +44 rather than +49).
        if (resolveInternational(digits) != null) {
            return "+$digits"
        }

        // 6. Fallback: trunk-omitted local number in a trunk-prefix country (e.g. GB "7700900123")
        if (spec != null && spec.trunkPrefix != null && spec.countryCode != "1" && spec.regionIso != "NG") {
            if (!digits.startsWith("0") && digits.length in spec.nationalLengths) {
                return "+${spec.countryCode}$digits"
            }
        }

        // 7. Never silently fall back to "234" when defaultRegion is unknown
        return digits
    }

    fun isValidNumber(number: String, region: String): Boolean {
        if (number.isBlank()) return false
        val firstChar = firstNonWhitespaceChar(number) ?: return false
        if (firstChar == '*' || firstChar == '#') return false

        val baseNumber = number.stripPostDialOrExtension()
        val digits = baseNumber.extractDigits()

        // 1. Explicit '+' international validation (works for any region including "ZZ")
        if (firstChar == '+') {
            if (digits.startsWith("0") || digits.length < 4) return false
            if (digits.length <= MAX_E164_DIGITS && resolveInternational(digits) != null) {
                return true
            }
            return stripRedundantTrunkAfterCallingCode(digits) != null
        }

        if (digits.length !in 4..MAX_E164_DIGITS) return false

        val normalizedRegion = normalizeRegionIso(region)

        // "ZZ" strictly requires an explicit '+' prefix — bare digits MUST return false
        // so SensitiveDataDetector never misclassifies 11-digit Nigerian NINs/BVNs as valid numbers.
        if (normalizedRegion.isEmpty() || normalizedRegion == UNKNOWN_REGION) {
            return false
        }

        // 2. IDD dialing prefix (00 ITU or 011 NANP)
        val withoutIdd = stripIddPrefix(digits, normalizedRegion)
        if (withoutIdd != null) {
            return resolveInternational(withoutIdd) != null
        }

        // 3. Local/national or same-country bare international validation for the given region
        val spec = byRegionIso[normalizedRegion] ?: return false
        if (isValidLocalForSpec(digits, spec)) return true
        return digits.startsWith(spec.countryCode) &&
            resolveInternational(digits)?.countryCode == spec.countryCode
    }

    fun analyzeFormatIssue(
        rawNumber: String,
        defaultRegion: String,
        countryNameProvider: ((String) -> String)? = null
    ): FormatAnalysis? {
        if (rawNumber.isBlank()) return null
        val firstChar = firstNonWhitespaceChar(rawNumber) ?: return null

        // Already international, USSD/service code, or has dial-pause / extension suffix
        if (firstChar == '+' || firstChar == '*' || firstChar == '#' || rawNumber.hasDialPauseOrExtension()) {
            return null
        }

        val digits = rawNumber.extractDigits()
        if (digits.length !in MIN_E164_DIGITS..MAX_E164_DIGITS) return null

        val region = normalizeRegionIso(defaultRegion)

        // 00... (and 011... on NANP) are explicit IDD dialing prefixes, NOT missing-plus local issues
        if (digits.startsWith("00") || (region in nanpRegions && digits.startsWith("011"))) {
            return null
        }

        // Guard valid 10-digit NANP local numbers so area codes like 220 (OH), 231 (MI),
        // 234 (OH), and 242 (BS) are never misclassified as +220 (GM), +231 (LR), +234 (NG), or +242 (CG).
        if (region in nanpRegions && digits.length == 10 && isValidNanpNational(digits)) {
            return null
        }

        // 1. Cross-region Nigerian mobile rescue on US/CA devices (11-digit 0[789][01]xxxxxxxx)
        if ((region == "US" || region == "CA") && isNigerianLocalMobile(digits)) {
            return buildFormatAnalysis(
                normalizedNumber = "+234${digits.substring(1)}",
                countryCode = 234,
                regionCode = "NG",
                countryNameProvider = countryNameProvider
            )
        }

        // 2. Single-trunk-prefix / leading-zero local number for defaultRegion
        val defaultSpec = byRegionIso[region]
        if (defaultSpec != null) {
            val localIssue = analyzeLocalFormatIssue(digits, defaultSpec, countryNameProvider)
            if (localIssue != null) return localIssue

            // Protect valid unprefixed local numbers (e.g. IN 960..., CN 138..., BR 22..., ES/NO/IT mobile)
            // from colliding with foreign calling codes such as +960 (MV), +1 (NANP), or +224/+225.
            if (isUnprefixedLocalNationalNumber(digits, defaultSpec)) {
                return null
            }
        }

        // 3. Missing '+' international number
        val intlMatch = resolveInternational(digits)
        if (intlMatch != null) {
            return buildFormatAnalysis(
                normalizedNumber = "+$digits",
                countryCode = intlMatch.countryCode.toInt(),
                regionCode = intlMatch.regionIso,
                countryNameProvider = countryNameProvider
            )
        }

        return null
    }

    fun getCountryName(
        e164Number: String,
        countryNameProvider: ((String) -> String)? = null
    ): String {
        val digits = e164Number.extractDigits()
        if (digits.isEmpty()) return UNKNOWN_REGION_DISPLAY
        val match = resolveInternational(digits) ?: return UNKNOWN_REGION_DISPLAY
        val display = resolveDisplayCountry(match.regionIso, countryNameProvider)
        return "$display (+${match.countryCode})"
    }

    fun getRegionCode(number: String, defaultRegion: String): String {
        if (number.isBlank()) return normalizeDefaultOrUnknown(defaultRegion)
        val firstChar = firstNonWhitespaceChar(number) ?: return normalizeDefaultOrUnknown(defaultRegion)
        if (firstChar == '*' || firstChar == '#') return normalizeDefaultOrUnknown(defaultRegion)

        val digits = number.stripPostDialOrExtension().extractDigits()
        if (digits.isEmpty()) return normalizeDefaultOrUnknown(defaultRegion)

        // 1. Explicit '+' international number
        if (firstChar == '+') {
            resolveInternational(digits)?.let { return it.regionIso }
            stripRedundantTrunkAfterCallingCode(digits)?.let { stripped ->
                resolveInternational(stripped)?.let { return it.regionIso }
            }
            return UNKNOWN_REGION
        }

        val region = normalizeRegionIso(defaultRegion)

        // 2. IDD prefix (00 ITU or 011 NANP)
        val withoutIdd = stripIddPrefix(digits, region)
        if (withoutIdd != null) {
            return resolveInternational(withoutIdd)?.regionIso ?: UNKNOWN_REGION
        }

        // 3. Check primary local rules for defaultRegion FIRST (protects NANP 220/231/234/242 and IN/CN/BR)
        val spec = byRegionIso[region]
        if (spec != null && isPrimaryLocalForSpec(digits, spec)) {
            return when (spec.countryCode) {
                "1" -> {
                    val national = if (digits.length == 11 && digits[0] == '1') digits.substring(1) else digits
                    resolveNanpRegion(national)
                }
                "7" -> {
                    val national = if (digits.length == 11 && digits[0] == '8') digits.substring(1) else digits
                    resolvePlus7Region(national)
                }
                "39" -> resolvePlus39Region(digits)
                "590" -> {
                    val national = if (digits.length == 10 && digits[0] == '0') digits.substring(1) else digits
                    resolvePlus590Region(national)
                }
                else -> spec.regionIso
            }
        }

        // 4. Cross-region Nigerian mobile rescue on US/CA
        if ((region == "US" || region == "CA") && isNigerianLocalMobile(digits)) {
            return "NG"
        }

        // 5. Bare international number
        resolveInternational(digits)?.let { return it.regionIso }

        // 6. Trunk-omitted local fallback
        if (spec != null && isValidLocalForSpec(digits, spec)) {
            return spec.regionIso
        }

        return normalizeDefaultOrUnknown(region)
    }

    // --- Internal resolution helpers (O(1) longest-prefix match 3 -> 2 -> 1 digits) ---

    private fun resolveInternational(digits: String): CountryPhoneSpec? {
        val len = digits.length
        if (len < 4 || len > MAX_E164_DIGITS) return null

        val specs: List<CountryPhoneSpec>
        val codeLen: Int
        when {
            len >= 4 && byCallingCode.containsKey(digits.substring(0, 3)) -> {
                specs = byCallingCode.getValue(digits.substring(0, 3))
                codeLen = 3
            }
            len >= 3 && byCallingCode.containsKey(digits.substring(0, 2)) -> {
                specs = byCallingCode.getValue(digits.substring(0, 2))
                codeLen = 2
            }
            byCallingCode.containsKey(digits.substring(0, 1)) -> {
                specs = byCallingCode.getValue(digits.substring(0, 1))
                codeLen = 1
            }
            else -> return null
        }

        val national = digits.substring(codeLen)
        val callingCode = digits.substring(0, codeLen)

        return when (callingCode) {
            "1" -> {
                if (!isValidNanpNational(national)) return null
                byRegionIso[resolveNanpRegion(national)]
            }
            "7" -> {
                if (national.length != 10) return null
                byRegionIso[resolvePlus7Region(national)]
            }
            "39" -> {
                if (national.length !in 8..11) return null
                byRegionIso[resolvePlus39Region(national)]
            }
            "44" -> {
                if (national.startsWith("0") || national.length !in 9..10) return null
                val iso = resolvePlus44Region(national)
                val resolved = byRegionIso[iso] ?: byRegionIso["GB"]
                if (resolved != null && national.length in resolved.nationalLengths) resolved else null
            }
            "61" -> {
                if (national.startsWith("0") || national.length != 9) return null
                byRegionIso[resolvePlus61Region(national)]
            }
            "212" -> {
                if (national.startsWith("0") || national.length != 9) return null
                byRegionIso[resolvePlus212Region(national)]
            }
            "234" -> {
                if (!isValidNigerianNationalNumber(national)) return null
                byRegionIso["NG"]
            }
            "262" -> {
                if (national.startsWith("0") || national.length != 9) return null
                byRegionIso[resolvePlus262Region(national)]
            }
            "358" -> {
                if (national.startsWith("0") || national.length !in 5..12) return null
                byRegionIso[resolvePlus358Region(national)]
            }
            "47" -> {
                if (national.length != 8) return null
                byRegionIso[resolvePlus47Region(national)]
            }
            "590" -> {
                if (national.startsWith("0") || national.length != 9) return null
                byRegionIso[resolvePlus590Region(national)]
            }
            "599" -> {
                val iso = if (national.startsWith("3") || national.startsWith("4") || national.startsWith("7")) "BQ" else "CW"
                val resolved = byRegionIso[iso]
                if (resolved != null && national.length in resolved.nationalLengths) resolved else null
            }
            else -> specs.firstOrNull {
                val trunk = it.trunkPrefix
                val hasDomesticTrunk = trunk != null &&
                    (trunk == "0" || trunk.length > 1) &&
                    national.startsWith(trunk)
                national.length in it.nationalLengths && !hasDomesticTrunk
            }
        }
    }

    private fun stripRedundantTrunkAfterCallingCode(digits: String): String? {
        val len = digits.length
        if (len < 5 || len > MAX_E164_DIGITS + 2) return null

        val codeLen = when {
            len >= 5 && byCallingCode.containsKey(digits.substring(0, 3)) -> 3
            len >= 4 && byCallingCode.containsKey(digits.substring(0, 2)) -> 2
            byCallingCode.containsKey(digits.substring(0, 1)) -> 1
            else -> return null
        }

        val callingCode = digits.substring(0, codeLen)
        val nationalWithTrunk = digits.substring(codeLen)
        val specs = byCallingCode.getValue(callingCode)

        for (spec in specs) {
            val trunk = when {
                spec.trunkPrefix == "0" || (spec.trunkPrefix != null && spec.trunkPrefix.length > 1) ->
                    spec.trunkPrefix
                spec.regionIso == "MC" && digits.startsWith("37706") && len == 13 ->
                    "0"
                else -> null
            } ?: continue

            if (nationalWithTrunk.startsWith(trunk)) {
                val stripped = callingCode + nationalWithTrunk.substring(trunk.length)
                if (stripped.length in 4..MAX_E164_DIGITS && resolveInternational(stripped) != null) {
                    return stripped
                }
            }
        }
        return null
    }

    private fun resolveNanpRegion(national: String): String {
        val npa = national.substring(0, 3)
        NANP_TERRITORY_BY_AREA_CODE[npa]?.let { return it }
        if (npa in CANADIAN_AREA_CODES) return "CA"
        return "US"
    }

    private fun resolvePlus7Region(national: String): String {
        if (national.isEmpty()) return "RU"
        val d0 = national[0]
        if (d0 == '6') return "KZ"
        if (d0 == '7' && national.length >= 2 && national[1] in '0'..'8') return "KZ"
        return "RU"
    }

    private fun resolvePlus44Region(national: String): String = when {
        national.startsWith("1534") || national.startsWith("7509") ||
            national.startsWith("77003") || national.startsWith("77007") ||
            national.startsWith("77008") || national.startsWith("7797") ||
            national.startsWith("7829") || national.startsWith("7937") -> "JE"
        national.startsWith("1481") || national.startsWith("7781") ||
            national.startsWith("7839") || national.startsWith("7911") -> "GG"
        national.startsWith("1624") || national.startsWith("7524") ||
            national.startsWith("7624") || national.startsWith("7924") -> "IM"
        else -> "GB"
    }

    private fun resolvePlus61Region(national: String): String = when {
        national.startsWith("89162") -> "CC"
        national.startsWith("89164") -> "CX"
        else -> "AU"
    }

    private fun resolvePlus212Region(national: String): String =
        if (national.startsWith("5288") || national.startsWith("5289")) "EH" else "MA"

    private fun resolvePlus262Region(national: String): String =
        if (national.startsWith("269") || national.startsWith("639")) "YT" else "RE"

    private fun resolvePlus358Region(national: String): String =
        if (national.startsWith("18")) "AX" else "FI"

    private fun resolvePlus47Region(national: String): String =
        if (national.startsWith("79")) "SJ" else "NO"

    private fun resolvePlus39Region(national: String): String =
        if (national.startsWith("06698")) "VA" else "IT"

    private fun resolvePlus590Region(national: String): String {
        if (national.length < 5) return "GP"
        return when (national.substring(0, 5)) {
            "59027", "59029", "59051", "59052", "59087" -> "BL"
            "59000", "59007", "59009", "59013", "59030",
            "59043", "59050", "59056", "59058", "59077", "59079" -> "MF"
            else -> "GP"
        }
    }

    private fun stripLocalTrunkPrefix(digits: String, spec: CountryPhoneSpec): String? {
        val trunk = spec.trunkPrefix
        if (trunk != null && digits.startsWith(trunk)) {
            val national = digits.substring(trunk.length)
            if (national.length in spec.nationalLengths) return national
        }
        // Lithuania (LT) migrated from trunk "8" to "0", and accepts both in existing contacts
        if (spec.regionIso == "LT" && digits.startsWith("8")) {
            val national = digits.substring(1)
            if (national.length in spec.nationalLengths) return national
        }
        // Monaco (MC) allows optional French-style '0' trunk on 10-digit mobile numbers (06... -> +3776...)
        if (spec.regionIso == "MC" && digits.length == 10 && digits.startsWith("06")) {
            return digits.substring(1)
        }
        return null
    }

    private fun isBarePlus39International(digits: String): Boolean {
        if (!digits.startsWith("39") || digits.length < 10) return false
        // 10-digit 39[0-3]xxxxxxx numbers are local Italian WindTre mobiles, NOT +39 + 8-digit NSN
        if (digits.length == 10 && digits[2] in '0'..'3') return false
        val rem = digits.substring(2)
        return (rem.startsWith("0") && rem.length in 8..11) ||
            (rem.startsWith("3") && rem.length in 9..10)
    }

    private fun normalizePrimaryLocalForSpec(digits: String, spec: CountryPhoneSpec): String? {
        if (spec.countryCode == "1") {
            if (digits.length == 10 && isValidNanpNational(digits)) return "+1$digits"
            if (digits.length == 11 && digits[0] == '1' && isValidNanpNational(digits.substring(1))) {
                return "+$digits"
            }
            return null
        }

        if (spec.regionIso == "NG") {
            if (isNigerianLocalMobile(digits)) return "+234${digits.substring(1)}"
            if (digits.length == 10 && isValidNigerianNationalNumber(digits)) return "+234$digits"
            return null
        }

        val trunkStripped = stripLocalTrunkPrefix(digits, spec)
        if (trunkStripped != null) {
            return "+${spec.countryCode}$trunkStripped"
        }

        // Preserve leading '0' for countries without a trunk prefix (IT, CI, BJ, GA, SM, VA, etc.),
        // except when digits are already a bare +39 international number (e.g. 39021234567).
        val trunk = spec.trunkPrefix
        if (trunk == null) {
            if (spec.countryCode == "39" && isBarePlus39International(digits)) {
                return "+$digits"
            }
            if (spec.countryCode != "39" &&
                digits.startsWith(spec.countryCode) &&
                (digits.length - spec.countryCode.length) in spec.nationalLengths
            ) {
                return "+$digits"
            }
            if (digits.length in spec.nationalLengths) {
                return "+${spec.countryCode}$digits"
            }
            return null
        }

        // Same-country international format missing '+'
        if (digits.startsWith(spec.countryCode)) {
            val national = digits.substring(spec.countryCode.length)
            if (national.length in spec.nationalLengths && !(trunk == "0" && national.startsWith("0"))) {
                return "+$digits"
            }
        }

        // Verified trunkless national mobile/DDD formats (BR, CN, IN)
        if (isUnprefixedLocalNationalNumber(digits, spec)) {
            return "+${spec.countryCode}$digits"
        }

        return null
    }

    private fun isPrimaryLocalForSpec(digits: String, spec: CountryPhoneSpec): Boolean {
        if (spec.countryCode == "1") {
            val national = if (digits.length == 11 && digits[0] == '1') digits.substring(1) else digits
            return isValidNanpNational(national)
        }
        if (spec.regionIso == "NG") {
            return isNigerianLocalMobile(digits) ||
                (digits.length == 10 && isValidNigerianNationalNumber(digits))
        }
        if (stripLocalTrunkPrefix(digits, spec) != null) {
            return true
        }
        val trunk = spec.trunkPrefix
        if (trunk == null) {
            if (spec.countryCode == "39" && isBarePlus39International(digits)) return false
            return digits.length in spec.nationalLengths
        }
        return isUnprefixedLocalNationalNumber(digits, spec)
    }

    private fun isValidLocalForSpec(digits: String, spec: CountryPhoneSpec): Boolean {
        if (spec.countryCode == "1") {
            val national = if (digits.length == 11 && digits[0] == '1') digits.substring(1) else digits
            return isValidNanpNational(national)
        }

        if (spec.regionIso == "NG") {
            if (isNigerianLocalMobile(digits)) return true
            return false
        }

        if (stripLocalTrunkPrefix(digits, spec) != null) {
            return true
        }

        val trunk = spec.trunkPrefix
        if (trunk != null && digits.startsWith(trunk)) {
            return false
        }

        if (trunk == null) {
            if (spec.countryCode == "39" && isBarePlus39International(digits)) return false
            return digits.length in spec.nationalLengths
        }

        if (!digits.startsWith("0") && digits.length in spec.nationalLengths) {
            return true
        }

        return false
    }

    private fun isUnprefixedLocalNationalNumber(digits: String, spec: CountryPhoneSpec): Boolean {
        if (digits.startsWith("0")) return false
        if (spec.countryCode == "39") {
            if (isBarePlus39International(digits)) return false
            return digits.length in spec.nationalLengths
        }
        // Allow same-country bare international numbers (e.g. 23480..., 49170..., 9198..., 86138...)
        // to proceed to missing-'+' detection when stripping countryCode still yields a valid NSN.
        if (digits.startsWith(spec.countryCode) &&
            (digits.length - spec.countryCode.length) in spec.nationalLengths
        ) {
            return false
        }

        return when {
            spec.trunkPrefix == null -> digits.length in spec.nationalLengths
            spec.regionIso == "IN" -> digits.length == 10 && digits[0] in '6'..'9'
            spec.regionIso == "CN" -> digits.length == 11 && digits[0] == '1' && digits[1] in '3'..'9'
            spec.regionIso == "BR" -> digits.length in 10..11 && digits[0] in '1'..'9' && digits[1] in '1'..'9'
            else -> false
        }
    }

    private fun analyzeLocalFormatIssue(
        digits: String,
        spec: CountryPhoneSpec,
        countryNameProvider: ((String) -> String)?
    ): FormatAnalysis? {
        if (spec.regionIso == "NG") {
            if (isNigerianLocalMobile(digits)) {
                return buildFormatAnalysis(
                    normalizedNumber = "+234${digits.substring(1)}",
                    countryCode = 234,
                    regionCode = "NG",
                    countryNameProvider = countryNameProvider
                )
            }
            return null
        }

        if (spec.countryCode == "1") {
            if (digits.length == 11 && digits[0] == '1' && isValidNanpNational(digits.substring(1))) {
                val resolvedIso = resolveNanpRegion(digits.substring(1))
                return buildFormatAnalysis(
                    normalizedNumber = "+$digits",
                    countryCode = 1,
                    regionCode = resolvedIso,
                    countryNameProvider = countryNameProvider
                )
            }
            return null
        }

        val trunkStripped = stripLocalTrunkPrefix(digits, spec)
        if (trunkStripped != null) {
            val resolvedIso = when (spec.countryCode) {
                "7" -> resolvePlus7Region(trunkStripped)
                "590" -> resolvePlus590Region(trunkStripped)
                else -> spec.regionIso
            }
            return buildFormatAnalysis(
                normalizedNumber = "+${spec.countryCode}$trunkStripped",
                countryCode = spec.countryCode.toInt(),
                regionCode = resolvedIso,
                countryNameProvider = countryNameProvider
            )
        }

        if (spec.trunkPrefix != null) {
            return null
        }

        // Countries with no trunk prefix (e.g. IT landlines, VA, GA, CI, BJ) keep leading '0' in E.164
        if (digits.startsWith("0") && digits.length in spec.nationalLengths) {
            val resolvedIso = if (spec.countryCode == "39") resolvePlus39Region(digits) else spec.regionIso
            return buildFormatAnalysis(
                normalizedNumber = "+${spec.countryCode}$digits",
                countryCode = spec.countryCode.toInt(),
                regionCode = resolvedIso,
                countryNameProvider = countryNameProvider
            )
        }

        return null
    }

    private fun stripIddPrefix(digits: String, region: String): String? {
        if (region.isEmpty() || region == UNKNOWN_REGION) return null
        return when {
            region in nanpRegions -> {
                if (digits.startsWith("011") && digits.length >= 10) digits.substring(3) else null
            }
            else -> {
                if (digits.startsWith("00") && digits.length >= 9) digits.substring(2) else null
            }
        }
    }

    private fun isValidNigerianNationalNumber(national: String): Boolean {
        if (national.length != 10) return false
        val d0 = national[0]
        val d1 = national[1]
        return (d0 == '7' || d0 == '8' || d0 == '9') && (d1 == '0' || d1 == '1')
    }

    private fun isNigerianLocalMobile(digits: String): Boolean {
        return digits.length == 11 &&
            digits[0] == '0' &&
            (digits[1] == '7' || digits[1] == '8' || digits[1] == '9') &&
            (digits[2] == '0' || digits[2] == '1')
    }

    private fun buildFormatAnalysis(
        normalizedNumber: String,
        countryCode: Int,
        regionCode: String,
        countryNameProvider: ((String) -> String)?
    ): FormatAnalysis = FormatAnalysis(
        normalizedNumber = normalizedNumber,
        countryCode = countryCode,
        regionCode = regionCode,
        displayCountry = resolveDisplayCountry(regionCode, countryNameProvider)
    )

    private fun resolveDisplayCountry(
        regionIso: String,
        countryNameProvider: ((String) -> String)?
    ): String {
        val localized = countryNameProvider?.invoke(regionIso)?.takeIf { it.isNotBlank() }
        return localized ?: getEnglishCountryName(regionIso)
    }

    private fun normalizeRegionIso(region: String): String = region.trim().uppercase()

    private fun normalizeDefaultOrUnknown(region: String): String {
        val normalized = normalizeRegionIso(region)
        return if (normalized.isEmpty()) UNKNOWN_REGION else normalized
    }

    private fun firstNonWhitespaceChar(input: String): Char? {
        for (i in input.indices) {
            val c = input[i]
            if (!c.isWhitespace()) return c
        }
        return null
    }
}
