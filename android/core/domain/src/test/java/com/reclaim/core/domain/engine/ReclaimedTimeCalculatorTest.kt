package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.DayKey
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class ReclaimedTimeCalculatorTest {

    private val calculator = ReclaimedTimeCalculator(assessmentWindowDays = 5, minimumSampleDays = 5)

    private fun days(vararg minutes: Int) = minutes.mapIndexed { index, value ->
        DailyEntertainment(DayKey("2026-12-%02d".format(10 + index)), value)
    }

    @Test
    fun `no baseline is invented before enough days exist`() {
        val baseline = calculator.baseline(days(100, 120, 90))
        assertTrue(baseline is ReclaimBaseline.InsufficientData)
        assertEquals(3, (baseline as ReclaimBaseline.InsufficientData).daysObserved)
        assertEquals(5, baseline.daysRequired)
    }

    @Test
    fun `the baseline is the median of the assessment window`() {
        val baseline = calculator.baseline(days(200, 180, 190, 300, 170)) as ReclaimBaseline.Established
        assertEquals(190, baseline.medianMinutes)
        assertEquals(DayKey("2026-12-10"), baseline.fromDay)
        assertEquals(DayKey("2026-12-14"), baseline.toDay)
    }

    @Test
    fun `an even window averages the two middle days`() {
        val even = ReclaimedTimeCalculator(assessmentWindowDays = 4, minimumSampleDays = 4)
        val baseline = even.baseline(days(10, 20, 30, 40)) as ReclaimBaseline.Established
        assertEquals(25, baseline.medianMinutes)
    }

    @Test
    fun `only days after the assessment window count as reclaimed`() {
        val baseline = calculator.baseline(days(200, 180, 190, 300, 170)) as ReclaimBaseline.Established
        // Days 10-14 form the yardstick; days 15-17 are the measured period.
        val all = days(200, 180, 190, 300, 170) + listOf(
            DailyEntertainment(DayKey("2026-12-15"), 150),
            DailyEntertainment(DayKey("2026-12-16"), 190),
            DailyEntertainment(DayKey("2026-12-17"), 100),
        )
        val report = calculator.report(all, baseline)

        assertEquals(3, report.daysMeasured)
        // 40 reclaimed, 0 for matching the baseline exactly, 90 for the lightest day.
        assertEquals(130, report.reclaimedMinutes)
        assertEquals(146, report.averageDailyMinutes)
        assertEquals(DailyEntertainment(DayKey("2026-12-17"), 100), report.bestDay)
        assertEquals(DailyEntertainment(DayKey("2026-12-16"), 190), report.worstDay)
    }

    @Test
    fun `a heavier day than the baseline never goes negative`() {
        val baseline = calculator.baseline(days(200, 180, 190, 300, 170)) as ReclaimBaseline.Established
        val all = days(200, 180, 190, 300, 170) + DailyEntertainment(DayKey("2026-12-15"), 400)
        val report = calculator.report(all, baseline)
        assertEquals(0, report.reclaimedMinutes)
        assertEquals(1, report.daysMeasured)
    }
}
