package com.ogabassey.contactscleaner.domain.model

// Do not rewrite an existing aggregate or link a partial selection.
fun singleRawIds(ids: List<Long>, rows: Map<Long, List<Long>>): List<Long>? {
    if (ids.size !in 2..20 || ids.toSet() != rows.keys) return null
    val raw = ids.map { rows[it]?.singleOrNull() ?: return null }
    return raw.takeIf { it.all { id -> id > 0 } && it.distinct().size == ids.size }
}

fun groupedIds(saved: List<Set<String>>, current: List<List<String?>>): Set<String> {
    val index = saved.toSet()
    return current.flatMap { group ->
        val ids = group.filterNotNull().toSet()
        if (ids.size >= 2 && ids.size == group.size && ids in index) ids else emptySet()
    }.toSet()
}

fun trashVersions(cards: List<Contact>): Set<Pair<Long, String>> =
    cards.mapNotNull { card -> card.platform_uid?.let { card.id to it } }.toSet()

private val EMBEDDED_NEWLINE_RUN_REGEX = Regex("[\\r\\n]+")

private fun equalIgnoringEmbeddedNewlines(a: String, b: String): Boolean {
    if (a == b) return true
    if (a.replace('\r', ' ').replace('\n', ' ') == b.replace('\r', ' ').replace('\n', ' ')) {
        return true
    }
    return a.replace(EMBEDDED_NEWLINE_RUN_REGEX, " ") == b.replace(EMBEDDED_NEWLINE_RUN_REGEX, " ")
}

// The search index flattens lists. Use native values for review, including dial pauses.
fun liveTrashCards(indexed: List<Contact>, live: List<Contact>): List<Contact>? {
    val byUid = live.associateBy { it.platform_uid }
    if (live.size != indexed.size || byUid.size != live.size) return null
    return indexed.map { card ->
        val current = byUid[card.platform_uid ?: return null] ?: return null
        if (current.id != card.id) return null
        if (!equalIgnoringEmbeddedNewlines(current.name.orEmpty(), card.name.orEmpty())) return null
        if (!equalIgnoringEmbeddedNewlines(current.emails.joinToString(","), card.emails.joinToString(","))) return null
        if (!equalIgnoringEmbeddedNewlines(current.numbers.joinToString(","), card.numbers.joinToString(","))) return null
        current.copy(accountName = card.accountName, accountType = card.accountType)
    }
}
