package com.reclaim.core.data.usage

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.data.local.UsageDao
import com.reclaim.core.data.local.toEntity
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.UsageBucket
import dagger.hilt.android.qualifiers.ApplicationContext
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reads the system usage log and turns it into ledger rows.
 *
 * Granularity is chosen per app on purpose. Managed and essential apps are recorded in fixed
 * five-minute slots: the ledger has to know which app ran out *first* to allocate shared pool
 * minutes, and day-length rows would turn that ordering into a guess. Everything else is recorded as
 * one cumulative row per day, which is all the reports ask for and keeps the table the size of a
 * real phone's usage rather than its app count.
 *
 * Slots are aligned to absolute time, not to the collection run, so re-running a collection rewrites
 * the same rows. A worker that crashes halfway is therefore harmless — the next attempt lands on the
 * same keys and the totals cannot drift.
 *
 * Attribution follows the *pinned* enforcement day rather than the wall clock: a session stamped into
 * a clock-jumped future is charged to the day the user is actually living in, so moving the clock
 * forward cannot launder usage into a day that nobody enforces.
 */
@Singleton
class UsageStatsGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    private val usageDao: UsageDao,
    private val clock: ReclaimClock,
) {

    private val manager: UsageStatsManager?
        get() = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

    /**
     * `queryEvents` throws without PACKAGE_USAGE_STATS, which makes it the cheapest accurate probe:
     * no dependence on what the settings screen happens to believe.
     */
    fun hasPermission(): Boolean {
        val mgr = manager ?: return false
        val now = System.currentTimeMillis()
        return try {
            mgr.queryEvents(now - 1_000L, now)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * @param activeDay the day pinned by [com.reclaim.core.domain.engine.DayAdvanceGuard]
     * @param trackedPackages apps that need slot-grained history because they draw from the pool
     * @param dayStartHour local hour on which the enforcement day rolls over
     */
    suspend fun collect(
        activeDay: DayKey,
        trackedPackages: Set<String>,
        dayStartHour: Int,
    ): CollectOutcome = withContext(Dispatchers.IO) {
        val mgr = manager ?: return@withContext CollectOutcome.ServiceUnavailable
        if (!hasPermission()) return@withContext CollectOutcome.PermissionMissing

        val reading = clock.now()
        val zone = ZoneId.of(reading.zoneId)
        // Two enforcement days are parsed so a session that straddles the rollover is still complete.
        val from = dayStartMillis(activeDay.plusDays(-1), zone, dayStartHour)
        val lastKnown = usageDao.lastCollectedAt() ?: 0L
        val to = maxOf(reading.wallMillis, lastKnown)
        if (to <= from) return@withContext CollectOutcome.NothingNew

        val sessions = readSessions(mgr, from, to) ?: return@withContext CollectOutcome.PermissionMissing
        if (sessions.isEmpty()) return@withContext CollectOutcome.NothingNew

        val rows = aggregate(sessions, activeDay, trackedPackages, zone, dayStartHour)
        usageDao.upsertAll(rows.map { it.toEntity(reading) })
        CollectOutcome.Written(rows)
    }

    /**
     * Foreground sessions from the event log.
     *
     * A resume with no matching pause is closed at the next resume or at the end of the window:
     * Android does not always emit a pause before handing the screen to another app, and dropping the
     * tail would undercount the one session the user is on right now.
     */
    private fun readSessions(mgr: UsageStatsManager, from: Long, to: Long): List<Session>? {
        val sessions = mutableListOf<Session>()
        var open: String? = null
        var openAt = 0L
        try {
            val events = mgr.queryEvents(from, to)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val at = event.timeStamp.coerceIn(from, to)
                when (event.eventType) {
                    UsageEvents.Event.MOVE_TO_FOREGROUND -> {
                        val pkg = open
                        if (pkg != null) sessions += Session(pkg, openAt, at)
                        open = event.packageName
                        openAt = at
                    }

                    UsageEvents.Event.MOVE_TO_BACKGROUND -> {
                        val pkg = open
                        if (pkg != null && pkg == event.packageName) {
                            sessions += Session(pkg, openAt, at)
                            open = null
                        }
                    }
                }
            }
            open?.let { sessions += Session(it, openAt, to) }
        } catch (_: SecurityException) {
            return null
        }
        return sessions
            .map { it.copy(start = it.start.coerceIn(from, to), end = it.end.coerceIn(from, to)) }
            .filter { it.end > it.start }
    }

    private fun aggregate(
        sessions: List<Session>,
        activeDay: DayKey,
        tracked: Set<String>,
        zone: ZoneId,
        dayStartHour: Int,
    ): List<UsageBucket> {
        val rows = mutableMapOf<RowKey, RowTotal>()
        for (session in sessions) {
            val granular = session.packageName in tracked
            var cursor = session.start
            while (cursor < session.end) {
                val slotEnd = if (granular) minOf(session.end, cursor - (cursor % SLOT_MILLIS) + SLOT_MILLIS) else session.end
                val day = attribute(cursor, activeDay, zone, dayStartHour)
                val key = RowKey(
                    packageName = session.packageName,
                    dayKey = day,
                    slotStart = if (granular) cursor - (cursor % SLOT_MILLIS) else dayStartMillis(day, zone, dayStartHour),
                )
                val total = rows.getOrPut(key) { RowTotal() }
                total.foregroundMillis += slotEnd - cursor
                total.lastActivityMillis = maxOf(total.lastActivityMillis, slotEnd)
                cursor = slotEnd
            }
            val launchDay = attribute(session.start, activeDay, zone, dayStartHour)
            val launchKey = RowKey(
                session.packageName,
                launchDay,
                if (granular) session.start - (session.start % SLOT_MILLIS) else dayStartMillis(launchDay, zone, dayStartHour),
            )
            rows.getOrPut(launchKey) { RowTotal() }.launches += 1
        }

        return rows.map { (key, total) ->
            UsageBucket(
                packageName = key.packageName,
                dayKey = key.dayKey,
                bucketStartWallMillis = key.slotStart,
                bucketEndWallMillis = maxOf(total.lastActivityMillis, key.slotStart),
                foregroundMillis = total.foregroundMillis,
                launchCount = total.launches,
            )
        }
    }

    /** Sessions stamped beyond the pinned day belong to it — see the class comment. */
    private fun attribute(atWallMillis: Long, activeDay: DayKey, zone: ZoneId, dayStartHour: Int): DayKey {
        val computed = DayKey.of(atWallMillis, zone, dayStartHour)
        return if (computed > activeDay) activeDay else computed
    }

    private fun dayStartMillis(day: DayKey, zone: ZoneId, dayStartHour: Int): Long =
        Instant.from(day.toLocalDate().atTime(dayStartHour, 0).atZone(zone)).toEpochMilli()

    internal data class Session(val packageName: String, val start: Long, val end: Long)

    private data class RowKey(val packageName: String, val dayKey: DayKey, val slotStart: Long)

    private class RowTotal {
        var foregroundMillis: Long = 0
        var lastActivityMillis: Long = 0
        var launches: Int = 0
    }

    sealed interface CollectOutcome {
        val buckets: List<UsageBucket> get() = emptyList()

        data class Written(override val buckets: List<UsageBucket>) : CollectOutcome
        data object NothingNew : CollectOutcome
        data object PermissionMissing : CollectOutcome
        data object ServiceUnavailable : CollectOutcome
    }

    private companion object {
        const val SLOT_MILLIS = 5 * 60_000L
    }
}
