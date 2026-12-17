package com.reclaim.core.common

/**
 * A wall-clock reading paired with the monotonic reading taken at the same instant.
 *
 * Enforcement decisions must never rest on the wall clock alone: it is user-editable, and the
 * whole product depends on the day not resetting when someone moves their clock back an hour.
 */
data class TimeReading(
    val wallMillis: Long,
    val elapsedRealtimeMillis: Long,
    val zoneId: String,
)

fun interface ReclaimClock {
    fun now(): TimeReading
}
