package com.mihwar.browser

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        BookmarkEntity::class,
        HistoryEntity::class,
        MemoryNoteEntity::class,
        DownloadEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class MihwarDatabase : RoomDatabase() {
    abstract fun bookmarkDao(): BookmarkDao
    abstract fun historyDao(): HistoryDao
    abstract fun memoryNoteDao(): MemoryNoteDao
    abstract fun downloadDao(): DownloadDao

    companion object {
        private const val DB_NAME = "mihwar_browser_v1.db"

        /**
         * Safe non-destructive migration from Room v1 to v2 adding Downloads Center
         * status, progress, host, localUri, systemDownloadId, and retry metadata.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN sourceHost TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN status TEXT NOT NULL DEFAULT 'COMPLETED'")
                db.execSQL("ALTER TABLE downloads ADD COLUMN downloadedBytes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN totalBytes INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE downloads ADD COLUMN systemDownloadId INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE downloads ADD COLUMN localUri TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN refererUrl TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN userAgent TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_downloads_status ON downloads(status)")
            }
        }

        @Volatile
        private var INSTANCE: MihwarDatabase? = null

        fun getInstance(context: Context): MihwarDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    MihwarDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
