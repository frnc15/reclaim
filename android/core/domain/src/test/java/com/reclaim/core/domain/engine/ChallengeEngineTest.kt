package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.AccessState
import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.AttemptOutcome
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeAnswer
import com.reclaim.core.domain.model.ChallengeAttempt
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeContent
import com.reclaim.core.domain.model.ChallengeDifficulty
import com.reclaim.core.domain.model.EarnLimit
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.repository.ChallengeSource
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The grader and the offer list, which together decide whether a minute of screen time was paid for.
 *
 * The interesting cases are the attempts that should not pay: a wall-clock jump, a pasted paragraph, a
 * countdown abandoned two seconds early. Each of those has to fail for its own reason, because the reason
 * is what the user sees and what stops the same trick being tried again.
 */
class ChallengeEngineTest {

    private val evaluator = ChallengeEvaluator()
    private val selector = ChallengeSelector()

    private val mcq = Challenge(
        id = "t-choice",
        category = ChallengeCategory.PROGRAMMING,
        difficulty = ChallengeDifficulty.BEGINNER,
        title = "Choice",
        summary = "",
        instructions = "",
        evaluationCriteria = "One option is correct.",
        estimatedMinutes = 2,
        rewardMinutes = 8,
        content = ChallengeContent.MultipleChoice(
            prompt = "Pick one",
            code = "println(1)",
            options = listOf("a", "b", "c", "d"),
            correctIndex = 2,
            explanation = "c",
        ),
    )

    private val essay = Challenge(
        id = "t-written",
        category = ChallengeCategory.CREATIVE,
        difficulty = ChallengeDifficulty.INTERMEDIATE,
        title = "Written",
        summary = "",
        instructions = "",
        evaluationCriteria = "Length plus the checklist.",
        estimatedMinutes = 8,
        rewardMinutes = 12,
        content = ChallengeContent.WrittenTask(
            prompt = "Write it",
            minWords = 12,
            criteria = listOf("one", "two"),
        ),
    )

    private val timer = Challenge(
        id = "t-timed",
        category = ChallengeCategory.PHYSICAL_OFFLINE,
        difficulty = ChallengeDifficulty.BEGINNER,
        title = "Walk",
        summary = "",
        instructions = "",
        evaluationCriteria = "Ten minutes, attested.",
        estimatedMinutes = 10,
        rewardMinutes = 10,
        content = ChallengeContent.TimedTask(minutes = 10, prompt = "Walk", attestation = "I walked"),
    )

    private fun words(count: Int) = (1..count).joinToString(" ") { "word$it" }

    /**
     * Readings are absolute, so a duration is expressed as an offset from one base instant rather than by
     * handing the two ends to separate defaults.
     */
    private val start = reading(elapsedSeconds = BASE_ELAPSED_SECONDS)

    private fun after(seconds: Long) = reading(elapsedSeconds = BASE_ELAPSED_SECONDS + seconds)

    // --- multiple choice ---------------------------------------------------------

    @Test
    fun `choice passes only on the right index`() {
        assertEquals(
            EvaluationVerdict.Passed,
            evaluator.evaluate(mcq, ChallengeAnswer.Choice(2), reading(), reading(elapsedSeconds = 600)),
        )
        val wrong = evaluator.evaluate(mcq, ChallengeAnswer.Choice(0), reading(), reading(elapsedSeconds = 600))
        assertTrue(wrong is EvaluationVerdict.Failed && wrong.reason == EvaluationFailure.WRONG_ANSWER)
    }

    @Test
    fun `choice rejects an index outside the options`() {
        val verdict = evaluator.evaluate(mcq, ChallengeAnswer.Choice(9), reading(), reading(elapsedSeconds = 600))
        assertTrue(verdict is EvaluationVerdict.Failed && verdict.reason == EvaluationFailure.NO_ANSWER)
    }

    @Test
    fun `a malformed choice can never pay`() {
        val broken = mcq.copy(
            content = (mcq.content as ChallengeContent.MultipleChoice).copy(correctIndex = 77),
        )
        val verdict = evaluator.evaluate(broken, ChallengeAnswer.Choice(1), reading(), reading(elapsedSeconds = 600))
        assertTrue(verdict is EvaluationVerdict.Failed && verdict.reason == EvaluationFailure.MALFORMED)
    }

    // --- written work ------------------------------------------------------------

    @Test
    fun `written work needs the words, the ticks and the time`() {
        val passed = evaluator.evaluate(
            essay,
            ChallengeAnswer.Written(words(20), listOf(true, true)),
            start,
            after(120),
        )
        assertEquals(EvaluationVerdict.Passed, passed)

        val thin = evaluator.evaluate(essay, ChallengeAnswer.Written(words(5), listOf(true, true)), start, after(120))
        assertTrue(thin is EvaluationVerdict.Failed && thin.reason == EvaluationFailure.TOO_FEW_WORDS)

        val unticked = evaluator.evaluate(essay, ChallengeAnswer.Written(words(20), listOf(true, false)), start, after(120))
        assertTrue(unticked is EvaluationVerdict.Failed && unticked.reason == EvaluationFailure.CRITERIA_UNCHECKED)
    }

    /** The anti-paste rule: a paragraph that arrives faster than anyone could type it is not a paragraph. */
    @Test
    fun `written work has to outlast a plausible typing speed`() {
        val verdict = evaluator.evaluate(
            essay,
            ChallengeAnswer.Written(words(400), listOf(true, true)),
            start,
            after(4),
        )
        assertTrue("a pasted wall of text paid out: $verdict", verdict is EvaluationVerdict.Failed)
        assertEquals(EvaluationFailure.RAN_SHORT, (verdict as EvaluationVerdict.Failed).reason)
    }

    @Test
    fun `monotonic clock going backwards voids the attempt`() {
        val verdict = evaluator.evaluate(
            essay,
            ChallengeAnswer.Written(words(40), listOf(true, true)),
            reading(elapsedSeconds = 600),
            reading(elapsedSeconds = 300),
        )
        assertTrue(verdict is EvaluationVerdict.Failed && verdict.reason == EvaluationFailure.CLOCK_ANOMALY)
    }

    // --- timed work --------------------------------------------------------------

    @Test
    fun `timer pays only once the length has actually elapsed`() {
        // 590s is genuinely short; the grader only waves through a couple of seconds of countdown drift.
        val almost = after(10 * 60 - 10)
        val short = evaluator.evaluate(timer, ChallengeAnswer.Timed(true), start, almost)
        assertTrue(short is EvaluationVerdict.Failed && short.reason == EvaluationFailure.RAN_SHORT)

        val done = evaluator.evaluate(timer, ChallengeAnswer.Timed(true), start, after(10 * 60))
        assertEquals(EvaluationVerdict.Passed, done)
    }

    /**
     * The case the whole timing design exists for: the user sets the clock forward two hours and the
     * elapsed-realtime difference is unchanged, so the walk is still not finished.
     */
    @Test
    fun `moving the wall clock forward does not finish a timed task`() {
        val start = reading(wallSeconds = 1_000, elapsedSeconds = 100)
        val jumped = reading(wallSeconds = 1_000 + TimeUnit.HOURS.toSeconds(2), elapsedSeconds = 160)
        val verdict = evaluator.evaluate(timer, ChallengeAnswer.Timed(true), start, jumped)
        assertTrue(
            "a 60s walk paid out after a clock jump: $verdict",
            verdict is EvaluationVerdict.Failed && verdict.reason == EvaluationFailure.RAN_SHORT,
        )
    }

    @Test
    fun `unattested timed work is refused`() {
        val verdict = evaluator.evaluate(
            timer,
            ChallengeAnswer.Timed(false),
            reading(),
            reading(elapsedSeconds = TimeUnit.HOURS.toSeconds(1)),
        )
        assertTrue(verdict is EvaluationVerdict.Failed && verdict.reason == EvaluationFailure.NOT_ATTESTED)
    }

    // --- selector ----------------------------------------------------------------

    private fun status(limit: EarnLimit = EarnLimit.NONE) = AppAllowanceStatus(
        packageName = "com.example.social",
        dayKey = TEST_DAY,
        state = AccessState.EXHAUSTED,
        baseMinutes = 30,
        earnedMinutes = 0,
        graceMinutesUsed = 0,
        poolMinutesAllocated = 0,
        entitlementMinutes = 30,
        consumedMinutes = 30,
        remainingMinutes = 0,
        sharedMinutesAvailable = 0,
        overrunMinutes = 0,
        isRunningLow = false,
        graceUsesRemaining = 0,
        canEarnMore = limit == EarnLimit.NONE,
        earnBlockedBy = limit,
        nextGrantAvailableAtElapsedMillis = null,
    )

    private val pool = listOf(
        mcq,
        essay,
        timer,
        mcq.copy(id = "t-choice-2", rewardMinutes = 4),
        essay.copy(id = "t-written-2", category = ChallengeCategory.PRODUCTIVITY, rewardMinutes = 30),
    )

    @Test
    fun `offers never include work the caps would refuse`() {
        val ready = selector.offers(pool, status(), headroomMinutes = 20, minGrantMinutes = 5, retiredToday = emptySet())
        assertTrue(ready is OfferResult.Ready)
        val ids = (ready as OfferResult.Ready).items.map { it.challenge.id }
        assertFalse("sub-minimum offer shown", "t-choice-2" in ids)
        assertFalse("over-cap offer shown", "t-written-2" in ids)
        ready.items.forEach { assertTrue(it.paysMinutes <= 20) }
    }

    @Test
    fun `a trimmed reward is announced instead of discovered at payout`() {
        val result = selector.offers(pool, status(), headroomMinutes = 6, minGrantMinutes = 5, retiredToday = emptySet())
        val offer = (result as OfferResult.Ready).items.first { it.challenge.id == "t-choice" }
        assertEquals("an 8-minute challenge in a 6-minute day pays 6", 6, offer.paysMinutes)
        assertTrue("the card has to say it was trimmed", offer.trimmed)
    }

    @Test
    fun `a suspect clock closes earning with a reason rather than an empty list`() {
        val result = selector.offers(pool, status(EarnLimit.CLOCK_SUSPECT), 60, 5, emptySet())
        assertTrue(result is OfferResult.Blocked)
        assertEquals(EarnLimit.CLOCK_SUSPECT, (result as OfferResult.Blocked).limit)
        assertTrue(result.detail.isNotBlank())
    }

    @Test
    fun `no headroom blocks rather than offering unpaid work`() {
        val result = selector.offers(pool, status(), headroomMinutes = 2, minGrantMinutes = 5, retiredToday = emptySet())
        assertTrue(result is OfferResult.Blocked)
    }

    @Test
    fun `a challenge passed today is not offered again`() {
        val result = selector.offers(pool, status(), 60, 5, retiredToday = setOf("t-choice"))
        assertTrue((result as OfferResult.Ready).items.none { it.challenge.id == "t-choice" })
    }

    @Test
    fun `the same day and target produce the same list`() {
        val wide = pool + pool.mapIndexed { i, c -> c.copy(id = "dup-$i") }
        val first = ids(selector.offers(wide, status(), 60, 5, emptySet()))
        val second = ids(selector.offers(wide, status(), 60, 5, emptySet()))
        assertEquals("a reload must not reshuffle under the user's finger", first, second)
    }

    @Test
    fun `offers mix categories rather than repeating one`() {
        val many = (1..12).map { i ->
            mcq.copy(
                id = "mix-$i",
                category = ChallengeCategory.entries[i % ChallengeCategory.entries.size],
                rewardMinutes = 6 + i % 5,
            )
        }
        val result = selector.offers(many, status(), 120, 5, emptySet(), count = 5)
        val categories = (result as OfferResult.Ready).items.map { it.challenge.category }
        assertTrue("only ${categories.distinct().size} categories in $categories", categories.distinct().size >= 3)
    }

    private fun ids(result: OfferResult): List<String> =
        (result as OfferResult.Ready).items.map { it.challenge.id }

    @Test
    fun `a question answered wrong is retired, a task that ran short is not`() {
        val retired = answerRevealedFailures(
            bank = pool,
            attempts = listOf(attempt("t-choice", AttemptOutcome.FAILED), attempt("t-timed", AttemptOutcome.FAILED)),
        )
        assertEquals("the timer gave nothing away, the choice question did", setOf("t-choice"), retired)
        assertTrue("a retired question came back",
            ids(selector.offers(pool, status(), 60, 5, retired)).none { it == "t-choice" })
        assertTrue("a shortened walk has to be retryable",
            ids(selector.offers(pool, status(), 60, 5, retired)).contains("t-timed"))
    }

    private fun attempt(challengeId: String, outcome: AttemptOutcome) = ChallengeAttempt(
        attemptId = "attempt:$challengeId",
        challengeId = challengeId,
        dayKey = TEST_DAY,
        category = mcq.category,
        difficulty = mcq.difficulty,
        outcome = outcome,
        targetKey = GrantTarget.POOL_KEY,
        requestedMinutes = mcq.rewardMinutes,
        grantedMinutes = 0,
        startedAtWallMillis = 0L,
        startedAtElapsedMillis = 0L,
        finishedAtWallMillis = 0L,
        finishedAtElapsedMillis = 0L,
        detail = "fixture",
    )

    // --- generators --------------------------------------------------------------

    @Test
    fun `generated questions are answerable, distinct and stable`() {
        val generators = ChallengeGenerators()
        val first = generators.generate(seed = 12345L, count = 12)
        assertEquals(12, first.size)
        assertEquals(first.map { it.id }, generators.generate(seed = 12345L, count = 12).map { it.id })

        first.forEach { challenge ->
            assertTrue("${challenge.id} is malformed", challenge.isWellFormed)
            val choice = challenge.content as ChallengeContent.MultipleChoice
            assertEquals("${challenge.id} has duplicate options", choice.options.size, choice.options.distinct().size)
            assertTrue("${challenge.id} answer out of range", choice.correctIndex in choice.options.indices)
            assertTrue(challenge.category == ChallengeCategory.KNOWLEDGE)
            assertTrue("${challenge.id} pays ${challenge.rewardMinutes}", challenge.rewardMinutes >= 5)
        }
    }

    @Test
    fun `a different day generates a different set`() {
        val generators = ChallengeGenerators()
        val a = generators.generate(seed = 1L, count = 12).map { it.id }
        val b = generators.generate(seed = 2L, count = 12).map { it.id }
        assertNotEquals(a, b)
    }

    @Test
    fun `catalogue is the bank plus today's generated questions`() = runTest {
        val bank = object : ChallengeSource {
            override suspend fun challenges(): List<Challenge> = listOf(mcq, essay, timer)
        }
        val catalogue = ChallengeCatalogue(bank)
        val day = TEST_DAY
        val forDay = catalogue.forDay(day)
        assertEquals(3 + 12, forDay.size)
        assertEquals(forDay.map { it.id }, catalogue.forDay(day).map { it.id })
    }

    private companion object {
        /** Ten hours of uptime, comfortably past any default in [reading]. */
        const val BASE_ELAPSED_SECONDS = 36_000L
    }
}
