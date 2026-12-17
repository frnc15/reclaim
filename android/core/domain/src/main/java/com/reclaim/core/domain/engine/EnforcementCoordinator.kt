package com.reclaim.core.domain.engine

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.ChallengeCompletion
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.DayStatus
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementEventType
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.repository.EnforcementStore

/**
 * The one path from "what the clock and the database say" to "what the user may do".
 *
 * Everything the screens and the enforcement loop know about today comes from here, which keeps the
 * rules in one file and the storage behind a port. There is deliberately no in-memory cache of
 * remaining minutes: a cached number is a number that can disagree with the ledger after a crash, and
 * disagreement in this product means either an unfair block or a free pass.
 */
class EnforcementCoordinator(
    private val store: EnforcementStore,
    private val clock: ReclaimClock,
    private val ledger: AllowanceLedger = AllowanceLedger(),
    private val evaluator: EnforcementEvaluator = EnforcementEvaluator(),
    private val guard: DayAdvanceGuard = DayAdvanceGuard(),
) {

    /**
     * Re-anchors the enforcement day, records any clock anomaly, and returns today's derived status.
     *
     * Safe to call as often as needed — it is a read of indexed rows plus at most one singleton write.
     */
    suspend fun snapshot(): EnforcementSnapshot {
        val settings = store.settings()
        val reading = clock.now()
        val dayGuard = guard.forDayStart(settings.dayStartHour, settings.clockToleranceMillis)
        val stored = store.clockState()
        val resolution = if (stored == null) {
            val initial = dayGuard.initialize(reading)
            store.saveClockState(initial)
            ClockResolution(initial, listOf(ClockEvent.None))
        } else {
            dayGuard.resolve(stored, reading).also {
                if (it.state != stored) store.saveClockState(it.state)
            }
        }

        resolution.events.forEach { event ->
            val mapped = event.asLoggable() ?: return@forEach
            store.logEvent(
                EnforcementEvent(
                    type = mapped,
                    at = reading,
                    dayKey = resolution.activeDayKey,
                    detail = event.detail(),
                )
            )
        }

        val day = store.dayLedger(resolution.activeDayKey)
        val policies = store.policies()
        val suspect = resolution.state.isSuspect
        val status = ledger.dayStatus(policies, settings, day, reading, suspect)
        return EnforcementSnapshot(reading, resolution.activeDayKey, day, policies, settings, status, resolution.events, suspect)
    }

    /** The answer the enforcement loop acts on for a package that just came to the foreground. */
    suspend fun verdictFor(packageName: String): EnforcementVerdict {
        val snap = snapshot()
        return verdictFor(packageName, snap)
    }

    fun verdictFor(packageName: String, snap: EnforcementSnapshot): EnforcementVerdict {
        val policy = snap.policies.firstOrNull { it.packageName == packageName }
            ?: return EnforcementVerdict.Allow
        val status = snap.status.statusFor(packageName) ?: return EnforcementVerdict.Allow
        return evaluator.verdictFor(
            status = status,
            policy = policy,
            settings = snap.settings,
            lockoutLabel = snap.status.activeLockoutLabel,
            clockSuspect = snap.clockSuspect,
        )
    }

    /**
     * Buys minutes for a finished challenge.
     *
     * The write is guarded by a unique index on the completion id, so two taps, two processes, or a
     * retry after a crash can still only pay out once — [EnforcementStore.recordGrant] reports the
     * collision rather than trusting the pre-check.
     */
    suspend fun redeem(completion: ChallengeCompletion): RedeemResult {
        val snap = snapshot()
        return when (val decision = ledger.redeem(completion, snap.policies, snap.settings, snap.day, snap.reading, snap.clockSuspect)) {
            is GrantDecision.Rejected -> RedeemResult.Refused(decision)

            is GrantDecision.Approved -> {
                val grant = ledger.buildGrant(completion, decision, snap.day, snap.reading)
                if (!store.recordGrant(grant)) {
                    return RedeemResult.Refused(
                        GrantDecision.Rejected(EarnLimit.NONE, GrantRejection.DUPLICATE_CLAIM)
                    )
                }
                store.logEvent(
                    EnforcementEvent(
                        type = EnforcementEventType.GRANT_AWARDED,
                        at = snap.reading,
                        dayKey = snap.dayKey,
                        packageName = (grant.target as? GrantTarget.App)?.packageName,
                        detail = "${grant.minutes} min for ${grant.challengeCategory} -> ${grant.targetKey}",
                    )
                )
                RedeemResult.Granted(grant, snapshot())
            }
        }
    }

    /** The recorded, rate-limited escape hatch shown on the intervention screen. */
    suspend fun takeGrace(packageName: String): GraceResult {
        val snap = snapshot()
        val policy = snap.policies.firstOrNull { it.packageName == packageName }
            ?: return GraceResult.Refused(GrantRejection.NOT_MANAGED)
        return when (val decision = ledger.requestGrace(policy, snap.settings, snap.day, snap.reading, snap.clockSuspect)) {
            is GraceDecision.Rejected -> GraceResult.Refused(decision.reason)

            is GraceDecision.Approved -> {
                val use = ledger.buildGraceUse(policy, decision, snap.day, snap.reading)
                store.recordGraceUse(use)
                store.logEvent(
                    EnforcementEvent(
                        type = EnforcementEventType.GRACE_USED,
                        at = snap.reading,
                        dayKey = snap.dayKey,
                        packageName = packageName,
                        detail = "${use.minutes} min grace, ${decision.usesRemaining} left",
                    )
                )
                GraceResult.Granted(use, snapshot())
            }
        }
    }

    private fun ClockEvent.asLoggable(): EnforcementEventType? = when (this) {
        ClockEvent.None -> null
        is ClockEvent.RollbackDetected -> EnforcementEventType.CLOCK_ROLLBACK
        is ClockEvent.ForwardJumpSuspected -> EnforcementEventType.CLOCK_FORWARD_JUMP
        is ClockEvent.RebootDetected -> EnforcementEventType.CLOCK_REBOOT
        is ClockEvent.TimezoneChanged -> EnforcementEventType.CLOCK_TIMEZONE_CHANGE
    }

    private fun ClockEvent.detail(): String? = when (this) {
        ClockEvent.None -> null
        is ClockEvent.RollbackDetected ->
            "wall clock moved back ${backwardsMillis / 1000}s; enforcement day pinned to ${pinnedDayKey.iso}"

        is ClockEvent.ForwardJumpSuspected ->
            "clock claims ${wallSinceDayStartMillis / 60_000}min since the day opened, real time only " +
                "${monotonicSinceDayStartMillis / 60_000}min; day ${requestedDayKey.iso} refused"

        is ClockEvent.RebootDetected -> "monotonic clock reset by reboot (${elapsedResetMillis / 1000}s back)"
        is ClockEvent.TimezoneChanged -> "time zone $fromZoneId -> $toZoneId"
    }
}

/** One consistent read of everything the day is made of. */
data class EnforcementSnapshot(
    val reading: TimeReading,
    val dayKey: DayKey,
    val day: DayLedger,
    val policies: List<AppPolicy>,
    val settings: EnforcementSettings,
    val status: DayStatus,
    val clockEvents: List<ClockEvent>,
    val clockSuspect: Boolean,
)

sealed interface RedeemResult {
    data class Granted(val grant: AllowanceGrant, val snapshot: EnforcementSnapshot) : RedeemResult
    data class Refused(val decision: GrantDecision.Rejected) : RedeemResult
}

sealed interface GraceResult {
    data class Granted(val use: GraceUse, val snapshot: EnforcementSnapshot) : GraceResult
    data class Refused(val reason: GrantRejection) : GraceResult
}
