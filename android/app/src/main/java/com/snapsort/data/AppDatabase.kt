package com.snapsort.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

/**
 * `snapsort.db`, schema version 1 (detailed-design 4-1). Schema JSON is exported to
 * `android/app/schemas/`. Any schema change needs a real Migration: destructive migration is
 * forbidden, because losing the records would resend every photo.
 */
@Database(entities = [BatchRunEntity::class, PhotoRecordEntity::class], version = 1, exportSchema = true)
@TypeConverters(StatusConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun batchRunDao(): BatchRunDao

    abstract fun photoRecordDao(): PhotoRecordDao

    companion object {
        const val NAME = "snapsort.db"

        fun build(context: Context): AppDatabase =
            Room
                .databaseBuilder(context.applicationContext, AppDatabase::class.java, NAME)
                .build()
    }
}
