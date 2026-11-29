package com.example.captionstudio.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [ProjectEntity::class], version = 2, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
  abstract fun projectDao(): ProjectDao

  companion object {
    @Volatile private var instance: AppDatabase? = null

    val MIGRATION_1_2: Migration =
      object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
          db.execSQL("ALTER TABLE projects ADD COLUMN isDraft INTEGER NOT NULL DEFAULT 1")
        }
      }

    fun getInstance(context: Context): AppDatabase {
      return instance
        ?: synchronized(this) {
          instance
            ?: Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "caption_studio_local.db",
              )
              .addMigrations(MIGRATION_1_2)
              .fallbackToDestructiveMigrationOnDowngrade(true)
              .build()
              .also { instance = it }
        }
    }
  }
}
