package com.ogabassey.contactscleaner.data.db

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "ALTER TABLE whatsapp_cache ADD COLUMN hasWhatsApp INTEGER NOT NULL DEFAULT 1"
        )
    }
}

val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_contacts_matching_key ON contacts (`matching_key`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS index_contacts_duplicate_type_matching_key ON contacts (`duplicate_type`, `matching_key`)"
        )
        connection.execSQL(
            "ALTER TABLE whatsapp_cache ADD COLUMN usyncVerifiedAt INTEGER NOT NULL DEFAULT 0"
        )
    }
}
