package com.reclaim.core.data.time

import android.os.SystemClock
import com.reclaim.core.common.TimeReading
import com.reclaim.core.common.ReclaimClock
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The only place the app reads the clock.
 *
 * [SystemClock.elapsedRealtime] counts since boot including deep sleep and cannot be edited from
 * settings, which is what makes the day-advance guard able to tell a real day from someone moving
 * the wall clock forward at 11 PM. The trade-off is documented: a reboot resets it, and the guard
 * treats that as the only legitimate reason for monotonic time to go backwards.
 */
@Singleton
class AndroidTimeSource @Inject constructor() : ReclaimClock {

    override fun now(): TimeReading = TimeReading(
        wallMillis = System.currentTimeMillis(),
        elapsedRealtimeMillis = SystemClock.elapsedRealtime(),
        zoneId = ZoneId.systemDefault().id,
    )
}
