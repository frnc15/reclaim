package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.DayKey
import java.util.concurrent.TimeUnit

/** Recorded whenever the clock looks manipulated, so the ledger can show it and stop paying out. */
sealed interface ClockEvent {
    data object None : ClockEvent
    /** Wall clock moved backwards. The enforcement day does not move with it. */
    data class RollbackDetected(
        val backwardsMillis: Long,
        val pinnedDayKey: DayKey,
    ) : ClockEvent

    /**
     * Wall clock moved into a new day faster than monotonic time can account for: the classic
     * "set the clock forward to reset my allowance" move.
     *
     * The numbers are measured from the day opening rather than from the previous poll, because after a
     * jump both clocks advance together and a per-poll delta would read as a perfectly honest 15 seconds.
     */
    data class ForwardJumpSuspected(
        val requestedDayKey: DayKey,
        val wallSinceDayStartMillis: Long,
        val monotonicSinceDayStartMillis: Long,
    ) : ClockEvent

    /** Monotonic time went backwards, which only a reboot does. Day change is trusted again. */
    data class RebootDetected(val elapsedResetMillis: Long) : ClockEvent

    /** Time zone changed, so a different local day is legitimate — usually travel. */
    data class TimezoneChanged(val fromZoneId: String, val toZoneId: String) : ClockEvent
}

/**
 * Last clock reading the ledger anchored to.
 *
 * The two `dayStartedAt*` fields record the same instant on both clocks. Legitimacy is then a
 * comparison of *elapsed since the day opened* against *wall since the day opened*, never of one
 * reading against the next: comparing consecutive readings lets an attacker win on the second poll,
 * because after a jump the fake clock and the monotonic clock advance together.
 */
data class ClockState(
    val activeDayKey: DayKey,
    val lastWallMillis: Long,
    val lastElapsedMillis: Long,
    val lastZoneId: String,
    val dayStartedAtElapsedMillis: Long,
    val dayStartedAtWallMillis: Long = 0,
    val suspicionCount: Int = 0,
) {
    val isSuspect: Boolean get() = suspicionCount > 0
}

data class ClockResolution(
    val state: ClockState,
    val events: List<ClockEvent>,
) {
    val activeDayKey: DayKey get() = state.activeDayKey
}

/**
 * Decides which enforcement day is in effect, and refuses to let an edited clock open a new one.
 *
 * A day may only advance when either at least [minimumDayLength] of monotonic time has passed since
 * it opened, or a reboot / time-zone change explains the jump. Anything else pins the day and flags
 * it. This is deliberately not tamper-*proofing* — a rooted device can rewrite the database — it is
 * tamper-*resistance* for the ordinary case of someone nudging the clock at 11 PM.
 */
class DayAdvanceGuard(
    private val dayStartHour: Int = 4,
    private val clockToleranceMillis: Long = TimeUnit.HOURS.toMillis(2),
    private val minimumDayLengthMillis: Long = TimeUnit.HOURS.toMillis(20),
) {

    /**
     * A guard configured for the user's chosen day-start hour.
     *
     * The guard holds no mutable state, so deriving one from settings per call is cheaper than
     * keeping a second copy of [EnforcementSettings.dayStartHour] alive somewhere.
     */
    fun forDayStart(dayStartHour: Int, clockToleranceMillis: Long): DayAdvanceGuard = DayAdvanceGuard(
        dayStartHour = dayStartHour.coerceIn(0, 23),
        clockToleranceMillis = clockToleranceMillis.coerceAtLeast(0),
        minimumDayLengthMillis = minimumDayLengthMillis,
    )

    fun initialize(reading: TimeReading): ClockState = ClockState(
        activeDayKey = DayKey.of(reading, dayStartHour),
        lastWallMillis = reading.wallMillis,
        lastElapsedMillis = reading.elapsedRealtimeMillis,
        lastZoneId = reading.zoneId,
        dayStartedAtElapsedMillis = reading.elapsedRealtimeMillis,
        dayStartedAtWallMillis = reading.wallMillis,
    )

    fun resolve(state: ClockState, reading: TimeReading): ClockResolution {
        val requestedDay = DayKey.of(reading, dayStartHour)
        val wallDelta = reading.wallMillis - state.lastWallMillis
        val elapsedDelta = reading.elapsedRealtimeMillis - state.lastElapsedMillis
        val zoneChanged = reading.zoneId != state.lastZoneId
        val events = mutableListOf<ClockEvent>()

        if (elapsedDelta < 0) {
            events += ClockEvent.RebootDetected(-elapsedDelta)
        }
        if (zoneChanged) {
            events += ClockEvent.TimezoneChanged(state.lastZoneId, reading.zoneId)
        }

        val monotonicSinceDayStart =
            if (elapsedDelta < 0) Long.MAX_VALUE else reading.elapsedRealtimeMillis - state.dayStartedAtElapsedMillis
        val wallSinceDayStart = reading.wallMillis - state.dayStartedAtWallMillis

        var activeDayKey = state.activeDayKey
        var dayStartedAtElapsed = state.dayStartedAtElapsedMillis
        var dayStartedAtWall = state.dayStartedAtWallMillis
        var suspicion = state.suspicionCount

        // The wall clock going backwards is worth reporting even when it stays inside the same
        // enforcement day: it is the signature of someone editing time, and the day must not move.
        if (elapsedDelta >= 0 && wallDelta < -clockToleranceMillis) {
            suspicion += 1
            events += ClockEvent.RollbackDetected(-wallDelta, state.activeDayKey)
        }

        when {
            requestedDay > state.activeDayKey -> {
                // Either the day is anchored to a zone change or a reboot, or the wall clock has not
                // claimed more time since the day opened than real time can account for.
                val legitimate = zoneChanged ||
                    elapsedDelta < 0 ||
                    monotonicSinceDayStart >= minimumDayLengthMillis ||
                    wallSinceDayStart - monotonicSinceDayStart <= clockToleranceMillis
                if (legitimate) {
                    activeDayKey = requestedDay
                    dayStartedAtElapsed = reading.elapsedRealtimeMillis
                    dayStartedAtWall = reading.wallMillis
                    suspicion = 0
                } else {
                    suspicion += 1
                    events += ClockEvent.ForwardJumpSuspected(
                        requestedDayKey = requestedDay,
                        wallSinceDayStartMillis = wallSinceDayStart,
                        monotonicSinceDayStartMillis = monotonicSinceDayStart,
                    )
                }
            }

            // A clock that claims yesterday has come back never reopens a spent day: minutes
            // already consumed stay consumed.
            requestedDay < state.activeDayKey -> Unit
        }

        return ClockResolution(
            state = state.copy(
                activeDayKey = activeDayKey,
                lastWallMillis = reading.wallMillis,
                lastElapsedMillis = reading.elapsedRealtimeMillis,
                lastZoneId = reading.zoneId,
                dayStartedAtElapsedMillis = dayStartedAtElapsed,
                dayStartedAtWallMillis = dayStartedAtWall,
                suspicionCount = suspicion,
            ),
            events = events.ifEmpty { listOf(ClockEvent.None) },
        )
    }
}
