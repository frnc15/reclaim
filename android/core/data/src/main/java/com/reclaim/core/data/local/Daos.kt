package com.reclaim.core.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface AppPolicyDao {

    @Upsert
    suspend fun upsertAll(apps: List<ManagedAppEntity>)

    @Upsert
    suspend fun upsert(app: ManagedAppEntity)

    @Query("SELECT * FROM managed_apps")
    suspend fun all(): List<ManagedAppEntity>

    @Query(
        """
        SELECT * FROM managed_apps
        WHERE isInstalled = 1 AND (isManaged = 1 OR isEssential = 1)
        ORDER BY label COLLATE NOCASE
        """
    )
    suspend fun enforced(): List<ManagedAppEntity>

    @Query("SELECT * FROM managed_apps WHERE packageName = :packageName LIMIT 1")
    suspend fun byPackage(packageName: String): ManagedAppEntity?

    @Query("SELECT * FROM managed_apps WHERE isInstalled = 1 ORDER BY label COLLATE NOCASE")
    fun observeAll(): Flow<List<ManagedAppEntity>>

    @Query("SELECT * FROM managed_apps WHERE packageName = :packageName")
    fun observePackage(packageName: String): Flow<ManagedAppEntity?>

    @Query("UPDATE managed_apps SET isManaged = :isManaged WHERE packageName = :packageName")
    suspend fun setManaged(packageName: String, isManaged: Boolean)

    @Query("UPDATE managed_apps SET isEssential = :isEssential WHERE packageName = :packageName")
    suspend fun setEssential(packageName: String, isEssential: Boolean)

    @Query("UPDATE managed_apps SET category = :category WHERE packageName = :packageName")
    suspend fun setCategory(packageName: String, category: String)

    @Query(
        """
        UPDATE managed_apps
        SET baseMinutes = :baseMinutes, maxEarnedMinutes = :maxEarnedMinutes,
            graceMinutes = :graceMinutes, graceUsesPerDay = :graceUsesPerDay,
            cooldownMinutes = :cooldownMinutes
        WHERE packageName = :packageName
        """
    )
    suspend fun updateAllowance(
        packageName: String,
        baseMinutes: Int,
        maxEarnedMinutes: Int,
        graceMinutes: Int,
        graceUsesPerDay: Int,
        cooldownMinutes: Int,
    )

    /**
     * Uninstalls leave the row and its history behind, but the app stops being a candidate for
     * enforcement until the launcher sees it again. Callers compute the diff in Kotlin rather than
     * in SQL: a `NOT IN (...)` over a full app list is both slower and prone to parameter limits.
     */
    @Query("UPDATE managed_apps SET isInstalled = :isInstalled WHERE packageName = :packageName")
    suspend fun setInstalled(packageName: String, isInstalled: Boolean)

    /** Refreshes launcher metadata without touching anything the user configured. */
    @Query("UPDATE managed_apps SET label = :label, isInstalled = 1, lastSeenAtWallMillis = :seenAtWallMillis WHERE packageName = :packageName")
    suspend fun touch(packageName: String, label: String, seenAtWallMillis: Long)

    @Query("SELECT label FROM managed_apps WHERE packageName = :packageName")
    suspend fun labelOf(packageName: String): String?
}

@Dao
interface UsageDao {

    /** Keyed by (package, bucket start): a retried collector overwrites rather than double-counts. */
    @Upsert
    suspend fun upsertAll(buckets: List<UsageBucketEntity>)

    @Query("SELECT * FROM usage_buckets WHERE dayKey = :dayKey")
    suspend fun forDay(dayKey: String): List<UsageBucketEntity>

    @Query("SELECT * FROM usage_buckets WHERE dayKey IN (:dayKeys)")
    suspend fun forDays(dayKeys: List<String>): List<UsageBucketEntity>

    @Query("SELECT MAX(bucketEndWallMillis) FROM usage_buckets")
    suspend fun lastCollectedAt(): Long?

    @Query(
        """
        SELECT packageName, SUM(foregroundMillis) AS foregroundMillis, SUM(launchCount) AS launchCount
        FROM usage_buckets WHERE dayKey = :dayKey GROUP BY packageName
        """
    )
    fun observeDayTotals(dayKey: String): Flow<List<PackageUsageTotal>>

    @Query("DELETE FROM usage_buckets WHERE dayKey < :oldestDayKey")
    suspend fun deleteOlderThan(oldestDayKey: String)

    @Query("DELETE FROM usage_buckets WHERE packageName = :packageName")
    suspend fun deleteForPackage(packageName: String)
}

data class PackageUsageTotal(
    val packageName: String,
    val foregroundMillis: Long,
    val launchCount: Int,
)

@Dao
interface GrantDao {

    /**
     * INSERT IGNORE against the unique completionId index: two redeem taps for the same challenge
     * cannot both pay out, even from two processes. A return value of -1 means already claimed.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(grant: AllowanceGrantEntity): Long

    @Query("SELECT * FROM allowance_grants WHERE dayKey = :dayKey")
    suspend fun forDay(dayKey: String): List<AllowanceGrantEntity>

    @Query("SELECT * FROM allowance_grants WHERE dayKey = :dayKey")
    fun observeForDay(dayKey: String): Flow<List<AllowanceGrantEntity>>

    @Query("SELECT * FROM allowance_grants ORDER BY awardedAtWallMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<AllowanceGrantEntity>>

    @Query("SELECT * FROM allowance_grants WHERE completionId = :completionId LIMIT 1")
    suspend fun byCompletion(completionId: String): AllowanceGrantEntity?

    @Query("DELETE FROM allowance_grants WHERE dayKey < :oldestDayKey")
    suspend fun deleteOlderThan(oldestDayKey: String)
}

@Dao
interface GraceDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(use: GraceUseEntity): Long

    @Query("SELECT * FROM grace_uses WHERE dayKey = :dayKey")
    suspend fun forDay(dayKey: String): List<GraceUseEntity>

    @Query("SELECT * FROM grace_uses WHERE dayKey = :dayKey")
    fun observeForDay(dayKey: String): Flow<List<GraceUseEntity>>

    @Query("DELETE FROM grace_uses WHERE dayKey < :oldestDayKey")
    suspend fun deleteOlderThan(oldestDayKey: String)
}

@Dao
interface ClockDao {

    @Query("SELECT * FROM clock_state LIMIT 1")
    suspend fun get(): ClockStateEntity?

    @Upsert
    suspend fun save(state: ClockStateEntity)
}

@Dao
interface SettingsDao {

    @Query("SELECT * FROM enforcement_settings LIMIT 1")
    suspend fun get(): EnforcementSettingsEntity?

    @Upsert
    suspend fun save(settings: EnforcementSettingsEntity)

    @Query("SELECT * FROM scheduled_lockouts WHERE isEnabled = 1")
    suspend fun activeLockouts(): List<ScheduledLockoutEntity>

    @Insert
    suspend fun insertLockout(lockout: ScheduledLockoutEntity): Long

    @Query("DELETE FROM scheduled_lockouts")
    suspend fun clearLockouts()

    @Query("DELETE FROM scheduled_lockouts WHERE id = :id")
    suspend fun deleteLockout(id: Long)
}

@Dao
interface EventDao {

    @Insert
    suspend fun insert(event: EnforcementEventEntity)

    @Query("SELECT * FROM enforcement_events ORDER BY wallMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<EnforcementEventEntity>>

    @Query("SELECT COUNT(*) FROM enforcement_events WHERE type = :type AND dayKey = :dayKey")
    suspend fun countByTypeOnDay(type: String, dayKey: String): Int

    @Query("DELETE FROM enforcement_events WHERE dayKey < :oldestDayKey")
    suspend fun deleteOlderThan(oldestDayKey: String)
}

@Dao
interface ChallengeDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(attempt: ChallengeAttemptEntity): Long

    @Query("SELECT * FROM challenge_attempts WHERE dayKey = :dayKey")
    suspend fun forDay(dayKey: String): List<ChallengeAttemptEntity>

    /**
     * Challenges already got right today.
     *
     * Grading, not payout, is the filter: work the caps refused was still done, and re-offering it would
     * ask the user to solve the same question twice for nothing.
     */
    @Query("SELECT challengeId FROM challenge_attempts WHERE dayKey = :dayKey AND outcome = :outcome")
    suspend fun challengeIdsWithOutcome(dayKey: String, outcome: String): List<String>

    @Query("SELECT * FROM challenge_attempts ORDER BY finishedAtWallMillis DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ChallengeAttemptEntity>>

    @Query("DELETE FROM challenge_attempts WHERE dayKey < :oldestDayKey")
    suspend fun deleteOlderThan(oldestDayKey: String)
}
