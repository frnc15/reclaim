package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.AccessState
import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.ExhaustionReason
import com.reclaim.core.domain.model.InterventionMode

enum class InterventionReason {
    ALLOWANCE_SPENT,
    ENTERTAINMENT_CAP_REACHED,
    SCHEDULED_LOCKOUT,
}

data class InterventionContext(
    val packageName: String,
    val label: String,
    val reason: InterventionReason,
    val overrunMinutes: Int,
    val graceMinutesAvailable: Int,
    val graceUsesRemaining: Int,
    val canEarn: Boolean,
    val earnBlockedBy: EarnLimit,
    val lockoutLabel: String?,
)

sealed interface EnforcementVerdict {
    /** Nothing to say: leave the app alone. */
    data object Allow : EnforcementVerdict

    /** Still usable but nearly out — the UI shows a countdown instead of a wall. */
    data class Countdown(val remainingMinutes: Int) : EnforcementVerdict

    /** Out of allowance, but the user chose notification-only enforcement. */
    data class Nudge(val context: InterventionContext) : EnforcementVerdict

    /** Out of allowance: cover the app with the intervention screen. */
    data class Intervene(val context: InterventionContext) : EnforcementVerdict
}

/**
 * Translates ledger state into a single decision for the enforcement loop.
 *
 * Kept separate from [AllowanceLedger] so the loop can be reasoned about on its own: this is the
 * only place that turns "exhausted" into "show the wall", and the only place that honours the
 * user's choice of notification-only mode.
 */
class EnforcementEvaluator {

    fun verdictFor(
        status: AppAllowanceStatus,
        policy: AppPolicy,
        settings: EnforcementSettings,
        lockoutLabel: String?,
        clockSuspect: Boolean = false,
    ): EnforcementVerdict {
        if (settings.intervention == InterventionMode.OFF) return EnforcementVerdict.Allow
        if (!policy.isManaged || policy.isEssential) return EnforcementVerdict.Allow

        if (lockoutLabel != null) {
            val context = context(status, policy, InterventionReason.SCHEDULED_LOCKOUT, lockoutLabel, clockSuspect)
            return if (settings.intervention == InterventionMode.NOTIFY) {
                EnforcementVerdict.Nudge(context)
            } else {
                EnforcementVerdict.Intervene(context)
            }
        }

        if (status.state != AccessState.EXHAUSTED) {
            return if (status.isRunningLow) {
                EnforcementVerdict.Countdown(status.remainingMinutes)
            } else {
                EnforcementVerdict.Allow
            }
        }

        val reason = when (status.exhaustionReason) {
            ExhaustionReason.ENTERTAINMENT_CAP -> InterventionReason.ENTERTAINMENT_CAP_REACHED
            else -> InterventionReason.ALLOWANCE_SPENT
        }
        val context = context(status, policy, reason, lockoutLabel = null, clockSuspect = clockSuspect)
        return if (settings.intervention == InterventionMode.NOTIFY) {
            EnforcementVerdict.Nudge(context)
        } else {
            EnforcementVerdict.Intervene(context)
        }
    }

    private fun context(
        status: AppAllowanceStatus,
        policy: AppPolicy,
        reason: InterventionReason,
        lockoutLabel: String?,
        clockSuspect: Boolean,
    ) = InterventionContext(
        packageName = policy.packageName,
        label = policy.label,
        reason = reason,
        overrunMinutes = status.overrunMinutes,
        // The ledger refuses grace while the clock is suspect, so the wall must not offer it.
        graceMinutesAvailable = if (status.graceUsesRemaining > 0 && !clockSuspect) policy.graceMinutes else 0,
        graceUsesRemaining = status.graceUsesRemaining,
        canEarn = status.canEarnMore,
        earnBlockedBy = status.earnBlockedBy,
        lockoutLabel = lockoutLabel,
    )
}
