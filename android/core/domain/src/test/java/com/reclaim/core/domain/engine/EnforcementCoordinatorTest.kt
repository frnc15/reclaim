package com.reclaim.core.domain.engine

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementEventType
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.InterventionMode
import com.reclaim.core.domain.model.MinuteOfDay
import com.reclaim.core.domain.model.ScheduledLockout
import com.reclaim.core.domain.model.UsageBucket
import com.reclaim.core.domain.repository.EnforcementStore
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.Test

/**
 * Integration tests for the coordinator: the pieces the ledger unit tests cannot cover — the pinned
 * day surviving a clock edit, a duplicate claim losing the race, and the verdict the enforcement loop
 * actually receives.
 */
class EnforcementCoordinatorTest {

    private val baseReading = reading(wallSeconds = TimeUnit.DAYS.toSeconds(20_000) + TimeUnit.HOURS.toSeconds(12))
    private val day = DayKey.of(baseReading, 4)
    private val social = "com.example.social"

    private class Harness(
        val coordinator: EnforcementCoordinator,
        val store: FakeStore,
        val clock: FakeClock,
    )

    private fun coordinator(
        policies: List<AppPolicy>,
        buckets: List<UsageBucket> = emptyList(),
        grants: List<AllowanceGrant> = emptyList(),
        settings: EnforcementSettings = EnforcementSettings(),
        clockState: ClockState? = null,
    ): Harness {
        val store = FakeStore(
            settingsValue = settings,
            policyValues = policies.toMutableList(),
            ledgerValue = DayLedger(day, buckets, grants, emptyList()),
            clock = clockState,
        )
        val clock = FakeClock(baseReading)
        return Harness(EnforcementCoordinator(store, clock), store, clock)
    }

    private fun bucket(minutes: Int, startMinute: Long = 0) = UsageBucket(
        packageName = social,
        dayKey = day,
        bucketStartWallMillis = TimeUnit.MINUTES.toMillis(startMinute),
        bucketEndWallMillis = TimeUnit.MINUTES.toMillis(startMinute + minutes),
        foregroundMillis = TimeUnit.MINUTES.toMillis(minutes.toLong()),
        launchCount = 1,
    )

    @Test
    fun `redeem writes the grant and the refreshed snapshot shows the minutes`() {
        val h = coordinator(policies = listOf(appPolicy(pkg = social, baseMinutes = 0)))

        val result = kotlinx.coroutines.runBlocking { h.coordinator.redeem(completionOf("c1", 15)) }

        val granted = assertIs<RedeemResult.Granted>(result)
        assertEquals(15, granted.grant.minutes)
        assertEquals(1, h.store.recordedGrants.size)
        assertEquals(15, granted.snapshot.status.statusFor(social)?.earnedMinutes)
        assertTrue(h.store.events.any { it.detail?.contains("15 min") == true })
    }

    @Test
    fun `a completion the database already has is refused even when the ledger pre-check passes`() {
        // The ledger is built from a snapshot without the grant, but the store's unique index wins.
        val h = coordinator(policies = listOf(appPolicy(pkg = social, baseMinutes = 0)))
        h.store.rejectDuplicate = true

        val first = kotlinx.coroutines.runBlocking { h.coordinator.redeem(completionOf("c1", 15)) }
        assertIs<RedeemResult.Granted>(first)

        // Wipe the ledger the pre-check reads, so only the storage constraint can stop the payout.
        h.store.ledgerValue = DayLedger(day, emptyList(), emptyList(), emptyList())
        val second = kotlinx.coroutines.runBlocking { h.coordinator.redeem(completionOf("c1", 15)) }
        val refused = assertIs<RedeemResult.Refused>(second)
        assertEquals(GrantRejection.DUPLICATE_CLAIM, refused.decision.reason)
        assertEquals(1, h.store.recordedGrants.size)
    }

    @Test
    fun `a clock jump forward pins the day and stops payouts`() {
        val initial = DayAdvanceGuard(dayStartHour = 4).initialize(baseReading)
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 0)),
            clockState = initial,
        )
        // A day of wall time passes while real time moves by a minute: the classic reset attempt.
        h.clock.reading = baseReading.copy(
            wallMillis = baseReading.wallMillis + TimeUnit.DAYS.toMillis(1),
            elapsedRealtimeMillis = baseReading.elapsedRealtimeMillis + TimeUnit.MINUTES.toMillis(1),
        )

        val snapshot = kotlinx.coroutines.runBlocking { h.coordinator.snapshot() }
        assertEquals(day, snapshot.dayKey)
        assertTrue(snapshot.clockSuspect)

        val refused = assertIs<RedeemResult.Refused>(
            kotlinx.coroutines.runBlocking { h.coordinator.redeem(completionOf("c1", 15)) }
        )
        assertEquals(GrantRejection.CLOCK_SUSPECT, refused.decision.reason)
        assertTrue(h.store.events.any { it.type == EnforcementEventType.CLOCK_FORWARD_JUMP })
    }

    @Test
    fun `grace adds minutes and burns one of the daily uses`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 0, graceMinutes = 5, graceUsesPerDay = 2)),
            buckets = listOf(bucket(30)),
        )

        val result = kotlinx.coroutines.runBlocking { h.coordinator.takeGrace(social) }

        val granted = assertIs<GraceResult.Granted>(result)
        assertEquals(5, granted.use.minutes)
        assertEquals(1, granted.snapshot.status.statusFor(social)?.graceUsesRemaining)
        assertEquals(1, h.store.recordedGrace.size)
    }

    @Test
    fun `an exhausted app in block mode gets the wall`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 10, graceMinutes = 0, graceUsesPerDay = 0)),
            buckets = listOf(bucket(20)),
        )

        val verdict = kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) }

        val intervene = assertIs<EnforcementVerdict.Intervene>(verdict)
        assertEquals(InterventionReason.ALLOWANCE_SPENT, intervene.context.reason)
    }

    @Test
    fun `notify mode nudges instead of covering the screen`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 10, graceMinutes = 0, graceUsesPerDay = 0)),
            buckets = listOf(bucket(20)),
            settings = EnforcementSettings(intervention = InterventionMode.NOTIFY),
        )

        assertIs<EnforcementVerdict.Nudge>(kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) })
    }

    @Test
    fun `intervention off leaves the app alone but the ledger still counts`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 10, graceMinutes = 0, graceUsesPerDay = 0)),
            buckets = listOf(bucket(20)),
            settings = EnforcementSettings(intervention = InterventionMode.OFF),
        )

        val snapshot = kotlinx.coroutines.runBlocking { h.coordinator.snapshot() }
        assertEquals(20, snapshot.status.statusFor(social)?.consumedMinutes)
        assertEquals(EnforcementVerdict.Allow, kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) })
    }

    @Test
    fun `an essential app is never intervened however much it is used`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 1, isEssential = true)),
            buckets = listOf(bucket(120)),
        )

        assertEquals(EnforcementVerdict.Allow, kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) })
    }

    @Test
    fun `a scheduled lockout blocks even a fresh allowance`() {
        val local = java.time.Instant.ofEpochMilli(baseReading.wallMillis).atZone(java.time.ZoneId.of("UTC"))
        val nowMinute = MinuteOfDay(local.hour * 60 + local.minute)
        val lockout = ScheduledLockout(
            start = MinuteOfDay(maxOf(0, nowMinute.minute - 30)),
            end = MinuteOfDay(minOf(1439, nowMinute.minute + 30)),
            daysOfWeek = setOf(local.dayOfWeek.value),
            label = "Sleep",
        )
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 60)),
            settings = EnforcementSettings(lockouts = listOf(lockout)),
        )

        val verdict = assertIs<EnforcementVerdict.Intervene>(kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) })
        assertEquals(InterventionReason.SCHEDULED_LOCKOUT, verdict.context.reason)
        assertEquals("Sleep", verdict.context.lockoutLabel)
    }

    @Test
    fun `a nearly spent allowance counts down rather than blocking`() {
        val h = coordinator(
            policies = listOf(appPolicy(pkg = social, baseMinutes = 10)),
            buckets = listOf(bucket(9)),
        )

        val verdict = assertIs<EnforcementVerdict.Countdown>(kotlinx.coroutines.runBlocking { h.coordinator.verdictFor(social) })
        assertEquals(1, verdict.remainingMinutes)
    }

    @Test
    fun `an unknown package is unmanaged and always allowed`() {
        val h = coordinator(policies = listOf(appPolicy(pkg = social)))

        assertEquals(EnforcementVerdict.Allow, kotlinx.coroutines.runBlocking { h.coordinator.verdictFor("com.other.app") })
    }

    private class FakeClock(var reading: TimeReading) : ReclaimClock {
        override fun now(): TimeReading = reading
    }

    private class FakeStore(
        var settingsValue: EnforcementSettings,
        val policyValues: MutableList<AppPolicy>,
        var ledgerValue: DayLedger,
        var clock: ClockState?,
    ) : EnforcementStore {
        val recordedGrants = mutableListOf<AllowanceGrant>()
        val recordedGrace = mutableListOf<com.reclaim.core.domain.model.GraceUse>()
        val events = mutableListOf<EnforcementEvent>()
        var rejectDuplicate = false

        override suspend fun settings(): EnforcementSettings = settingsValue
        override suspend fun saveSettings(settings: EnforcementSettings) {
            settingsValue = settings
        }

        override suspend fun policies(): List<AppPolicy> = policyValues
        override suspend fun policy(packageName: String): AppPolicy? = policyValues.firstOrNull { it.packageName == packageName }
        override suspend fun savePolicy(policy: AppPolicy) {
            policyValues.removeAll { it.packageName == policy.packageName }
            policyValues += policy
        }

        override suspend fun clockState(): ClockState? = clock
        override suspend fun saveClockState(state: ClockState) {
            clock = state
        }

        override suspend fun dayLedger(dayKey: DayKey): DayLedger =
            if (dayKey == ledgerValue.dayKey) ledgerValue else DayLedger(dayKey, emptyList(), emptyList(), emptyList())

        override suspend fun recordBuckets(buckets: List<UsageBucket>) {
            ledgerValue = ledgerValue.copy(buckets = ledgerValue.buckets + buckets)
        }

        override suspend fun recordGrant(grant: AllowanceGrant): Boolean {
            if (rejectDuplicate && recordedGrants.any { it.completionId == grant.completionId }) return false
            recordedGrants += grant
            ledgerValue = ledgerValue.copy(grants = ledgerValue.grants + grant)
            return true
        }

        override suspend fun recordGraceUse(use: com.reclaim.core.domain.model.GraceUse) {
            recordedGrace += use
            ledgerValue = ledgerValue.copy(graceUses = ledgerValue.graceUses + use)
        }

        override suspend fun logEvent(event: EnforcementEvent) {
            events += event
        }

        override fun recentEvents(limit: Int) = kotlinx.coroutines.flow.flowOf(events.takeLast(limit))

        override suspend fun pruneHistory(oldestDayKey: DayKey) = Unit
    }
}
