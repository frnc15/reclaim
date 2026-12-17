package com.reclaim.core.domain.model

import com.reclaim.core.common.TimeReading

/**
 * What the enforcement loop did, in the order it did it.
 *
 * Everything here is an outcome the user can be shown afterwards: "you were stopped 3 times
 * yesterday", "the clock was edited at 23:41". Nothing is sampled silently.
 */
enum class EnforcementEventType {
    /** A row written by a newer build. Reported as history without pretending to know what it was. */
    UNKNOWN,

    GRANT_AWARDED,
    GRACE_USED,
    INTERVENTION_SHOWN,
    INTERVENTION_DISMISSED,
    NUDGE_SHOWN,
    CLOCK_ROLLBACK,
    CLOCK_FORWARD_JUMP,
    CLOCK_REBOOT,
    CLOCK_TIMEZONE_CHANGE,
    MONITORING_STARTED,
    MONITORING_STOPPED,
}

data class EnforcementEvent(
    val type: EnforcementEventType,
    val at: TimeReading,
    val dayKey: DayKey,
    val packageName: String? = null,
    val detail: String? = null,
)
