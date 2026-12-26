package com.ogabassey.contactscleaner.util

private val DIAL_PAUSE_OR_EXT_REGEX =
    Regex("(?i)(?:[,;]|[\\d)]\\s*[-./]?\\s*(?:ext\\.?|extension|x)\\s*\\d|\\s+(?:ext\\.?|extension|x)\\s*\\d)")

private val TRAILING_EXTENSION_REGEX =
    Regex("(?i)^(.*?[\\d)])\\s*[-./]?\\s*(?:ext\\.?|extension|x)\\s*\\d+.*$")

/**
 * Splits a string by a given character and returns only the non-blank segments.
 * Eliminates the intermediate List allocation from calling .split().filter { ... }.
 */
fun String.splitAndFilterNotBlank(delimiter: Char = ','): List<String> {
    if (isEmpty()) return emptyList()
    var result: ArrayList<String>? = null
    var startIndex = 0
    while (true) {
        val delimiterIndex = indexOf(delimiter, startIndex)
        val endIndex = if (delimiterIndex == -1) length else delimiterIndex

        var isBlank = true
        for (i in startIndex until endIndex) {
            if (!this[i].isWhitespace()) {
                isBlank = false
                break
            }
        }

        if (!isBlank) {
            if (result == null) result = ArrayList()
            result.add(substring(startIndex, endIndex))
        }

        if (delimiterIndex == -1) break
        startIndex = delimiterIndex + 1
    }
    return result ?: emptyList()
}

/**
 * Finds the first non-blank segment in a string delimited by a character.
 * Eliminates the intermediate List allocation from calling .split().filter { ... }.firstOrNull().
 */
fun String.firstNonBlankSegment(delimiter: Char = ','): String? {
    if (isEmpty()) return null
    var startIndex = 0
    while (true) {
        val delimiterIndex = indexOf(delimiter, startIndex)
        val endIndex = if (delimiterIndex == -1) length else delimiterIndex

        var isBlank = true
        for (i in startIndex until endIndex) {
            if (!this[i].isWhitespace()) {
                isBlank = false
                break
            }
        }

        if (!isBlank) {
            return substring(startIndex, endIndex)
        }

        if (delimiterIndex == -1) break
        startIndex = delimiterIndex + 1
    }
    return null
}

/**
 * Encodes a list of raw contact numbers or emails without breaking comma dial pauses (e.g. `,102#`).
 *
 * - Blank items are trimmed and omitted.
 * - A single item without commas is stored verbatim.
 * - A single item containing a comma gets a trailing `\n` sentinel so [decodeRawContactList] uses
 *   newline splitting while SQL `TRIM(raw_numbers)` still sees the first character cleanly.
 * - Multi-item lists are joined with `\n`.
 */
fun encodeRawContactList(items: List<String>): String {
    if (items.isEmpty()) return ""
    val cleaned = ArrayList<String>(items.size)
    for (i in items.indices) {
        val trimmed = items[i].replace('\r', ' ').replace('\n', ' ').trim()
        if (trimmed.isNotEmpty()) {
            cleaned.add(trimmed)
        }
    }
    if (cleaned.isEmpty()) return ""
    if (cleaned.size == 1) {
        val single = cleaned[0]
        return if (',' in single) "$single\n" else single
    }
    return cleaned.joinToString("\n")
}

/**
 * Decodes a raw contact numbers/emails string encoded by [encodeRawContactList], with a legacy
 * comma-delimited fallback that preserves dial-pause / extension suffixes (e.g. `+1 (202) 555-0146,102#`).
 */
fun String.decodeRawContactList(): List<String> {
    if (isBlank()) return emptyList()
    if (contains('\n')) {
        val lines = splitAndFilterNotBlank('\n')
        val trimmedLines = ArrayList<String>(lines.size)
        for (i in lines.indices) {
            val t = lines[i].trim()
            if (t.isNotEmpty()) trimmedLines.add(t)
        }
        return trimmedLines
    }
    if (!contains(',')) {
        return listOf(trim())
    }

    val rawSegments = split(',')
    val result = ArrayList<String>(rawSegments.size)
    var pendingCommas = 0

    for (i in rawSegments.indices) {
        val rawSeg = rawSegments[i]
        if (rawSeg.isBlank()) {
            if (result.isNotEmpty()) {
                pendingCommas++
            }
            continue
        }

        val trimmedStart = rawSeg.trimStart()
        val trimmedEnd = rawSeg.trimEnd()
        val trimmed = trimmedStart.trimEnd()
        val digitCount = trimmed.count { it.isDigit() }
        val prevDigits = if (result.isNotEmpty()) {
            result.last().stripPostDialOrExtension().count { it.isDigit() }
        } else {
            0
        }
        val startsWithStarOrHash = trimmedStart.startsWith('*') || trimmedStart.startsWith('#')

        val canAttachToPreviousPhone = result.isNotEmpty() &&
            prevDigits >= 7 &&
            '@' !in rawSeg &&
            '@' !in result.last() &&
            !trimmedStart.startsWith('+') &&
            !(startsWithStarOrHash && digitCount >= 7) &&
            trimmed.any { it.isDigit() || it == '*' || it == '#' }

        val isShortPauseOrExtension = digitCount in 0..6 ||
            (digitCount in 7..8 &&
                !rawSeg.contains(' ') &&
                !startsWithStarOrHash &&
                (pendingCommas > 0 || trimmedEnd.endsWith('#') || trimmed.any { it.isLetter() }))

        if (canAttachToPreviousPhone && isShortPauseOrExtension) {
            val commas = if (pendingCommas <= 0) "," else ",".repeat(pendingCommas + 1)
            result[result.lastIndex] = result.last() + commas + trimmedEnd
        } else {
            result.add(trimmed)
        }
        pendingCommas = 0
    }

    return result
}

/**
 * Returns true if a phone string contains a dial pause (`,`), wait (`;`), post-dial `#` suffix
 * after the leading character, or extension marker (`ext`, `ext.`, `x` followed by digits).
 */
fun String.hasDialPauseOrExtension(): Boolean {
    if (isBlank()) return false
    val trimmed = trim()
    val first = trimmed[0]
    if (first == '*' || first == '#') return false
    var hasAsciiLetter = false
    for (i in trimmed.indices) {
        when (trimmed[i]) {
            ',', ';' -> return true
            '#' -> if (i > 0) return true
            in 'a'..'z', in 'A'..'Z' -> hasAsciiLetter = true
        }
    }
    return hasAsciiLetter && DIAL_PAUSE_OR_EXT_REGEX.containsMatchIn(trimmed)
}

/**
 * Strips any post-dial pause/wait/extension suffix (`,102#`, `;102`, `ext. 102`, `x102`, trailing `#...`)
 * so the base subscriber number can be validated or normalized to E.164 for duplicate/WhatsApp matching
 * without corrupting the base number's length.
 *
 * USSD / CLIR codes starting with `*` or `#` (e.g. `#31#08031234567`, `*672025550146`) are returned unchanged.
 */
fun String.stripPostDialOrExtension(): String {
    if (isEmpty()) return this
    for (i in indices) {
        val c = this[i]
        if (!c.isWhitespace()) {
            if (c == '*' || c == '#') return this
            break
        }
    }
    var base = this

    val commaIdx = base.indexOf(',')
    if (commaIdx >= 0) base = base.substring(0, commaIdx)

    val semiIdx = base.indexOf(';')
    if (semiIdx >= 0) base = base.substring(0, semiIdx)

    var firstNonWs = -1
    for (i in base.indices) {
        val c = base[i]
        if (!c.isWhitespace()) {
            if (firstNonWs == -1) {
                firstNonWs = i
            } else if (c == '#') {
                base = base.substring(0, i)
                break
            }
        }
    }

    var hasX = false
    for (i in base.indices) {
        val c = base[i]
        if (c == 'x' || c == 'X') {
            hasX = true
            break
        }
    }
    if (hasX) {
        val match = TRAILING_EXTENSION_REGEX.matchEntire(base.trimEnd())
        if (match != null) {
            base = match.groupValues[1]
        }
    }

    return base
}
