package com.reclaim.core.domain.model

/** Whole-minute offset from local midnight, used by [ScheduledLockout]. */
@JvmInline
value class MinuteOfDay(val minute: Int) : Comparable<MinuteOfDay> {
    init {
        require(minute in 0..1439) { "minute of day out of range: $minute" }
    }

    override fun compareTo(other: MinuteOfDay): Int = minute.compareTo(other.minute)

    override fun toString(): String = "%02d:%02d".format(minute / 60, minute % 60)

    companion object {
        fun of(hour: Int, minute: Int = 0): MinuteOfDay = MinuteOfDay(hour * 60 + minute)
    }
}

/**
 * A window in which managed apps are unavailable regardless of remaining allowance — sleep, work
 * hours, phone-free dinner. Windows that wrap past midnight span two enforcement days.
 */
data class ScheduledLockout(
    val start: MinuteOfDay,
    /** Exclusive end. Equal to [start] means a full 24 hours, which onboarding should never emit. */
    val end: MinuteOfDay,
    /** ISO day-of-week values, 1 = Monday .. 7 = Sunday. */
    val daysOfWeek: Set<Int>,
    val label: String,
) {
    /**
     * A wrapping window such as 22:00-07:00 listed for Monday covers Monday night *and* Tuesday
     * morning, so the day after a listed day is checked against the tail of the window.
     */
    fun isActiveAt(minuteOfDay: MinuteOfDay, dayOfWeek: Int): Boolean {
        if (start == end) return false
        val previousDay = if (dayOfWeek == 1) 7 else dayOfWeek - 1
        return if (start < end) {
            dayOfWeek in daysOfWeek && minuteOfDay >= start && minuteOfDay < end
        } else {
            (dayOfWeek in daysOfWeek && minuteOfDay >= start) ||
                (previousDay in daysOfWeek && minuteOfDay < end)
        }
    }
}
