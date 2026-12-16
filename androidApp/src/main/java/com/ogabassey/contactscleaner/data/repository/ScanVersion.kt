package com.ogabassey.contactscleaner.data.repository

/** A later provider version must never authorize a mutation of an earlier scan. */
internal class ScanVersion(
    private val before: Map<Long, String>,
    private val after: Map<Long, String>,
) {
    operator fun get(id: Long): String? = before[id]?.takeIf { it == after[id] }
}
