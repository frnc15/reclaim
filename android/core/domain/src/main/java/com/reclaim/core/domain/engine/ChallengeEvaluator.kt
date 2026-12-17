package com.reclaim.core.domain.engine

import com.reclaim.core.common.TimeReading
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeAnswer
import com.reclaim.core.domain.model.ChallengeContent
import java.util.concurrent.TimeUnit

enum class EvaluationFailure {
    /** Nothing was submitted. */
    NO_ANSWER,

    WRONG_ANSWER,
    TOO_FEW_WORDS,
    CRITERIA_UNCHECKED,
    RAN_SHORT,
    NOT_ATTESTED,

    /** Monotonic time went backwards mid-challenge, so no duration claim can be trusted. */
    CLOCK_ANOMALY,

    /** A bank entry that could not be graded; refused rather than paid out for free. */
    MALFORMED,
}

sealed interface EvaluationVerdict {
    data object Passed : EvaluationVerdict
    data class Failed(val reason: EvaluationFailure, val detail: String) : EvaluationVerdict
}

/**
 * Decides whether a challenge was really done, and is the only thing standing between a tap and minutes.
 *
 * Grading is deliberately narrow. Multiple choice is exact. Written work is checked on volume and on the
 * criteria the user ticks, which is trust-based and says so in the UI — the app cannot read a poem. What
 * is *not* left to trust is duration: timed work is measured with [TimeReading.elapsedRealtimeMillis], so
 * moving the wall clock forward does not finish a ten-minute walk, and a written task has to outlast a
 * plausible typing speed before it counts.
 */
class ChallengeEvaluator {

    fun evaluate(
        challenge: Challenge,
        answer: ChallengeAnswer?,
        startedAt: TimeReading,
        finishedAt: TimeReading,
    ): EvaluationVerdict {
        if (answer == null) return EvaluationVerdict.Failed(EvaluationFailure.NO_ANSWER, "Nothing was submitted.")
        if (!challenge.isWellFormed) {
            return EvaluationVerdict.Failed(EvaluationFailure.MALFORMED, "This challenge could not be graded.")
        }
        val elapsed = finishedAt.elapsedRealtimeMillis - startedAt.elapsedRealtimeMillis
        return when (val content = challenge.content) {
            is ChallengeContent.MultipleChoice -> gradeChoice(content, answer as? ChallengeAnswer.Choice)
            is ChallengeContent.WrittenTask -> gradeWritten(content, answer as? ChallengeAnswer.Written, elapsed)
            is ChallengeContent.TimedTask -> gradeTimed(content, answer as? ChallengeAnswer.Timed, elapsed)
        }
    }

    private fun gradeChoice(
        content: ChallengeContent.MultipleChoice,
        answer: ChallengeAnswer.Choice?,
    ): EvaluationVerdict {
        if (answer == null) return EvaluationVerdict.Failed(EvaluationFailure.NO_ANSWER, "Pick one option.")
        if (answer.selectedIndex !in content.options.indices) {
            return EvaluationVerdict.Failed(EvaluationFailure.NO_ANSWER, "Pick one option.")
        }
        return if (answer.selectedIndex == content.correctIndex) {
            EvaluationVerdict.Passed
        } else {
            EvaluationVerdict.Failed(
                EvaluationFailure.WRONG_ANSWER,
                "That is not it. The answer is: ${content.options[content.correctIndex]}",
            )
        }
    }

    private fun gradeWritten(
        content: ChallengeContent.WrittenTask,
        answer: ChallengeAnswer.Written?,
        elapsedMillis: Long,
    ): EvaluationVerdict {
        if (answer == null) return EvaluationVerdict.Failed(EvaluationFailure.NO_ANSWER, "Write something first.")
        val words = wordCount(answer.text)
        if (words < content.minWords) {
            return EvaluationVerdict.Failed(
                EvaluationFailure.TOO_FEW_WORDS,
                "$words words so far — this one asks for at least ${content.minWords}.",
            )
        }
        val unmet = content.criteria.indices.filter { answer.criteriaMet.getOrElse(it) { false }.not() }
        if (unmet.isNotEmpty()) {
            return EvaluationVerdict.Failed(
                EvaluationFailure.CRITERIA_UNCHECKED,
                "Confirm the ${unmet.size} criterion / criteria you actually met.",
            )
        }
        // Without a floor, min-words is a clipboard problem: a pasted paragraph would pay instantly.
        val floor = writingFloorMillis(content.minWords)
        if (elapsedMillis < 0) return clockAnomaly()
        if (elapsedMillis < floor) {
            return EvaluationVerdict.Failed(
                EvaluationFailure.RAN_SHORT,
                "That was ${secondsOf(elapsedMillis)}s for ${content.minWords} words. Write it rather than paste it.",
            )
        }
        return EvaluationVerdict.Passed
    }

    private fun gradeTimed(
        content: ChallengeContent.TimedTask,
        answer: ChallengeAnswer.Timed?,
        elapsedMillis: Long,
    ): EvaluationVerdict {
        if (answer == null || !answer.attested) {
            return EvaluationVerdict.Failed(EvaluationFailure.NOT_ATTESTED, "Confirm you did it before it can pay.")
        }
        if (elapsedMillis < 0) return clockAnomaly()
        val required = TimeUnit.MINUTES.toMillis(content.minutes.toLong()) - TICK_GRACE_MILLIS
        if (elapsedMillis < required) {
            val left = secondsOf(required - elapsedMillis)
            return EvaluationVerdict.Failed(
                EvaluationFailure.RAN_SHORT,
                "${content.minutes} minutes was the deal — ${left}s to go. Come back and finish it.",
            )
        }
        return EvaluationVerdict.Passed
    }

    private fun clockAnomaly() = EvaluationVerdict.Failed(
        EvaluationFailure.CLOCK_ANOMALY,
        "The monotonic clock moved backwards while this was open, so its duration cannot be trusted.",
    )

    private fun writingFloorMillis(minWords: Int): Long =
        TimeUnit.SECONDS.toMillis(minWords.toLong().coerceIn(MIN_FLOOR_SECONDS, MAX_FLOOR_SECONDS))

    private fun secondsOf(millis: Long): Long = TimeUnit.MILLISECONDS.toSeconds(millis).coerceAtLeast(0)

    companion object {
        private const val MIN_FLOOR_SECONDS = 15L
        private const val MAX_FLOOR_SECONDS = 90L

        /** A countdown ticked once a second should not fail a session that ran the full length. */
        private const val TICK_GRACE_MILLIS = 2_000L

        private val WHITESPACE = Regex("\\s+")

        fun wordCount(text: String): Int =
            text.split(WHITESPACE).count { token -> token.any { it.isLetterOrDigit() } }
    }
}
