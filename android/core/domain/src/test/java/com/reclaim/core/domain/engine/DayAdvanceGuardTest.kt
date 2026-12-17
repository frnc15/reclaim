package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.DayKey
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test

class DayAdvanceGuardTest {

    private val guard = DayAdvanceGuard(
        dayStartHour = 4,
        clockToleranceMillis = TimeUnit.HOURS.toMillis(2),
        minimumDayLengthMillis = TimeUnit.HOURS.toMillis(20),
    )

    private fun at(
        month: Int,
        day: Int,
        hour: Int,
        minute: Int = 0,
        elapsedHours: Long = 0,
        zone: String = "UTC",
    ) = TimeReading(
        wallMillis = LocalDateTime.of(2026, month, day, hour, minute).toInstant(ZoneOffset.UTC).toEpochMilli(),
        elapsedRealtimeMillis = TimeUnit.HOURS.toMillis(elapsedHours),
        zoneId = zone,
    )

    private fun stateAt(month: Int, day: Int, hour: Int, elapsedHours: Long = 0) =
        guard.initialize(at(month, day, hour, elapsedHours = elapsedHours))

    @Test
    fun `a day does not roll at midnight when the day starts at four`() {
        assertEquals(DayKey("2026-12-16"), stateAt(12, 16, 23).activeDayKey)
        assertEquals(DayKey("2026-12-16"), stateAt(12, 17, 2).activeDayKey)
        assertEquals(DayKey("2026-12-17"), stateAt(12, 17, 5).activeDayKey)
    }

    @Test
    fun `ordinary time advancing rolls the day`() {
        val start = stateAt(12, 16, 23)
        val resolved = guard.resolve(start, at(12, 17, 5, elapsedHours = 6))
        assertEquals(DayKey("2026-12-17"), resolved.activeDayKey)
        assertFalse(resolved.state.isSuspect)
        assertEquals(listOf(ClockEvent.None), resolved.events)
    }

    @Test
    fun `moving the clock forward two days in ten minutes buys nothing`() {
        val start = stateAt(12, 16, 23)
        val jumped = at(12, 18, 5, elapsedHours = 0)
            .copy(elapsedRealtimeMillis = TimeUnit.MINUTES.toMillis(10))
        val resolved = guard.resolve(start, jumped)

        assertEquals(DayKey("2026-12-16"), resolved.activeDayKey)
        assertTrue(resolved.state.isSuspect)
        assertTrue(resolved.events.any { it is ClockEvent.ForwardJumpSuspected })
    }

    @Test
    fun `a second reading that agrees with the jumped clock still cannot open the day`() {
        // The hole this closes: after a jump the fake clock and monotonic time advance in lockstep,
        // so comparing one reading with the next makes the jump look normal a poll later.
        val start = stateAt(12, 16, 23)
        val jumped = guard.resolve(start, at(12, 18, 5, elapsedHours = 0).copy(elapsedRealtimeMillis = TimeUnit.MINUTES.toMillis(10)))
        val later = guard.resolve(jumped.state, at(12, 18, 6, elapsedHours = 0).copy(elapsedRealtimeMillis = TimeUnit.MINUTES.toMillis(70)))

        assertEquals(DayKey("2026-12-16"), later.activeDayKey)
        assertTrue(later.state.isSuspect)
    }

    @Test
    fun `a clock moved backwards inside the same day is reported`() {
        val start = stateAt(12, 16, 23)
        val resolved = guard.resolve(start, at(12, 16, 10, elapsedHours = 1))
        assertEquals(DayKey("2026-12-16"), resolved.activeDayKey)
        assertTrue(resolved.events.any { it is ClockEvent.RollbackDetected })
        assertTrue(resolved.state.isSuspect)
    }

    @Test
    fun `a spent day cannot be reopened by setting the clock back`() {
        val started = stateAt(12, 17, 5)
        val advanced = guard.resolve(started, at(12, 17, 23, elapsedHours = 18))
        val rolled = advanced.state.copy(activeDayKey = DayKey("2026-12-17"))
        val resolved = guard.resolve(rolled, at(12, 16, 23, elapsedHours = 19))

        assertEquals(DayKey("2026-12-17"), resolved.activeDayKey)
    }

    @Test
    fun `a reboot is recorded and stops blocking the rollover`() {
        val start = stateAt(12, 16, 23)
        // Monotonic time went backwards, which only a restart can do.
        val afterReboot = at(12, 18, 5, elapsedHours = 0).copy(elapsedRealtimeMillis = 60_000)
        val resolved = guard.resolve(start.copy(lastElapsedMillis = TimeUnit.HOURS.toMillis(9)), afterReboot)

        assertTrue(resolved.events.any { it is ClockEvent.RebootDetected })
        assertEquals(DayKey("2026-12-18"), resolved.activeDayKey)
    }

    @Test
    fun `flying east changes the day legitimately`() {
        val start = stateAt(12, 16, 23)
        val sameInstantKolkata = TimeReading(
            wallMillis = start.lastWallMillis,
            elapsedRealtimeMillis = start.lastElapsedMillis + TimeUnit.MINUTES.toMillis(5),
            zoneId = "Asia/Kolkata",
        )
        val resolved = guard.resolve(start, sameInstantKolkata)

        assertEquals(DayKey("2026-12-17"), resolved.activeDayKey)
        assertTrue(resolved.events.any { it is ClockEvent.TimezoneChanged })
        assertFalse(resolved.state.isSuspect)
    }

    @Test
    fun `suspicion clears once the real day arrives`() {
        val start = stateAt(12, 16, 23)
        val jumped = guard.resolve(
            start,
            at(12, 18, 5).copy(elapsedRealtimeMillis = TimeUnit.MINUTES.toMillis(10)),
        )
        assertTrue(jumped.state.isSuspect)
        assertEquals(DayKey("2026-12-16"), jumped.activeDayKey)

        val later = guard.resolve(jumped.state, at(12, 18, 5).copy(elapsedRealtimeMillis = TimeUnit.HOURS.toMillis(21)))
        assertEquals(DayKey("2026-12-18"), later.activeDayKey)
        assertFalse(later.state.isSuspect)
    }
}
