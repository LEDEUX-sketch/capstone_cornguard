package com.cornguard.app.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.cornguard.app.data.local.db.dao.DiagnosisRecordDao
import com.cornguard.app.data.local.db.dao.DiseaseReferenceDao
import com.cornguard.app.data.local.db.dao.FarmDao
import com.cornguard.app.data.local.db.entity.DiagnosisRecordEntity
import com.cornguard.app.data.local.db.entity.DiseaseReferenceEntity
import com.cornguard.app.data.local.db.entity.FarmEntity

/**
 * The guaranteed-offline SQLite store (claude/01_MASTER_DEVELOPMENT_CONTEXT.md Offline Data).
 * Cached community content, if implemented, must live elsewhere and never be merged into this
 * database (claude/08_DATA_AND_INTEGRATION_CONTRACT.md CachedCommunityContent rule).
 */
@Database(
    entities = [DiagnosisRecordEntity::class, DiseaseReferenceEntity::class, FarmEntity::class],
    version = 5,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun diagnosisRecordDao(): DiagnosisRecordDao
    abstract fun diseaseReferenceDao(): DiseaseReferenceDao
    abstract fun farmDao(): FarmDao

    companion object {
        private const val DATABASE_NAME = "cornguard.db"

        /** v2: disease references gain `causes` and `duration` (caps 3 knowledge base). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `disease_references` ADD COLUMN `causes` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `disease_references` ADD COLUMN `duration` TEXT NOT NULL DEFAULT ''")
            }
        }

        /** v3: disease references gain review metadata (`reviewStatus`, `reviewedBy`, `reviewedAt`). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `disease_references` ADD COLUMN `reviewStatus` TEXT NOT NULL DEFAULT 'unreviewed'")
                db.execSQL("ALTER TABLE `disease_references` ADD COLUMN `reviewedBy` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `disease_references` ADD COLUMN `reviewedAt` INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** v4: scans gain the offline share queue (`shareQueuedAt`, `shareLastError`). */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `diagnosis_records` ADD COLUMN `shareQueuedAt` INTEGER")
                db.execSQL("ALTER TABLE `diagnosis_records` ADD COLUMN `shareLastError` TEXT")
            }
        }

        /**
         * v5: farms are kept on the phone with their GPS-walked boundary (`farms`), and scans record
         * whether they were taken away from every farm (`outsideFarm`).
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `farms` (`localId` TEXT NOT NULL, `ownerUid` TEXT, " +
                        "`cloudFarmId` TEXT, `name` TEXT NOT NULL, `barangay` TEXT NOT NULL, " +
                        "`municipality` TEXT NOT NULL, `province` TEXT NOT NULL, `latitude` REAL NOT NULL, " +
                        "`longitude` REAL NOT NULL, `boundaryJson` TEXT, `areaSqM` REAL, " +
                        "`recordedAt` INTEGER NOT NULL, `syncState` TEXT NOT NULL, `syncError` TEXT, " +
                        "PRIMARY KEY(`localId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_farms_ownerUid` ON `farms` (`ownerUid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_farms_cloudFarmId` ON `farms` (`cloudFarmId`)")
                db.execSQL("ALTER TABLE `diagnosis_records` ADD COLUMN `outsideFarm` INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DATABASE_NAME
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { instance = it }
            }
        }
    }
}
