package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeCompletion
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.ScheduledLockout
import com.reclaim.core.domain.model.UsageBucket
import java.util.concurrent.TimeUnit

val TEST_DAY = DayKey("2026-12-16")

fun reading(
    wallSeconds: Long = TimeUnit.DAYS.toSeconds(20000),
    elapsedSeconds: Long = TimeUnit.HOURS.toSeconds(10),
    zone: String = "UTC",
): TimeReading = TimeReading(
    wallMillis = TimeUnit.SECONDS.toMillis(wallSeconds),
    elapsedRealtimeMillis = TimeUnit.SECONDS.toMillis(elapsedSeconds),
    zoneId = zone,
)

fun appPolicy(
    pkg: String = "com.example.social",
    baseMinutes: Int = 45,
    maxEarnedMinutes: Int = 45,
    graceMinutes: Int = 3,
    graceUsesPerDay: Int = 2,
    cooldownMinutes: Int = 10,
    category: AppCategory = AppCategory.ENTERTAINMENT,
    isManaged: Boolean = true,
    isEssential: Boolean = false,
) = AppPolicy(
    packageName = pkg,
    label = pkg,
    category = category,
    isManaged = isManaged,
    isEssential = isEssential,
    baseMinutes = baseMinutes,
    maxEarnedMinutes = maxEarnedMinutes,
    graceMinutes = graceMinutes,
    graceUsesPerDay = graceUsesPerDay,
    cooldownMinutes = cooldownMinutes,
)

fun minutesUsed(pkg: String, minutes: Int, startAtMinute: Long = 0) = UsageBucket(
    packageName = pkg,
    dayKey = TEST_DAY,
    bucketStartWallMillis = TimeUnit.MINUTES.toMillis(startAtMinute),
    bucketEndWallMillis = TimeUnit.MINUTES.toMillis(startAtMinute + minutes),
    foregroundMillis = TimeUnit.MINUTES.toMillis(minutes.toLong()),
    launchCount = 1,
)

fun grantOf(
    targetKey: String,
    minutes: Int,
    completionId: String,
    awardedAtElapsedMillis: Long = 0,
    category: ChallengeCategory = ChallengeCategory.KNOWLEDGE,
) = AllowanceGrant(
    id = "grant:$completionId",
    dayKey = TEST_DAY,
    targetKey = targetKey,
    minutes = minutes,
    completionId = completionId,
    challengeCategory = category,
    awardedAtWallMillis = 0,
    awardedAtElapsedMillis = awardedAtElapsedMillis,
)

fun graceOf(pkg: String, minutes: Int, id: String) = GraceUse(
    id = id,
    dayKey = TEST_DAY,
    packageName = pkg,
    minutes = minutes,
    usedAtWallMillis = 0,
    usedAtElapsedMillis = 0,
)

fun ledgerOf(
    buckets: List<UsageBucket> = emptyList(),
    grants: List<AllowanceGrant> = emptyList(),
    graceUses: List<GraceUse> = emptyList(),
) = DayLedger(TEST_DAY, buckets, grants, graceUses)

fun completionOf(
    completionId: String,
    minutes: Int,
    target: GrantTarget = GrantTarget.App("com.example.social"),
    category: ChallengeCategory = ChallengeCategory.PROGRAMMING,
) = ChallengeCompletion(
    completionId = completionId,
    challengeId = "challenge-$completionId",
    category = category,
    rewardMinutes = minutes,
    target = target,
    completedAtWallMillis = 0,
    completedAtElapsedMillis = 0,
)

fun settingsOf(
    maxEarnedMinutesPerDay: Int = 60,
    entertainmentCapMinutesPerDay: Int? = null,
    minGrantMinutes: Int = 5,
    lockouts: List<ScheduledLockout> = emptyList(),
) = EnforcementSettings(
    dayStartHour = 4,
    maxEarnedMinutesPerDay = maxEarnedMinutesPerDay,
    entertainmentCapMinutesPerDay = entertainmentCapMinutesPerDay,
    minGrantMinutes = minGrantMinutes,
    lockouts = lockouts,
)
