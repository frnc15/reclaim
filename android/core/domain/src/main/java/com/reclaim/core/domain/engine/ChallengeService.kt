package com.reclaim.core.domain.engine

import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.AccessState
import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.AttemptOutcome
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeAnswer
import com.reclaim.core.domain.model.ChallengeAttempt
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeCompletion
import com.reclaim.core.domain.model.ChallengeContent
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.repository.ChallengeRepository
import java.util.UUID

/**
 * What the earn screen shows: the offers, and the reason there are none when there are none.
 *
 * The blocked case is a first-class field rather than an empty list because "you have earned the daily
 * maximum" and "the bank is exhausted" look identical to a user if all they get is a blank screen — and
 * both are the ledger working as intended, not a failure to load.
 */
data class EarnBoard(
    val target: GrantTarget,
    val offers: List<ChallengeOffer>,
    val blocked: OfferResult.Blocked?,
    val headroomMinutes: Int,
    val earnedTodayMinutes: Int,
    val capMinutes: Int,
    val attemptsToday: Int,
    val passedToday: Int,
    val minutesFromChallengesToday: Int,
)

sealed interface Submission {
    data class Passed(val attempt: ChallengeAttempt, val minutes: Int, val snapshot: EnforcementSnapshot) : Submission

    /** Graded as not done. No minutes, and the reason is shown rather than only logged. */
    data class Failed(val attempt: ChallengeAttempt, val verdict: EvaluationVerdict.Failed) : Submission

    /** Graded as done, but the ledger would not pay: cap, cooldown, duplicate, or suspect clock. */
    data class Refused(val attempt: ChallengeAttempt, val rejection: GrantRejection, val detail: String) : Submission
}

/**
 * The path from "I finished this" to "the app is open again", in one place.
 *
 * Grading, the ledger's caps, and the attempt history all have to agree, so they are sequenced here rather
 * than repeated in each caller. Every outcome writes a row, including the ones that pay nothing: a
 * challenge refused by a cap is still something the user did, and the reports are wrong without it.
 */
class ChallengeService(
    private val coordinator: EnforcementCoordinator,
    private val repository: ChallengeRepository,
    private val catalogue: ChallengeCatalogue,
    private val clock: ReclaimClock,
    private val evaluator: ChallengeEvaluator = ChallengeEvaluator(),
    private val selector: ChallengeSelector = ChallengeSelector(),
) {

    suspend fun boardFor(target: GrantTarget): EarnBoard {
        val snap = coordinator.snapshot()
        val status = if (target is GrantTarget.App) snap.status.statusFor(target.packageName) else poolStatus(snap)
        val policy = (target as? GrantTarget.App)
            ?.let { app -> snap.policies.firstOrNull { it.packageName == app.packageName } }
        val perAppHeadroom = policy
            ?.let { (it.maxEarnedMinutes - (status?.earnedMinutes ?: 0)).coerceAtLeast(0) }
            ?: Int.MAX_VALUE
        val globalHeadroom = (snap.settings.maxEarnedMinutesPerDay - snap.status.totalEarnedMinutes).coerceAtLeast(0)
        val headroom = minOf(perAppHeadroom, globalHeadroom)

        val attempts = repository.attemptsOnDay(snap.dayKey)
        val passed = attempts.filter { it.outcome == AttemptOutcome.PASSED }
        val bank = catalogue.forDay(snap.dayKey)
        val result = selector.offers(
            catalogue = bank,
            status = status,
            headroomMinutes = headroom,
            minGrantMinutes = snap.settings.minGrantMinutes,
            // Paid ones are spent; wrong-answered multiple choice is spent too, because the failure screen
            // shows the right answer and re-offering it would be paying for a memory test.
            retiredToday = repository.completedIdsOnDay(snap.dayKey) + answerRevealedFailures(bank, attempts),
        )
        return when (result) {
            is OfferResult.Blocked -> EarnBoard(
                target, emptyList(), result, headroom, snap.status.totalEarnedMinutes,
                snap.settings.maxEarnedMinutesPerDay, attempts.size, passed.size, passed.sumOf { it.grantedMinutes },
            )

            is OfferResult.Ready -> EarnBoard(
                target, result.items, null, result.headroomMinutes, snap.status.totalEarnedMinutes,
                snap.settings.maxEarnedMinutesPerDay, attempts.size, passed.size, passed.sumOf { it.grantedMinutes },
            )
        }
    }

    /**
     * Grades, pays, and remembers — in that order.
     *
     * The completion id is minted before grading and never reused, so a crash between writing the attempt
     * and awarding the grant cannot make the same challenge claimable twice: the ledger's unique index on
     * completion id is the backstop, not this function.
     */
    suspend fun submit(
        challenge: Challenge,
        target: GrantTarget,
        startedAtElapsedMillis: Long,
        answer: ChallengeAnswer?,
    ): Submission {
        val snap = coordinator.snapshot()
        val finished = clock.now()
        val started = startedReading(snap.reading, finished, startedAtElapsedMillis)
        val attemptId = "attempt:${UUID.randomUUID()}"
        val verdict = evaluator.evaluate(challenge, answer, started, finished)
        val elapsedSeconds = ((finished.elapsedRealtimeMillis - startedAtElapsedMillis) / 1000).coerceAtLeast(0)
        val attempt = ChallengeAttempt(
            attemptId = attemptId,
            challengeId = challenge.id,
            dayKey = snap.dayKey,
            category = challenge.category,
            difficulty = challenge.difficulty,
            outcome = if (verdict is EvaluationVerdict.Passed) AttemptOutcome.PASSED else AttemptOutcome.FAILED,
            targetKey = target.key,
            requestedMinutes = challenge.rewardMinutes,
            grantedMinutes = 0,
            startedAtWallMillis = started.wallMillis,
            startedAtElapsedMillis = started.elapsedRealtimeMillis,
            finishedAtWallMillis = finished.wallMillis,
            finishedAtElapsedMillis = finished.elapsedRealtimeMillis,
            detail = describe(answer, elapsedSeconds),
        )

        if (verdict is EvaluationVerdict.Failed) {
            repository.record(attempt)
            return Submission.Failed(attempt, verdict)
        }

        return when (val result = coordinator.redeem(
            ChallengeCompletion(
                completionId = "chal:$attemptId",
                challengeId = challenge.id,
                category = challenge.category,
                rewardMinutes = challenge.rewardMinutes,
                target = target,
                completedAtWallMillis = finished.wallMillis,
                completedAtElapsedMillis = finished.elapsedRealtimeMillis,
            )
        )) {
            is RedeemResult.Granted -> {
                val paid = attempt.copy(grantedMinutes = result.grant.minutes)
                repository.record(paid)
                Submission.Passed(paid, result.grant.minutes, result.snapshot)
            }

            // Done work that the cap refused keeps a PASSED outcome with zero minutes: the user earned it,
            // the day's ceiling is what stopped paying.
            is RedeemResult.Refused -> {
                repository.record(attempt)
                Submission.Refused(attempt, result.decision.reason, result.decision.reason.explain())
            }
        }
    }

    /** Opened and left is still history, which is what makes "3 abandoned" a useful report line. */
    suspend fun recordAbandoned(challenge: Challenge, target: GrantTarget, startedAtElapsedMillis: Long) {
        val snap = coordinator.snapshot()
        val now = clock.now()
        repository.record(
            ChallengeAttempt(
                attemptId = "attempt:${UUID.randomUUID()}",
                challengeId = challenge.id,
                dayKey = snap.dayKey,
                category = challenge.category,
                difficulty = challenge.difficulty,
                outcome = AttemptOutcome.ABANDONED,
                targetKey = target.key,
                requestedMinutes = challenge.rewardMinutes,
                grantedMinutes = 0,
                startedAtWallMillis = snap.reading.wallMillis,
                startedAtElapsedMillis = startedAtElapsedMillis,
                finishedAtWallMillis = now.wallMillis,
                finishedAtElapsedMillis = now.elapsedRealtimeMillis,
                detail = "left after ${((now.elapsedRealtimeMillis - startedAtElapsedMillis) / 60_000).coerceAtLeast(0)}min",
            )
        )
    }

    /**
     * The pool has no per-app row, so it borrows the shape the selector expects.
     *
     * Nothing about the shared bank is limited by an individual app's cap or cooldown — only the global
     * daily cap, a lockout and the clock apply to it, which is what this derived status says.
     */
    private fun poolStatus(snap: EnforcementSnapshot) = AppAllowanceStatus(
        packageName = GrantTarget.POOL_KEY,
        dayKey = snap.dayKey,
        state = AccessState.AVAILABLE,
        baseMinutes = 0,
        earnedMinutes = snap.status.poolMinutesGranted,
        graceMinutesUsed = 0,
        poolMinutesAllocated = 0,
        entitlementMinutes = snap.status.poolMinutesGranted,
        consumedMinutes = 0,
        remainingMinutes = snap.status.poolMinutesRemaining,
        sharedMinutesAvailable = snap.status.poolMinutesRemaining,
        overrunMinutes = 0,
        isRunningLow = false,
        graceUsesRemaining = 0,
        canEarnMore = snap.clockSuspect.not() && snap.status.activeLockoutLabel == null &&
            snap.status.totalEarnedMinutes < snap.settings.maxEarnedMinutesPerDay,
        earnBlockedBy = when {
            snap.clockSuspect -> EarnLimit.CLOCK_SUSPECT
            snap.status.activeLockoutLabel != null -> EarnLimit.LOCKED_OUT
            snap.status.totalEarnedMinutes >= snap.settings.maxEarnedMinutesPerDay -> EarnLimit.GLOBAL_DAILY_CAP
            else -> EarnLimit.NONE
        },
        nextGrantAvailableAtElapsedMillis = null,
    )

    /** Reconstructs when the challenge opened from the monotonic instant the runner recorded. */
    private fun startedReading(
        atSnapshot: TimeReading,
        finished: TimeReading,
        startedAtElapsedMillis: Long,
    ): TimeReading = TimeReading(
        wallMillis = atSnapshot.wallMillis - (finished.elapsedRealtimeMillis - startedAtElapsedMillis),
        elapsedRealtimeMillis = startedAtElapsedMillis,
        zoneId = atSnapshot.zoneId,
    )

    private fun describe(answer: ChallengeAnswer?, elapsedSeconds: Long): String = when (answer) {
        null -> "opened, never answered (${elapsedSeconds}s)"
        is ChallengeAnswer.Choice -> "chose option ${answer.selectedIndex + 1} in ${elapsedSeconds}s"
        is ChallengeAnswer.Written ->
            "${ChallengeEvaluator.wordCount(answer.text)} words, " +
                "${answer.criteriaMet.count { it }} of ${answer.criteriaMet.size} criteria in ${elapsedSeconds}s"

        is ChallengeAnswer.Timed -> "${elapsedSeconds}s elapsed, attested=${answer.attested}"
    }
}

/**
 * Questions that revealed their answer and so may not be offered again today.
 *
 * Only exact-choice work retires on a wrong answer. A written task that came up short or a timer that was
 * stopped early proved nothing about what the user knows, and making someone walk another 20 minutes
 * because a countdown was misread would be punishing an accident.
 */
fun answerRevealedFailures(bank: List<Challenge>, attempts: List<ChallengeAttempt>): Set<String> =
    attempts.filter { it.outcome == AttemptOutcome.FAILED }
        .filter { attempt ->
            bank.firstOrNull { it.id == attempt.challengeId }?.content is ChallengeContent.MultipleChoice
        }
        .map { it.challengeId }
        .toSet()

/**
 * What each earning limit means, in the words the wall and the earn screen both show.
 *
 * One copy of these sentences exists on purpose: a user who is told "cooldown" on one screen and "too soon
 * after the last grant" on another learns to distrust both.
 */
fun EarnLimit.explain(): String = when (this) {
    EarnLimit.COOLDOWN -> "A grant just landed. The next one unlocks after the cooldown."
    EarnLimit.CLOCK_SUSPECT -> "Earning is paused while the clock looks edited."
    EarnLimit.LOCKED_OUT -> "Scheduled lockouts cannot be bought out — that window is yours by design."
    EarnLimit.PER_APP_CAP ->
        "This app has taken all the minutes it is allowed to earn today. Its limit lives under " +
            "Managed apps > Extra from challenges, where it can be raised or deliberately set to zero."
    EarnLimit.GLOBAL_DAILY_CAP ->
        "Today's earning cap is spent for every app. Under Day rules it is called " +
            "\"Maximum minutes earnable per day\", and it resets with the new day either way."
    EarnLimit.ESSENTIAL -> "Essential apps are never blocked, so there is nothing to earn."
    EarnLimit.NOT_MANAGED -> "This app is not restricted, so there is nothing to earn."
    EarnLimit.NONE -> "Earning is unavailable."
}

/** Plain-language refusals, because "GLOBAL_DAILY_CAP_REACHED" is not a sentence anyone should decode. */
fun GrantRejection.explain(): String = when (this) {
    GrantRejection.DUPLICATE_CLAIM -> "That one has already been paid for today."
    GrantRejection.COOLDOWN_ACTIVE -> "Too soon after the last grant — the cooldown has to run out first."
    GrantRejection.PER_APP_CAP_REACHED -> "This app has taken all the minutes it may earn today."
    GrantRejection.GLOBAL_DAILY_CAP_REACHED -> "Today's earning cap is spent. It resets with the new day."
    GrantRejection.REWARD_BELOW_MINIMUM -> "What was left of the cap fell under the minimum grant, so it was not worth your time."
    GrantRejection.LOCKED_OUT_WINDOW -> "A scheduled lockout cannot be bought out. That window is your own rule."
    GrantRejection.NOT_MANAGED -> "That app is not restricted, so there is nothing to extend."
    GrantRejection.ESSENTIAL_APP -> "Essential apps are never blocked."
    GrantRejection.CLOCK_SUSPECT -> "Earning is paused while the device clock looks edited."
    GrantRejection.TARGET_HAS_NO_MANAGED_APPS -> "No app is restricted right now, so shared minutes have nowhere to go."
}

/** Category labels, kept next to the enum so a new category cannot be forgotten by the UI. */
fun ChallengeCategory.label(): String = when (this) {
    ChallengeCategory.PROGRAMMING -> "Programming"
    ChallengeCategory.KNOWLEDGE -> "Knowledge"
    ChallengeCategory.PRODUCTIVITY -> "Productivity"
    ChallengeCategory.PHYSICAL_OFFLINE -> "Physical & offline"
    ChallengeCategory.CREATIVE -> "Creative"
}
