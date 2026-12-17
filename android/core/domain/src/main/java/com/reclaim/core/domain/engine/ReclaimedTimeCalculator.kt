package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.DayKey

data class DailyEntertainment(val dayKey: DayKey, val minutes: Int)

/**
 * The reference number "reclaimed" is measured against.
 *
 * It is the median entertainment minute count of the first days of data, which is also the initial
 * usage assessment onboarding promises. Refusing to invent a target before there is data is the
 * point: telling someone they reclaimed 90 minutes off a baseline of one is meaningless.
 */
sealed interface ReclaimBaseline {
    data class InsufficientData(val daysObserved: Int, val daysRequired: Int) : ReclaimBaseline

    data class Established(
        val medianMinutes: Int,
        val sampleDays: Int,
        val fromDay: DayKey,
        val toDay: DayKey,
    ) : ReclaimBaseline
}

data class ReclaimReport(
    val baselineMinutesPerDay: Int,
    val daysMeasured: Int,
    val reclaimedMinutes: Int,
    val averageDailyMinutes: Int,
    val bestDay: DailyEntertainment?,
    val worstDay: DailyEntertainment?,
) {
    val averageDailyReclaimedMinutes: Int
        get() = if (daysMeasured <= 0) 0 else reclaimedMinutes / daysMeasured
}

class ReclaimedTimeCalculator(
    private val assessmentWindowDays: Int = 14,
    private val minimumSampleDays: Int = 5,
) {

    fun baseline(daily: List<DailyEntertainment>): ReclaimBaseline {
        val ordered = daily.sortedBy { it.dayKey }
        val sample = ordered.take(assessmentWindowDays)
        if (sample.size < minimumSampleDays) {
            return ReclaimBaseline.InsufficientData(sample.size, minimumSampleDays)
        }
        return ReclaimBaseline.Established(
            medianMinutes = median(sample.map { it.minutes }),
            sampleDays = sample.size,
            fromDay = sample.first().dayKey,
            toDay = sample.last().dayKey,
        )
    }

    /** Only days after the assessment window count as reclaimed time; the window is the yardstick. */
    fun report(daily: List<DailyEntertainment>, baseline: ReclaimBaseline.Established): ReclaimReport {
        val measured = daily
            .filter { it.dayKey > baseline.toDay }
            .sortedBy { it.dayKey }

        var reclaimed = 0
        for (day in measured) {
            reclaimed += (baseline.medianMinutes - day.minutes).coerceAtLeast(0)
        }

        return ReclaimReport(
            baselineMinutesPerDay = baseline.medianMinutes,
            daysMeasured = measured.size,
            reclaimedMinutes = reclaimed,
            averageDailyMinutes = if (measured.isEmpty()) 0 else measured.sumOf { it.minutes } / measured.size,
            bestDay = measured.minByOrNull { it.minutes },
            worstDay = measured.maxByOrNull { it.minutes },
        )
    }

    private fun median(values: List<Int>): Int {
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2
    }
}
