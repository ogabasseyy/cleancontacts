package com.ogabassey.contactscleaner

import android.content.ContentUris
import android.content.ContentValues
import android.provider.ContactsContract.CommonDataKinds.*
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.RawContacts
import androidx.test.platform.app.InstrumentationRegistry
import com.ogabassey.contactscleaner.data.source.ContactsProviderSource
import com.ogabassey.contactscleaner.domain.model.Contact
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LinkRoundTripTest {
    @Test fun preservesOriginalRowsAndRejectsChangedTrash() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = context.contentResolver
        val provider = ContactsProviderSource(context, resolver)
        val raws = mutableListOf<Long>()
        fun field(id: Long, mime: String, value: String) {
            checkNotNull(resolver.insert(Data.CONTENT_URI, ContentValues().apply {
                put(Data.RAW_CONTACT_ID, id)
                put(Data.MIMETYPE, mime)
                put(Data.DATA1, value)
            }))
        }
        fun parents() = raws.map { id ->
            resolver.query(ContentUris.withAppendedId(RawContacts.CONTENT_URI, id),
                arrayOf(RawContacts.CONTACT_ID), null, null, null)!!.use {
                check(it.moveToFirst())
                it.getLong(0)
            }
        }
        fun fields() = resolver.query(Data.CONTENT_URI,
            arrayOf(Data._ID, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1, Data.DATA2),
            "${Data.RAW_CONTACT_ID} IN (${raws.joinToString()})", null, Data._ID)!!.use {
            buildList { while (it.moveToNext()) add((0..4).map { col -> it.getString(col) }) }
        }
        try {
            for (name in listOf("CleanerFixtureA", "CleanerFixtureB")) {
                val id = ContentUris.parseId(checkNotNull(resolver.insert(RawContacts.CONTENT_URI, ContentValues())))
                raws.add(id)
                field(id, StructuredName.CONTENT_ITEM_TYPE, name)
                field(id, Phone.CONTENT_ITEM_TYPE, "+12025550146")
                field(id, Note.CONTENT_ITEM_TYPE, "Private fixture $name")
                field(id, StructuredPostal.CONTENT_ITEM_TYPE, "Address $name")
            }
            val before = fields()
            val ids = parents()
            assertEquals(2, ids.distinct().size)
            val tokens = provider.trashTokens(ids)
            var journal = emptyList<Long>()
            assertTrue(provider.linkContacts(ids, tokens) { journal = it })
            assertEquals(raws, journal)
            assertEquals(1, parents().distinct().size)
            assertEquals(before, fields())
            assertTrue(provider.unlinkContacts(journal))
            assertEquals(2, parents().distinct().size)
            assertEquals(before, fields())
            val target = parents().first()
            val card = Contact(target, null, emptyList(), normalizedNumber = null,
                platform_uid = provider.trashTokens(listOf(target)).getValue(target))
            field(raws.first(), Email.CONTENT_ITEM_TYPE, "changed@example.com")
            assertFalse(provider.purge(listOf(card)))
            assertEquals(2, parents().distinct().size)
            assertTrue(provider.purge(listOf(card.copy(platform_uid = provider.trashTokens(listOf(target)).getValue(target)))))
        } finally {
            raws.forEach { resolver.delete(ContentUris.withAppendedId(RawContacts.CONTENT_URI, it), null, null) }
        }
    }
}
