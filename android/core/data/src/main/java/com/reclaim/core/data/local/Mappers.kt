package com.reclaim.core.data.local

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.AttemptOutcome
import com.reclaim.core.domain.model.ChallengeAttempt
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeDifficulty
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementEventType
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.InterventionMode
import com.reclaim.core.domain.model.MinuteOfDay
import com.reclaim.core.domain.model.ScheduledLockout
import com.reclaim.core.domain.model.UsageBucket
import com.reclaim.core.domain.engine.ClockState
import java.time.ZoneId

/**
 * Enum columns are stored by name and read back defensively: a row written by a newer build must
 * degrade to a safe default instead of crashing the enforcement loop, which is the one place a crash
 * would silently turn restrictions off.
 */
private inline fun <reified T : Enum<T>> String.toEnum(fallback: T): T =
    enumValues<T>().firstOrNull { it.name == this } ?: fallback

internal fun ManagedAppEntity.toDomain() = AppPolicy(
    packageName = packageName,
    label = label,
    category = category.toEnum(AppCategory.OTHER),
    isManaged = isManaged,
    isEssential = isEssential,
    baseMinutes = baseMinutes,
    maxEarnedMinutes = maxEarnedMinutes,
    graceMinutes = graceMinutes,
    graceUsesPerDay = graceUsesPerDay,
    cooldownMinutes = cooldownMinutes,
)

internal fun AppPolicy.toEntity(lastSeenAtWallMillis: Long, isInstalled: Boolean) = ManagedAppEntity(
    packageName = packageName,
    label = label,
    category = category.name,
    isManaged = isManaged,
    isEssential = isEssential,
    baseMinutes = baseMinutes,
    maxEarnedMinutes = maxEarnedMinutes,
    graceMinutes = graceMinutes,
    graceUsesPerDay = graceUsesPerDay,
    cooldownMinutes = cooldownMinutes,
    isInstalled = isInstalled,
    lastSeenAtWallMillis = lastSeenAtWallMillis,
)

internal fun UsageBucket.toEntity(now: TimeReading) = UsageBucketEntity(
    packageName = packageName,
    bucketStartWallMillis = bucketStartWallMillis,
    bucketEndWallMillis = bucketEndWallMillis,
    dayKey = dayKey.iso,
    foregroundMillis = foregroundMillis,
    launchCount = launchCount,
    updatedAtWallMillis = now.wallMillis,
)

internal fun UsageBucketEntity.toDomain() = UsageBucket(
    packageName = packageName,
    dayKey = DayKey(dayKey),
    bucketStartWallMillis = bucketStartWallMillis,
    bucketEndWallMillis = bucketEndWallMillis,
    foregroundMillis = foregroundMillis,
    launchCount = launchCount,
)

internal fun AllowanceGrant.toEntity() = AllowanceGrantEntity(
    id = id,
    dayKey = dayKey.iso,
    targetKey = targetKey,
    minutes = minutes,
    completionId = completionId,
    challengeCategory = challengeCategory.name,
    awardedAtWallMillis = awardedAtWallMillis,
    awardedAtElapsedMillis = awardedAtElapsedMillis,
)

internal fun AllowanceGrantEntity.toDomain() = AllowanceGrant(
    id = id,
    dayKey = DayKey(dayKey),
    targetKey = targetKey,
    minutes = minutes,
    completionId = completionId,
    challengeCategory = challengeCategory.toEnum(ChallengeCategory.PRODUCTIVITY),
    awardedAtWallMillis = awardedAtWallMillis,
    awardedAtElapsedMillis = awardedAtElapsedMillis,
)

internal fun GraceUse.toEntity() = GraceUseEntity(
    id = id,
    dayKey = dayKey.iso,
    packageName = packageName,
    minutes = minutes,
    usedAtWallMillis = usedAtWallMillis,
    usedAtElapsedMillis = usedAtElapsedMillis,
)

internal fun GraceUseEntity.toDomain() = GraceUse(
    id = id,
    dayKey = DayKey(dayKey),
    packageName = packageName,
    minutes = minutes,
    usedAtWallMillis = usedAtWallMillis,
    usedAtElapsedMillis = usedAtElapsedMillis,
)

internal fun ClockState.toEntity() = ClockStateEntity(
    activeDayKey = activeDayKey.iso,
    lastWallMillis = lastWallMillis,
    lastElapsedMillis = lastElapsedMillis,
    lastZoneId = lastZoneId,
    dayStartedAtElapsedMillis = dayStartedAtElapsedMillis,
    dayStartedAtWallMillis = dayStartedAtWallMillis,
    suspicionCount = suspicionCount,
)

internal fun ClockStateEntity.toDomain() = ClockState(
    activeDayKey = DayKey(activeDayKey),
    lastWallMillis = lastWallMillis,
    lastElapsedMillis = lastElapsedMillis,
    lastZoneId = lastZoneId,
    dayStartedAtElapsedMillis = dayStartedAtElapsedMillis,
    dayStartedAtWallMillis = dayStartedAtWallMillis,
    suspicionCount = suspicionCount,
)

internal fun EnforcementSettings.toEntity() = EnforcementSettingsEntity(
    dayStartHour = dayStartHour,
    maxEarnedMinutesPerDay = maxEarnedMinutesPerDay,
    entertainmentCapMinutesPerDay = entertainmentCapMinutesPerDay,
    minGrantMinutes = minGrantMinutes,
    poolCooldownMinutes = poolCooldownMinutes,
    lowWarningMinutes = lowWarningMinutes,
    interventionMode = intervention.name,
    clockToleranceMillis = clockToleranceMillis,
)

internal fun EnforcementSettingsEntity.toDomain(lockouts: List<ScheduledLockoutEntity>) =
    EnforcementSettings(
        dayStartHour = dayStartHour.coerceIn(0, 23),
        maxEarnedMinutesPerDay = maxEarnedMinutesPerDay.coerceAtLeast(0),
        entertainmentCapMinutesPerDay = entertainmentCapMinutesPerDay,
        minGrantMinutes = minGrantMinutes.coerceAtLeast(1),
        poolCooldownMinutes = poolCooldownMinutes.coerceAtLeast(0),
        lowWarningMinutes = lowWarningMinutes.coerceAtLeast(0),
        intervention = interventionMode.toEnum(InterventionMode.BLOCK),
        lockouts = lockouts.toDomain(),
        clockToleranceMillis = clockToleranceMillis.coerceAtLeast(0),
    )

internal fun ScheduledLockout.toEntity() = ScheduledLockoutEntity(
    startMinute = start.minute,
    endMinute = end.minute,
    daysOfWeek = daysOfWeek.sorted().joinToString(",") { it.toString() },
    label = label,
)

private fun ScheduledLockoutEntity.toDomain(): ScheduledLockout? {
    val days = daysOfWeek.split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }
    if (days.isEmpty()) return null
    return ScheduledLockout(
        start = MinuteOfDay(startMinute.coerceIn(0, 1439)),
        end = MinuteOfDay(endMinute.coerceIn(0, 1439)),
        daysOfWeek = days.toSet(),
        label = label,
    )
}

/** A row whose window or days cannot be parsed is dropped rather than guessed at. */
internal fun List<ScheduledLockoutEntity>.toDomain(): List<ScheduledLockout> =
    mapNotNull { it.toDomain() }

internal fun EnforcementEvent.toEntity() = EnforcementEventEntity(
    type = type.name,
    packageName = packageName,
    detail = detail,
    wallMillis = at.wallMillis,
    elapsedRealtimeMillis = at.elapsedRealtimeMillis,
    dayKey = dayKey.iso,
)

internal fun EnforcementEventEntity.toDomain() = EnforcementEvent(
    type = type.toEnum(EnforcementEventType.UNKNOWN),
    at = TimeReading(wallMillis, elapsedRealtimeMillis, ZoneId.systemDefault().id),
    dayKey = DayKey(dayKey),
    packageName = packageName,
    detail = detail,
)

internal fun List<EnforcementEventEntity>.toDomainEvents(): List<EnforcementEvent> = map { it.toDomain() }

internal fun ChallengeAttempt.toEntity() = ChallengeAttemptEntity(
    attemptId = attemptId,
    challengeId = challengeId,
    dayKey = dayKey.iso,
    category = category.name,
    difficulty = difficulty.name,
    outcome = outcome.name,
    targetKey = targetKey,
    requestedMinutes = requestedMinutes,
    grantedMinutes = grantedMinutes,
    startedAtWallMillis = startedAtWallMillis,
    startedAtElapsedMillis = startedAtElapsedMillis,
    finishedAtWallMillis = finishedAtWallMillis,
    finishedAtElapsedMillis = finishedAtElapsedMillis,
    detail = detail,
)

internal fun ChallengeAttemptEntity.toDomain() = ChallengeAttempt(
    attemptId = attemptId,
    challengeId = challengeId,
    dayKey = DayKey(dayKey),
    category = category.toEnum(ChallengeCategory.PRODUCTIVITY),
    difficulty = difficulty.toEnum(ChallengeDifficulty.BEGINNER),
    // An unknown outcome reads as abandoned: it cannot be counted as earned time, and it stays visible.
    outcome = outcome.toEnum(AttemptOutcome.ABANDONED),
    targetKey = targetKey,
    requestedMinutes = requestedMinutes,
    grantedMinutes = grantedMinutes,
    startedAtWallMillis = startedAtWallMillis,
    startedAtElapsedMillis = startedAtElapsedMillis,
    finishedAtWallMillis = finishedAtWallMillis,
    finishedAtElapsedMillis = finishedAtElapsedMillis,
    detail = detail,
)
