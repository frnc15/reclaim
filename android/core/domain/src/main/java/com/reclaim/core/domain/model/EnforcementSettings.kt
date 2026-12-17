package com.reclaim.core.domain.model

enum class InterventionMode {
    /** Reclaim observes and reports only. */
    OFF,

    /** Post a notification when an allowance runs out; do not cover the screen. */
    NOTIFY,

    /** Draw the intervention overlay. */
    BLOCK,
}

data class EnforcementSettings(
    /** Local hour on which a new enforcement day begins. */
    val dayStartHour: Int = 4,
    /** Hard ceiling across every managed app, so grinding challenges cannot buy an unlimited day. */
    val maxEarnedMinutesPerDay: Int = 60,
    /** Aggregate ceiling for entertainment-classified usage, null means per-app rules only. */
    val entertainmentCapMinutesPerDay: Int? = null,
    /** Refuse a grant smaller than this: a 2-minute reward is not worth a 10-minute challenge. */
    val minGrantMinutes: Int = 5,
    /** Spacing between grants aimed at the shared pool, where no single app policy applies. */
    val poolCooldownMinutes: Int = 10,
    /** Remaining minutes at which the UI starts showing a countdown. */
    val lowWarningMinutes: Int = 2,
    val intervention: InterventionMode = InterventionMode.BLOCK,
    val lockouts: List<ScheduledLockout> = emptyList(),
    /** Wall-clock movement beyond this gap versus monotonic time is treated as tampering. */
    val clockToleranceMillis: Long = 120_000,
) {
    init {
        require(dayStartHour in 0..23) { "dayStartHour out of range: $dayStartHour" }
        require(maxEarnedMinutesPerDay >= 0) { "maxEarnedMinutesPerDay must be >= 0" }
    }
}
