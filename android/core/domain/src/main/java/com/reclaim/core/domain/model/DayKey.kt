package com.reclaim.core.domain.model

import com.reclaim.core.common.TimeReading
import java.time.Instant
import java.time.ZoneId

/**
 * The enforcement day, as an ISO date string so it sorts lexicographically and persists without a
 * converter. With [EnforcementSettings.dayStartHour] set to 4, usage at 02:00 on the 17th still
 * belongs to the 16th — a midnight reset punishes anyone who works late.
 */
@JvmInline
value class DayKey(val iso: String) : Comparable<DayKey> {

    override fun compareTo(other: DayKey): Int = iso.compareTo(other.iso)

    override fun toString(): String = iso

    fun plusDays(days: Long): DayKey = DayKey(toLocalDate().plusDays(days).toString())

    fun toLocalDate() = java.time.LocalDate.parse(iso)

    fun isSameOrBefore(other: DayKey): Boolean = iso <= other.iso

    companion object {
        fun of(reading: TimeReading, dayStartHour: Int): DayKey =
            of(reading.wallMillis, ZoneId.of(reading.zoneId), dayStartHour)

        fun of(wallMillis: Long, zone: ZoneId, dayStartHour: Int): DayKey {
            val local = Instant.ofEpochMilli(wallMillis).atZone(zone).toLocalDateTime()
            val date = if (local.hour < dayStartHour) local.toLocalDate().minusDays(1) else local.toLocalDate()
            return DayKey(date.toString())
        }
    }
}
