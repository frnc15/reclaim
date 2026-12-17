package com.reclaim.core.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ManagedAppEntity::class,
        UsageBucketEntity::class,
        AllowanceGrantEntity::class,
        GraceUseEntity::class,
        ClockStateEntity::class,
        EnforcementSettingsEntity::class,
        ScheduledLockoutEntity::class,
        EnforcementEventEntity::class,
        ChallengeAttemptEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class ReclaimDatabase : RoomDatabase() {

    abstract fun appPolicyDao(): AppPolicyDao
    abstract fun usageDao(): UsageDao
    abstract fun grantDao(): GrantDao
    abstract fun graceDao(): GraceDao
    abstract fun clockDao(): ClockDao
    abstract fun settingsDao(): SettingsDao
    abstract fun eventDao(): EventDao
    abstract fun challengeDao(): ChallengeDao

    companion object {
        const val NAME = "reclaim.db"

        /**
         * Adds the challenge history. Purely additive: the ledger, the grants and the clock anchor all
         * survive untouched, which is the point — a schema change that reset today's allowances would
         * hand back every minute someone had earned.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `challenge_attempts` (" +
                        "`attemptId` TEXT NOT NULL, `challengeId` TEXT NOT NULL, `dayKey` TEXT NOT NULL, " +
                        "`category` TEXT NOT NULL, `difficulty` TEXT NOT NULL, `outcome` TEXT NOT NULL, " +
                        "`targetKey` TEXT NOT NULL, `requestedMinutes` INTEGER NOT NULL, " +
                        "`grantedMinutes` INTEGER NOT NULL, `startedAtWallMillis` INTEGER NOT NULL, " +
                        "`startedAtElapsedMillis` INTEGER NOT NULL, `finishedAtWallMillis` INTEGER NOT NULL, " +
                        "`finishedAtElapsedMillis` INTEGER NOT NULL, `detail` TEXT NOT NULL, " +
                        "PRIMARY KEY(`attemptId`))",
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_challenge_attempts_dayKey` ON `challenge_attempts` (`dayKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_challenge_attempts_challengeId` ON `challenge_attempts` (`challengeId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_challenge_attempts_outcome` ON `challenge_attempts` (`outcome`)")
            }
        }
    }
}
