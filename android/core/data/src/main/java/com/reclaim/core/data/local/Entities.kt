package com.reclaim.core.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "managed_apps",
    indices = [Index("isManaged")],
)
data class ManagedAppEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val category: String,
    val isManaged: Boolean,
    val isEssential: Boolean,
    val baseMinutes: Int,
    val maxEarnedMinutes: Int,
    val graceMinutes: Int,
    val graceUsesPerDay: Int,
    val cooldownMinutes: Int,
    /** The launcher says this app is installed. A stale row must never restrict a missing app. */
    val isInstalled: Boolean = true,
    val lastSeenAtWallMillis: Long = 0,
)

/**
 * The usage ledger. The primary key is (package, bucket start) so a retried collector run replaces
 * the same window instead of adding a second helping of screen time.
 */
@Entity(
    tableName = "usage_buckets",
    primaryKeys = ["packageName", "bucketStartWallMillis"],
    indices = [Index("dayKey")],
)
data class UsageBucketEntity(
    val packageName: String,
    val bucketStartWallMillis: Long,
    val bucketEndWallMillis: Long,
    val dayKey: String,
    val foregroundMillis: Long,
    val launchCount: Int,
    @ColumnInfo(defaultValue = "0") val updatedAtWallMillis: Long = 0,
)

@Entity(
    tableName = "allowance_grants",
    primaryKeys = ["id"],
    indices = [
        Index(value = ["completionId"], unique = true),
        Index("dayKey"),
    ],
)
data class AllowanceGrantEntity(
    val id: String,
    val dayKey: String,
    val targetKey: String,
    val minutes: Int,
    val completionId: String,
    val challengeCategory: String,
    val awardedAtWallMillis: Long,
    val awardedAtElapsedMillis: Long,
)

@Entity(
    tableName = "grace_uses",
    primaryKeys = ["id"],
    indices = [Index("dayKey"), Index("packageName")],
)
data class GraceUseEntity(
    val id: String,
    val dayKey: String,
    val packageName: String,
    val minutes: Int,
    val usedAtWallMillis: Long,
    val usedAtElapsedMillis: Long,
)

/** Singleton row: the pinned enforcement day plus the monotonic anchor that justifies it. */
@Entity(tableName = "clock_state")
data class ClockStateEntity(
    @PrimaryKey val id: Int = SINGLETON,
    val activeDayKey: String,
    val lastWallMillis: Long,
    val lastElapsedMillis: Long,
    val lastZoneId: String,
    val dayStartedAtElapsedMillis: Long,
    val dayStartedAtWallMillis: Long,
    val suspicionCount: Int,
)

@Entity(tableName = "enforcement_settings")
data class EnforcementSettingsEntity(
    @PrimaryKey val id: Int = SINGLETON,
    val dayStartHour: Int,
    val maxEarnedMinutesPerDay: Int,
    val entertainmentCapMinutesPerDay: Int?,
    val minGrantMinutes: Int,
    val poolCooldownMinutes: Int,
    val lowWarningMinutes: Int,
    val interventionMode: String,
    val clockToleranceMillis: Long,
)

/**
 * Stored as minutes-past-midnight plus a CSV of ISO day-of-week values, which keeps the row
 * readable in a database browser and lets [com.reclaim.core.domain.model.ScheduledLockout] stay
 * the single place that reasons about wrap-past-midnight windows.
 */
@Entity(tableName = "scheduled_lockouts")
data class ScheduledLockoutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startMinute: Int,
    val endMinute: Int,
    val daysOfWeek: String,
    val label: String,
    val isEnabled: Boolean = true,
)

/** Append-only history: reward transactions, intervention displays, clock tampering. */
@Entity(
    tableName = "enforcement_events",
    indices = [Index("packageName"), Index("wallMillis")],
)
data class EnforcementEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,
    val packageName: String?,
    val detail: String?,
    val wallMillis: Long,
    val elapsedRealtimeMillis: Long,
    val dayKey: String,
)

/**
 * Every go at a challenge, paid or not.
 *
 * Only a description of the answer is stored — word counts, durations, which option was tapped — never the
 * text someone wrote. The reward path needs the attempt id to be unique so a double submit cannot claim
 * twice, and the reports need the failures to be visible.
 */
@Entity(
    tableName = "challenge_attempts",
    indices = [Index("dayKey"), Index("challengeId"), Index("outcome")],
)
data class ChallengeAttemptEntity(
    @PrimaryKey val attemptId: String,
    val challengeId: String,
    val dayKey: String,
    val category: String,
    val difficulty: String,
    val outcome: String,
    val targetKey: String,
    val requestedMinutes: Int,
    val grantedMinutes: Int,
    val startedAtWallMillis: Long,
    val startedAtElapsedMillis: Long,
    val finishedAtWallMillis: Long,
    val finishedAtElapsedMillis: Long,
    val detail: String,
)

const val SINGLETON = 1
