package com.reclaim.core.domain.model

/**
 * A user-requested extension past an exhausted allowance, taken from the intervention screen.
 *
 * Recording it as an explicit event rather than a counter keeps the escape hatch visible in the
 * reward history, which is the honest version of "snooze".
 */
data class GraceUse(
    val id: String,
    val dayKey: DayKey,
    val packageName: String,
    val minutes: Int,
    val usedAtWallMillis: Long,
    val usedAtElapsedMillis: Long,
)
