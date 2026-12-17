package com.reclaim.core.domain.model

enum class AccessState {
    /** Not selected for management: Reclaim reports on it but never intervenes. */
    UNMANAGED,

    /** Exempt by policy — dialer, maps, emergency, or a user-marked essential. */
    ESSENTIAL,

    /** Minutes left. */
    AVAILABLE,

    /** Allowance spent, and nothing available to spend. */
    EXHAUSTED,

    /** Inside a scheduled lockout window, allowance irrelevant. */
    LOCKED_OUT,
}

/** Computed view of one app's position in the day. Never stored; always derived. */
data class AppAllowanceStatus(
    val packageName: String,
    val dayKey: DayKey,
    val state: AccessState,
    val baseMinutes: Int,
    val earnedMinutes: Int,
    val graceMinutesUsed: Int,
    /** Minutes granted against the shared pool and drawn by this app today. */
    val poolMinutesAllocated: Int,
    val entitlementMinutes: Int,
    val consumedMinutes: Int,
    /** Zero once exhausted; negative values are reported through [overrunMinutes] instead. */
    val remainingMinutes: Int,
    /**
     * Unspent minutes in the shared pool. Visible to any app that has run past its own budget:
     * one app is in the foreground at a time, so the bank is not double-counted, it is spent by
     * whoever uses it.
     */
    val sharedMinutesAvailable: Int,
    val overrunMinutes: Int,
    val isRunningLow: Boolean,
    val graceUsesRemaining: Int,
    val canEarnMore: Boolean,
    val earnBlockedBy: EarnLimit,
    val nextGrantAvailableAtElapsedMillis: Long?,
    /** Null unless [AccessState.EXHAUSTED]; tells the wall which budget actually ran out. */
    val exhaustionReason: ExhaustionReason? = null,
) {
    val isBlocked: Boolean get() = state == AccessState.EXHAUSTED || state == AccessState.LOCKED_OUT
}

enum class ExhaustionReason {
    /** This app's own base plus earned minutes are spent. */
    ALLOWANCE_SPENT,

    /** The app still had minutes, but the day's aggregate entertainment budget did not. */
    ENTERTAINMENT_CAP,
}

/** Why no further minutes can be bought for an app right now. */
enum class EarnLimit {
    NONE,
    PER_APP_CAP,
    GLOBAL_DAILY_CAP,
    COOLDOWN,
    CLOCK_SUSPECT,
    NOT_MANAGED,
    ESSENTIAL,
    LOCKED_OUT,
}

data class DayStatus(
    val dayKey: DayKey,
    val apps: Map<String, AppAllowanceStatus>,
    val poolMinutesGranted: Int,
    /** Pool minutes already consumed by apps that ran past their own allowance. */
    val poolMinutesDrawn: Int,
    /** The shared bank still left to spend. */
    val poolMinutesRemaining: Int,
    val totalConsumedMinutes: Int,
    val totalEarnedMinutes: Int,
    val activeLockoutLabel: String?,
    val entertainmentPoolConsumedMinutes: Int?,
    val entertainmentCapRemainingMinutes: Int?,
) {
    fun statusFor(packageName: String): AppAllowanceStatus? = apps[packageName]

    val blockedPackages: Set<String>
        get() = apps.values.filter { it.isBlocked }.mapTo(mutableSetOf()) { it.packageName }
}
