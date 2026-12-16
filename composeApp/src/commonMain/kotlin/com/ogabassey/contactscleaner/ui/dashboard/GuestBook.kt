package com.ogabassey.contactscleaner.ui.dashboard

import com.ogabassey.contactscleaner.domain.model.Contact

// Session-only fixtures. No provider, billing or cloud dependencies.
internal data class GuestBook(
    val cards: List<Contact> = listOf(
        Contact(1, "Ada Okafor", listOf("+1 202 555 0146"), normalizedNumber = null),
        Contact(2, "Ada", listOf("+1 202 555 0146"), listOf("ada@example.com"), null),
        Contact(3, "Sam", listOf("(202) 555-0118"), normalizedNumber = "+12025550118"),
        Contact(4, null, emptyList(), normalizedNumber = null)
    ),
    private val previous: GuestBook? = null
) {
    val canUndo get() = previous != null
    fun undo() = previous ?: this
    private fun change(next: List<Contact>) = if (cards == next) this else GuestBook(next, this)
    fun remove() = change(cards.filterNot { it.name == null && it.numbers.isEmpty() && it.emails.isEmpty() })
    fun format() = change(cards.map { card ->
        card.normalizedNumber?.let { card.copy(numbers = listOf(it)) } ?: card
    })
    fun link(): GuestBook {
        val matches = cards.filter { it.numbers == cards.first().numbers }
        if (matches.size < 2) return this
        val combined = matches.first().copy(emails = matches.flatMap { it.emails }.distinct())
        return change(listOf(combined) + cards.filterNot { it in matches })
    }
}
