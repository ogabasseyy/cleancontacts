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
