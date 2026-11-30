package com.hybris.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * 1.15: ordine delle playlist scelto a mano. Si parte dall'ordine di prima (le più nuove in
 * cima): sortOrder = -createdAt, la stessa regola delle playlist create da qui in poi.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `playlists` ADD COLUMN `sortOrder` INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE `playlists` SET `sortOrder` = -`createdAt`")
    }
}

/** 1.27: ascolti segnati come puntate di podcast (fuori da statistiche e Wrapped). */
val MIGRATION_10_11 = object : Migration(10, 11) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE `play_events` ADD COLUMN `podcast` INTEGER NOT NULL DEFAULT 0")
    }
}
