package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AccessState
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.ChallengeCompletion
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.DayStatus
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.ExhaustionReason
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.MinuteOfDay
import com.reclaim.core.domain.model.ScheduledLockout
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** Outcome of trying to buy minutes with a finished challenge. */
sealed interface GrantDecision {
    data class Approved(
        val grantMinutes: Int,
        val targetKey: String,
        val trimmedFromRequested: Boolean,
        val perAppRemainingHeadroom: Int,
        val globalRemainingHeadroom: Int,
    ) : GrantDecision

    data class Rejected(
        val limit: EarnLimit,
        val reason: GrantRejection,
        val availableInElapsedMillis: Long? = null,
    ) : GrantDecision
}

enum class GrantRejection {
    DUPLICATE_CLAIM,
    COOLDOWN_ACTIVE,
    PER_APP_CAP_REACHED,
    GLOBAL_DAILY_CAP_REACHED,
    REWARD_BELOW_MINIMUM,
    LOCKED_OUT_WINDOW,
    NOT_MANAGED,
    ESSENTIAL_APP,
    CLOCK_SUSPECT,
    TARGET_HAS_NO_MANAGED_APPS,
}

sealed interface GraceDecision {
    data class Approved(val minutes: Int, val usesRemaining: Int) : GraceDecision
    data class Rejected(val reason: GrantRejection) : GraceDecision
}

/**
 * The single place that turns raw usage, grants and policy into an answer to "may this app run, and
 * can it earn more?".
 *
 * Stateless by design: callers hand it a [DayLedger] read from Room and get derived facts back, so
 * the screen never stores a number it could have computed.
 */
class AllowanceLedger {

    fun dayStatus(
        policies: Collection<AppPolicy>,
        settings: EnforcementSettings,
        day: DayLedger,
        now: TimeReading,
        clockSuspect: Boolean = false,
    ): DayStatus {
        val lockoutLabel = activeLockoutLabel(settings.lockouts, now)
        val entertainmentCap = settings.entertainmentCapMinutesPerDay

        val partials = policies.map { policy ->
            val consumed = day.consumedMinutes(policy.packageName)
            val earned = day.grantedMinutesFor(GrantTarget.App(policy.packageName).key)
            val grace = day.graceUsedMinutes(policy.packageName)
            val own = policy.baseMinutes + earned + grace
            val exceededAt = day.exceededOwnEntitlementAt(policy.packageName, own)
            Partial(policy, consumed, earned, grace, own, exceededAt)
        }

        val poolMinutes = day.grantedMinutesFor(GrantTarget.POOL_KEY)
        val excesses = partials
            .filter { it.policy.isManaged && !it.policy.isEssential }
            .mapNotNull { PoolAllocator.excessFor(it.policy, it.consumed, it.own, it.exceededAt) }
        val poolDraws = PoolAllocator.allocate(poolMinutes, excesses)
        val poolDrawnTotal = poolDraws.values.sum()
        val poolRemaining = (poolMinutes - poolDrawnTotal).coerceAtLeast(0)

        val statuses = partials.associate { part ->
            val drawn = poolDraws[part.policy.packageName] ?: 0
            val entitlement = part.own + drawn
            val slack = entitlement - part.consumed
            // Only an app that has run out of its own minutes can reach into the shared bank.
            val shared = if (slack <= 0) poolRemaining else 0
            val reachable = slack.coerceAtLeast(0) + shared
            val overEntertainmentCap = entertainmentCap != null &&
                part.policy.isEntertainmentPoolMember() &&
                entertainmentConsumedMinutes(partials) >= entertainmentCap

            val state = when {
                !part.policy.isManaged -> AccessState.UNMANAGED
                part.policy.isEssential -> AccessState.ESSENTIAL
                lockoutLabel != null -> AccessState.LOCKED_OUT
                overEntertainmentCap -> AccessState.EXHAUSTED
                reachable <= 0 -> AccessState.EXHAUSTED
                else -> AccessState.AVAILABLE
            }

            val cooldown = cooldownMillisFor(part.policy, settings)
            val lastGrant = day.lastGrantAt(GrantTarget.App(part.policy.packageName).key)
            val nextGrantAt = lastGrant?.let { it.awardedAtElapsedMillis + cooldown }
            val inCooldown = nextGrantAt != null && now.elapsedRealtimeMillis < nextGrantAt
            val perAppCapReached = part.earned >= part.policy.maxEarnedMinutes
            val globalCapReached = day.totalGrantedMinutes() >= settings.maxEarnedMinutesPerDay

            val blockedBy = when {
                !part.policy.isManaged -> EarnLimit.NOT_MANAGED
                part.policy.isEssential -> EarnLimit.ESSENTIAL
                clockSuspect -> EarnLimit.CLOCK_SUSPECT
                lockoutLabel != null -> EarnLimit.LOCKED_OUT
                inCooldown -> EarnLimit.COOLDOWN
                perAppCapReached -> EarnLimit.PER_APP_CAP
                globalCapReached -> EarnLimit.GLOBAL_DAILY_CAP
                else -> EarnLimit.NONE
            }

            part.policy.packageName to AppAllowanceStatus(
                packageName = part.policy.packageName,
                dayKey = day.dayKey,
                state = state,
                baseMinutes = part.policy.baseMinutes,
                earnedMinutes = part.earned,
                graceMinutesUsed = part.grace,
                poolMinutesAllocated = drawn,
                entitlementMinutes = entitlement,
                consumedMinutes = part.consumed,
                remainingMinutes = reachable,
                sharedMinutesAvailable = shared,
                overrunMinutes = if (slack < 0) (-slack - poolRemaining).coerceAtLeast(0) else 0,
                isRunningLow = state == AccessState.AVAILABLE && reachable <= settings.lowWarningMinutes,
                graceUsesRemaining = (part.policy.graceUsesPerDay - day.graceUses(part.policy.packageName))
                    .coerceAtLeast(0),
                canEarnMore = blockedBy == EarnLimit.NONE,
                earnBlockedBy = blockedBy,
                nextGrantAvailableAtElapsedMillis = if (inCooldown) nextGrantAt else null,
                exhaustionReason = when {
                    state != AccessState.EXHAUSTED -> null
                    overEntertainmentCap -> ExhaustionReason.ENTERTAINMENT_CAP
                    else -> ExhaustionReason.ALLOWANCE_SPENT
                },
            )
        }

        val managedConsumed = partials.filter { it.policy.isManaged }.sumOf { it.consumed }
        val entertainmentConsumed = entertainmentConsumedMinutes(partials)

        return DayStatus(
            dayKey = day.dayKey,
            apps = statuses,
            poolMinutesGranted = poolMinutes,
            poolMinutesDrawn = poolDrawnTotal,
            poolMinutesRemaining = poolRemaining,
            totalConsumedMinutes = managedConsumed,
            totalEarnedMinutes = day.totalGrantedMinutes(),
            activeLockoutLabel = lockoutLabel,
            entertainmentPoolConsumedMinutes = entertainmentConsumed,
            entertainmentCapRemainingMinutes = entertainmentCap?.let { (it - entertainmentConsumed).coerceAtLeast(0) },
        )
    }

    /**
     * Turns a finished challenge into minutes, or says why it cannot.
     *
     * Caps are applied in layers: the app's own ceiling, then the global daily ceiling. A reward that
     * would land below [EnforcementSettings.minGrantMinutes] after trimming is refused outright —
     * half-paying for a full challenge reads as a bug to the user.
     */
    fun redeem(
        completion: ChallengeCompletion,
        policies: Collection<AppPolicy>,
        settings: EnforcementSettings,
        day: DayLedger,
        now: TimeReading,
        clockSuspect: Boolean = false,
    ): GrantDecision {
        val policy = when (val target = completion.target) {
            is GrantTarget.App -> policies.firstOrNull { it.packageName == target.packageName }
                ?: return reject(EarnLimit.NOT_MANAGED, GrantRejection.NOT_MANAGED)

            GrantTarget.EntertainmentPool -> {
                if (policies.none { it.isManaged && !it.isEssential }) {
                    return reject(EarnLimit.NOT_MANAGED, GrantRejection.TARGET_HAS_NO_MANAGED_APPS)
                }
                null
            }
        }

        if (clockSuspect) {
            return reject(EarnLimit.CLOCK_SUSPECT, GrantRejection.CLOCK_SUSPECT)
        }
        if (policy != null && !policy.isManaged) {
            return reject(EarnLimit.NOT_MANAGED, GrantRejection.NOT_MANAGED)
        }
        if (policy?.isEssential == true) {
            return reject(EarnLimit.ESSENTIAL, GrantRejection.ESSENTIAL_APP)
        }
        if (activeLockoutLabel(settings.lockouts, now) != null) {
            return reject(EarnLimit.LOCKED_OUT, GrantRejection.LOCKED_OUT_WINDOW)
        }
        if (day.claimedCompletionIds.contains(completion.completionId)) {
            return reject(EarnLimit.NONE, GrantRejection.DUPLICATE_CLAIM)
        }

        val targetKey = completion.target.key
        val cooldown = if (policy != null) cooldownMillisFor(policy, settings) else TimeUnit.MINUTES.toMillis(settings.poolCooldownMinutes.toLong())
        day.lastGrantAt(targetKey)?.let { last ->
            val dueAt = last.awardedAtElapsedMillis + cooldown
            if (now.elapsedRealtimeMillis < dueAt) {
                return GrantDecision.Rejected(
                    limit = EarnLimit.COOLDOWN,
                    reason = GrantRejection.COOLDOWN_ACTIVE,
                    availableInElapsedMillis = dueAt,
                )
            }
        }

        val perAppEarned = if (policy != null) day.grantedMinutesFor(targetKey) else 0
        val perAppHeadroom = (policy?.maxEarnedMinutes ?: Int.MAX_VALUE) - perAppEarned
        val globalHeadroom = settings.maxEarnedMinutesPerDay - day.totalGrantedMinutes()
        val awarded = minOf(completion.rewardMinutes, perAppHeadroom, globalHeadroom)

        if (awarded < settings.minGrantMinutes) {
            val limit = when {
                perAppHeadroom < settings.minGrantMinutes -> EarnLimit.PER_APP_CAP to GrantRejection.PER_APP_CAP_REACHED
                globalHeadroom < settings.minGrantMinutes -> EarnLimit.GLOBAL_DAILY_CAP to GrantRejection.GLOBAL_DAILY_CAP_REACHED
                else -> EarnLimit.NONE to GrantRejection.REWARD_BELOW_MINIMUM
            }
            return reject(limit.first, limit.second)
        }

        return GrantDecision.Approved(
            grantMinutes = awarded,
            targetKey = targetKey,
            trimmedFromRequested = awarded < completion.rewardMinutes,
            perAppRemainingHeadroom = (perAppHeadroom - awarded).coerceAtLeast(0),
            globalRemainingHeadroom = (globalHeadroom - awarded).coerceAtLeast(0),
        )
    }

    fun buildGrant(
        completion: ChallengeCompletion,
        decision: GrantDecision.Approved,
        day: DayLedger,
        awardedAt: TimeReading,
    ): AllowanceGrant = AllowanceGrant(
        id = "grant:${completion.completionId}",
        dayKey = day.dayKey,
        targetKey = decision.targetKey,
        minutes = decision.grantMinutes,
        completionId = completion.completionId,
        challengeCategory = completion.category,
        awardedAtWallMillis = awardedAt.wallMillis,
        awardedAtElapsedMillis = awardedAt.elapsedRealtimeMillis,
    )

    /** The "just this once" escape hatch. Rate-limited and recorded, never silent. */
    fun requestGrace(
        policy: AppPolicy,
        settings: EnforcementSettings,
        day: DayLedger,
        now: TimeReading,
        clockSuspect: Boolean = false,
    ): GraceDecision {
        if (clockSuspect) return GraceDecision.Rejected(GrantRejection.CLOCK_SUSPECT)
        if (!policy.isManaged) return GraceDecision.Rejected(GrantRejection.NOT_MANAGED)
        if (policy.isEssential) return GraceDecision.Rejected(GrantRejection.ESSENTIAL_APP)
        if (activeLockoutLabel(settings.lockouts, now) != null) {
            return GraceDecision.Rejected(GrantRejection.LOCKED_OUT_WINDOW)
        }
        if (policy.graceMinutes <= 0) return GraceDecision.Rejected(GrantRejection.REWARD_BELOW_MINIMUM)
        val used = day.graceUses(policy.packageName)
        val remaining = policy.graceUsesPerDay - used
        if (remaining <= 0) return GraceDecision.Rejected(GrantRejection.GLOBAL_DAILY_CAP_REACHED)
        return GraceDecision.Approved(minutes = policy.graceMinutes, usesRemaining = remaining - 1)
    }

    fun buildGraceUse(
        policy: AppPolicy,
        decision: GraceDecision.Approved,
        day: DayLedger,
        usedAt: TimeReading,
    ): GraceUse = GraceUse(
        id = "grace:${day.dayKey.iso}:${policy.packageName}:${day.graceUses(policy.packageName) + 1}",
        dayKey = day.dayKey,
        packageName = policy.packageName,
        minutes = decision.minutes,
        usedAtWallMillis = usedAt.wallMillis,
        usedAtElapsedMillis = usedAt.elapsedRealtimeMillis,
    )

    private fun reject(limit: EarnLimit, reason: GrantRejection) =
        GrantDecision.Rejected(limit = limit, reason = reason)

    private fun cooldownMillisFor(policy: AppPolicy, settings: EnforcementSettings): Long =
        TimeUnit.MINUTES.toMillis(policy.cooldownMinutes.coerceAtLeast(settings.poolCooldownMinutes).toLong())

    private fun activeLockoutLabel(lockouts: List<ScheduledLockout>, now: TimeReading): String? {
        if (lockouts.isEmpty()) return null
        val local = Instant.ofEpochMilli(now.wallMillis).atZone(ZoneId.of(now.zoneId))
        val minuteOfDay = MinuteOfDay(local.hour * 60 + local.minute)
        return lockouts.firstOrNull { it.isActiveAt(minuteOfDay, local.dayOfWeek.value) }?.label
    }

    private fun entertainmentConsumedMinutes(partials: List<Partial>): Int =
        partials.filter { it.policy.isEntertainmentPoolMember() }.sumOf { it.consumed }

    private data class Partial(
        val policy: AppPolicy,
        val consumed: Int,
        val earned: Int,
        val grace: Int,
        val own: Int,
        val exceededAt: Long?,
    )
}

/** Entertainment and social apps share one aggregate budget; productive and educational do not. */
private fun AppPolicy.isEntertainmentPoolMember(): Boolean =
    isManaged && category.countsAsEntertainment
