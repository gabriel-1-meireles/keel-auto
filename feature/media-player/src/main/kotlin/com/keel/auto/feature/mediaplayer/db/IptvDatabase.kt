package com.keel.auto.feature.mediaplayer.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Room SQLite database backing large IPTV playlists, indexed channel search, and resume history. */
@Database(
    entities = [
        PlaylistEntity::class,
        HiddenGroupEntity::class,
        MediaChannelEntity::class,
        ResumePositionEntity::class
    ],
    version = 2,
    exportSchema = false
)
internal abstract class IptvDatabase : RoomDatabase() {
    abstract fun iptvDao(): IptvDao

    companion object {
        private const val DB_NAME = "keel_iptv_catalog.db"

        private val MIGRATION_1_2 =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("ALTER TABLE media_channels ADD COLUMN origin TEXT NOT NULL DEFAULT ''")
                    db.execSQL("ALTER TABLE media_channels ADD COLUMN clearKeyDrm TEXT NOT NULL DEFAULT ''")
                }
            }

        @Volatile
        private var instance: IptvDatabase? = null

        @Suppress("TooGenericExceptionCaught")
        fun getOrNull(context: Context): IptvDatabase? {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: try {
                    val appContext = context.applicationContext ?: context
                    val created =
                        Room
                            .databaseBuilder(appContext, IptvDatabase::class.java, DB_NAME)
                            .addMigrations(MIGRATION_1_2)
                            .allowMainThreadQueries()
                            .fallbackToDestructiveMigration(dropAllTables = true)
                            .build()
                    // Probe openability so pure-JVM unit tests without Android SQLite fall back cleanly.
                    created.openHelper.readableDatabase
                    instance = created
                    created
                } catch (_: Throwable) {
                    null
                }
            }
        }
    }
}
