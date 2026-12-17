package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AccessState
import com.reclaim.core.domain.model.AllowanceGrant
import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayLedger
import com.reclaim.core.domain.model.EnforcementSettings
import com.reclaim.core.domain.model.ExhaustionReason
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.GraceUse
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.MinuteOfDay
import com.reclaim.core.domain.model.ScheduledLockout
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class AllowanceLedgerTest {

    private val ledger = AllowanceLedger()
    private val social = "com.example.social"
    private val policy = appPolicy(pkg = social)
    private val settings = settingsOf()

    private fun statusOf(
        consumedMinutes: Int,
        grants: List<AllowanceGrant> = emptyList(),
        graceUses: List<GraceUse> = emptyList(),
        policy: AppPolicy = this.policy,
        settings: EnforcementSettings = this.settings,
        now: TimeReading = reading(),
        clockSuspect: Boolean = false,
    ): AppAllowanceStatus = ledger.dayStatus(
        policies = listOf(policy),
        settings = settings,
        day = ledgerOf(
            buckets = listOf(minutesUsed(policy.packageName, consumedMinutes)),
            grants = grants,
            graceUses = graceUses,
        ),
        now = now,
        clockSuspect = clockSuspect,
    ).statusFor(policy.packageName)!!

    private fun readingAt(hour: Int, minute: Int, dayOfWeekHint: LocalDateTime = LocalDateTime.of(2026, 12, 16, hour, minute)) =
        TimeReading(
            wallMillis = dayOfWeekHint.toInstant(ZoneOffset.UTC).toEpochMilli(),
            elapsedRealtimeMillis = TimeUnit.HOURS.toMillis(5),
            zoneId = "UTC",
        )

    @Test
    fun `fresh day starts with the full base allowance`() {
        val status = statusOf(consumedMinutes = 0)
        assertEquals(AccessState.AVAILABLE, status.state)
        assertEquals(45, status.remainingMinutes)
        assertEquals(0, status.overrunMinutes)
        assertTrue(status.canEarnMore)
        assertNull(status.exhaustionReason)
    }

    @Test
    fun `spending exactly the base allowance exhausts it`() {
        val status = statusOf(consumedMinutes = 45)
        assertEquals(AccessState.EXHAUSTED, status.state)
        assertEquals(0, status.remainingMinutes)
        assertEquals(ExhaustionReason.ALLOWANCE_SPENT, status.exhaustionReason)
    }

    @Test
    fun `partial minutes round up so seconds cannot be shaved off`() {
        val day = ledgerOf(
            buckets = listOf(minutesUsed(social, 0).copy(foregroundMillis = TimeUnit.MINUTES.toMillis(44) + 30_000)),
        )
        val status = ledger.dayStatus(listOf(policy), settings, day, reading()).statusFor(social)!!
        assertEquals(45, status.consumedMinutes)
        assertEquals(AccessState.EXHAUSTED, status.state)
    }

    @Test
    fun `a grant extends the allowance by exactly its minutes`() {
        val status = statusOf(
            consumedMinutes = 45,
            grants = listOf(grantOf(GrantTarget.App(social).key, minutes = 15, completionId = "c1")),
        )
        assertEquals(AccessState.AVAILABLE, status.state)
        assertEquals(15, status.remainingMinutes)
        assertEquals(15, status.earnedMinutes)
        assertEquals(60, status.entitlementMinutes)
    }

    @Test
    fun `running low is flagged before exhaustion`() {
        val status = statusOf(consumedMinutes = 44)
        assertEquals(AccessState.AVAILABLE, status.state)
        assertTrue(status.isRunningLow)
    }

    @Test
    fun `an unmanaged app is never restricted or offered earning`() {
        val status = statusOf(consumedMinutes = 600, policy = appPolicy(pkg = social, isManaged = false))
        assertEquals(AccessState.UNMANAGED, status.state)
        assertEquals(EarnLimit.NOT_MANAGED, status.earnBlockedBy)
        assertFalse(status.canEarnMore)
    }

    @Test
    fun `an essential app stays open no matter the numbers`() {
        val status = statusOf(consumedMinutes = 600, policy = appPolicy(pkg = social, isEssential = true))
        assertEquals(AccessState.ESSENTIAL, status.state)
        assertFalse(status.isBlocked)
    }

    @Test
    fun `grace minutes extend entitlement and consume a use`() {
        val status = statusOf(consumedMinutes = 46, graceUses = listOf(graceOf(social, minutes = 3, id = "g1")))
        assertEquals(AccessState.AVAILABLE, status.state)
        assertEquals(2, status.remainingMinutes)
        assertEquals(1, status.graceUsesRemaining)
    }

    @Test
    fun `the aggregate entertainment cap exhausts an app that still has its own minutes`() {
        val status = statusOf(consumedMinutes = 20, settings = settingsOf(entertainmentCapMinutesPerDay = 15))
        assertEquals(AccessState.EXHAUSTED, status.state)
        assertEquals(ExhaustionReason.ENTERTAINMENT_CAP, status.exhaustionReason)
        assertTrue(status.isBlocked)
    }

    @Test
    fun `productive usage does not draw on the entertainment cap`() {
        val productive = appPolicy(pkg = "com.example.ide", category = AppCategory.PRODUCTIVE, baseMinutes = 600)
        val day = ledgerOf(buckets = listOf(minutesUsed(productive.packageName, 300)))
        val status = ledger
            .dayStatus(listOf(productive), settingsOf(entertainmentCapMinutesPerDay = 15), day, reading())
        val appStatus = status.statusFor(productive.packageName)!!
        assertEquals(AccessState.AVAILABLE, appStatus.state)
        assertEquals(0, status.entertainmentPoolConsumedMinutes)
    }

    @Test
    fun `a scheduled lockout overrides remaining minutes and blocks earning`() {
        // 2026-12-16 is a Wednesday, so a Monday-to-Friday 22:00-07:00 window is active at 23:00.
        val locked = settingsOf().copy(
            lockouts = listOf(ScheduledLockout(MinuteOfDay.of(22), MinuteOfDay.of(7), setOf(3), "Sleep")),
        )
        val status = statusOf(consumedMinutes = 0, settings = locked, now = readingAt(23, 0))
        assertEquals(AccessState.LOCKED_OUT, status.state)
        assertEquals(EarnLimit.LOCKED_OUT, status.earnBlockedBy)
        assertTrue(status.isBlocked)
    }

    @Test
    fun `a wrap-around lockout covers the morning after`() {
        val lockout = ScheduledLockout(MinuteOfDay.of(22), MinuteOfDay.of(7), setOf(3), "Sleep")
        assertTrue(lockout.isActiveAt(MinuteOfDay.of(23), dayOfWeek = 3))
        assertTrue(lockout.isActiveAt(MinuteOfDay.of(6), dayOfWeek = 4))
        assertFalse(lockout.isActiveAt(MinuteOfDay.of(8), dayOfWeek = 4))
        assertFalse(lockout.isActiveAt(MinuteOfDay.of(23), dayOfWeek = 5))
    }

    @Test
    fun `clock suspicion freezes earning`() {
        val status = statusOf(consumedMinutes = 45, clockSuspect = true)
        assertEquals(EarnLimit.CLOCK_SUSPECT, status.earnBlockedBy)
        assertFalse(status.canEarnMore)
    }

    @Test
    fun `minutes earned today count against the per-app ceiling`() {
        val day = ledgerOf(
            buckets = listOf(minutesUsed(social, 45)),
            grants = listOf(grantOf(GrantTarget.App(social).key, minutes = 45, completionId = "c1")),
        )
        val decision = ledger.redeem(
            completion = completionOf("c2", minutes = 15),
            policies = listOf(policy),
            settings = settings,
            day = day,
            now = reading(),
        )
        assertTrue(decision is GrantDecision.Rejected)
        assertEquals(GrantRejection.PER_APP_CAP_REACHED, (decision as GrantDecision.Rejected).reason)
    }

    @Test
    fun `the global daily ceiling outranks the per-app ceiling`() {
        val other = appPolicy(pkg = "com.example.other")
        val day = ledgerOf(
            grants = listOf(grantOf(GrantTarget.App(other.packageName).key, minutes = 60, completionId = "c1")),
        )
        val decision = ledger.redeem(
            completion = completionOf("c2", minutes = 15),
            policies = listOf(policy, other),
            settings = settingsOf(maxEarnedMinutesPerDay = 60),
            day = day,
            now = reading(),
        )
        assertEquals(GrantRejection.GLOBAL_DAILY_CAP_REACHED, (decision as GrantDecision.Rejected).reason)
    }

    @Test
    fun `a reward that only partly fits is trimmed rather than refused`() {
        val day = ledgerOf(grants = listOf(grantOf(GrantTarget.App(social).key, minutes = 35, completionId = "c1")))
        val decision = ledger.redeem(
            completion = completionOf("c2", minutes = 20),
            policies = listOf(policy),
            settings = settings,
            day = day,
            now = reading(),
        )
        assertTrue(decision is GrantDecision.Approved)
        assertEquals(10, (decision as GrantDecision.Approved).grantMinutes)
        assertTrue(decision.trimmedFromRequested)
    }

    @Test
    fun `a trimmed reward below the minimum is refused`() {
        val tight = appPolicy(pkg = social, maxEarnedMinutes = 45)
        val day = ledgerOf(grants = listOf(grantOf(GrantTarget.App(social).key, minutes = 43, completionId = "c1")))
        val decision = ledger.redeem(
            completion = completionOf("c2", minutes = 20),
            policies = listOf(tight),
            settings = settings,
            day = day,
            now = reading(),
        )
        assertEquals(GrantRejection.PER_APP_CAP_REACHED, (decision as GrantDecision.Rejected).reason)
    }

    @Test
    fun `a reward smaller than the minimum is refused even with headroom`() {
        val decision = ledger.redeem(
            completion = completionOf("c1", minutes = 3),
            policies = listOf(policy),
            settings = settings,
            day = ledgerOf(),
            now = reading(),
        )
        assertEquals(GrantRejection.REWARD_BELOW_MINIMUM, (decision as GrantDecision.Rejected).reason)
    }

    @Test
    fun `the same completion cannot be claimed twice`() {
        val day = ledgerOf(grants = listOf(grantOf(GrantTarget.App(social).key, minutes = 15, completionId = "c1")))
        val decision = ledger.redeem(
            completion = completionOf("c1", minutes = 15),
            policies = listOf(policy),
            settings = settings,
            day = day,
            now = reading(),
        )
        assertEquals(GrantRejection.DUPLICATE_CLAIM, (decision as GrantDecision.Rejected).reason)
    }

    @Test
    fun `cooldown spaces grants using monotonic time`() {
        val now = reading(elapsedSeconds = TimeUnit.HOURS.toSeconds(10))
        val day = ledgerOf(
            grants = listOf(
                grantOf(
                    GrantTarget.App(social).key,
                    minutes = 10,
                    completionId = "c1",
                    awardedAtElapsedMillis = now.elapsedRealtimeMillis - TimeUnit.MINUTES.toMillis(5),
                ),
            ),
        )
        val decision = ledger.redeem(
            completion = completionOf("c2", minutes = 15),
            policies = listOf(policy),
            settings = settings,
            day = day,
            now = now,
        )
        assertTrue(decision is GrantDecision.Rejected)
        assertEquals(GrantRejection.COOLDOWN_ACTIVE, (decision as GrantDecision.Rejected).reason)
        assertEquals(now.elapsedRealtimeMillis + TimeUnit.MINUTES.toMillis(5), decision.availableInElapsedMillis)
    }

    @Test
    fun `grant minutes never exceed what the ledger approved`() {
        val day = ledgerOf()
        val decision = ledger.redeem(
            completion = completionOf("c1", minutes = 15),
            policies = listOf(policy),
            settings = settings,
            day = day,
            now = reading(),
        ) as GrantDecision.Approved
        val grant = ledger.buildGrant(completionOf("c1", minutes = 15), decision, day, reading())
        assertEquals("grant:c1", grant.id)
        assertEquals(15, grant.minutes)
        assertEquals(TEST_DAY, grant.dayKey)
    }

    @Test
    fun `grace runs out and refuses a third use`() {
        val twoUsed = ledgerOf(graceUses = listOf(graceOf(social, 3, "g1"), graceOf(social, 3, "g2")))
        val exhausted = ledger.requestGrace(policy, settings, twoUsed, reading())
        assertTrue(exhausted is GraceDecision.Rejected)

        val oneUsed = ledgerOf(graceUses = listOf(graceOf(social, 3, "g1")))
        val granted = ledger.requestGrace(policy, settings, oneUsed, reading()) as GraceDecision.Approved
        assertEquals(3, granted.minutes)
        assertEquals(0, granted.usesRemaining)
    }

    @Test
    fun `grace is unavailable during a lockout`() {
        val locked = settingsOf().copy(
            lockouts = listOf(ScheduledLockout(MinuteOfDay.of(22), MinuteOfDay.of(7), setOf(3), "Sleep")),
        )
        val decision = ledger.requestGrace(policy, locked, ledgerOf(), readingAt(23, 0))
        assertEquals(GrantRejection.LOCKED_OUT_WINDOW, (decision as GraceDecision.Rejected).reason)
    }

    @Test
    fun `pool minutes go to whichever app ran out first`() {
        val a = appPolicy(pkg = "com.example.a", baseMinutes = 10)
        val b = appPolicy(pkg = "com.example.b", baseMinutes = 10)
        val day = DayLedger(
            dayKey = TEST_DAY,
            buckets = listOf(
                minutesUsed("com.example.a", 20, startAtMinute = 0),
                minutesUsed("com.example.b", 20, startAtMinute = 100),
            ),
            grants = listOf(grantOf(GrantTarget.POOL_KEY, minutes = 15, completionId = "c1")),
            graceUses = emptyList(),
        )
        val status = ledger.dayStatus(listOf(a, b), settings, day, reading())

        val statusA = status.statusFor("com.example.a")!!
        val statusB = status.statusFor("com.example.b")!!
        assertEquals(10, statusA.poolMinutesAllocated)
        assertEquals(5, statusB.poolMinutesAllocated)
        assertEquals(AccessState.EXHAUSTED, statusA.state)
        assertEquals(AccessState.EXHAUSTED, statusB.state)
        assertEquals(0, statusA.overrunMinutes)
        assertEquals(5, statusB.overrunMinutes)
        assertEquals(15, status.poolMinutesDrawn)
        assertEquals(0, status.poolMinutesRemaining)
    }

    @Test
    fun `a shared bank that outlasts the demand stays reachable`() {
        val a = appPolicy(pkg = "com.example.a", baseMinutes = 10)
        val b = appPolicy(pkg = "com.example.b", baseMinutes = 10)
        val day = DayLedger(
            dayKey = TEST_DAY,
            buckets = listOf(
                minutesUsed("com.example.a", 20, startAtMinute = 0),
                minutesUsed("com.example.b", 20, startAtMinute = 100),
            ),
            grants = listOf(grantOf(GrantTarget.POOL_KEY, minutes = 25, completionId = "c1")),
            graceUses = emptyList(),
        )
        val status = ledger.dayStatus(listOf(a, b), settings, day, reading())

        assertEquals(5, status.poolMinutesRemaining)
        assertEquals(AccessState.AVAILABLE, status.statusFor("com.example.a")!!.state)
        assertEquals(5, status.statusFor("com.example.a")!!.sharedMinutesAvailable)
        assertEquals(5, status.statusFor("com.example.b")!!.remainingMinutes)
    }

    @Test
    fun `settings reject an impossible day start hour`() {
        assertFailsWith<IllegalArgumentException> { EnforcementSettings(dayStartHour = 24) }
    }
}
