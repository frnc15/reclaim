package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeContent
import com.reclaim.core.domain.model.ChallengeDifficulty

/**
 * Maths and logic questions made on the spot rather than read from the bank.
 *
 * A fixed bank of twenty knowledge questions runs out by Wednesday, and a user who has seen the answer
 * before is being asked to remember rather than to think. These items are generated from a seed derived
 * from the day, so they are reproducible inside one day — a challenge that reshuffles on every reopen
 * could not be resumed — and different every day after that.
 */
class ChallengeGenerators {

    fun generate(seed: Long, count: Int): List<Challenge> {
        var state = if (seed == 0L) 1L else seed
        return (0 until count).map { index ->
            state = nextRandom(state)
            val kind = KINDS[(state.toULong() % KINDS.size.toULong()).toInt()]
            state = nextRandom(state)
            build(kind, state, index)
        }
    }

    private fun build(kind: String, raw: Long, index: Int): Challenge = when (kind) {
        "percentage" -> percentage(raw, index)
        "sequence" -> sequence(raw, index)
        "clock" -> clock(raw, index)
        "operations" -> orderOfOperations(raw, index)
        else -> arithmetic(raw, index)
    }

    private fun arithmetic(raw: Long, index: Int): Challenge {
        val a = 12 + mod(raw, 78)
        val b = 3 + mod(raw shr 8, 22)
        val c = 7 + mod(raw shr 16, 40)
        return numeric(
            id = "gen:arith:$index:${raw and 0xFFFF}",
            title = "Mental arithmetic",
            prompt = "What is $a × $b − $c?",
            answer = a * b - c,
            offsets = listOf(b, c, -b, a),
            explanation = "$a × $b is ${a * b}, and minus $c leaves ${a * b - c}. Multiplication binds before subtraction.",
            difficulty = if (b > 12) ChallengeDifficulty.INTERMEDIATE else ChallengeDifficulty.BEGINNER,
        )
    }

    private fun percentage(raw: Long, index: Int): Challenge {
        val percent = intArrayOf(5, 10, 15, 20, 25, 40, 60, 75)[mod(raw, 8).toInt()]
        val value = 40 + mod(raw shr 8, 20).toInt() * 20
        val answer = value * percent / 100
        return numeric(
            id = "gen:pct:$index:${raw and 0xFFFF}",
            title = "Percentages",
            prompt = "What is $percent% of $value?",
            answer = answer,
            offsets = listOf(percent, -percent, value / 4, answer),
            explanation = "$percent% of $value is $value × $percent ÷ 100 = $answer.",
            difficulty = if (percent >= 40) ChallengeDifficulty.INTERMEDIATE else ChallengeDifficulty.BEGINNER,
        )
    }

    private fun sequence(raw: Long, index: Int): Challenge {
        val start = 2 + mod(raw, 9).toInt()
        val step = 3 + mod(raw shr 8, 9).toInt()
        val ratio = 2 + mod(raw shr 24, 2).toInt()
        val geometric = mod(raw shr 16, 3L) == 0L
        val terms = if (geometric) {
            (0 until 4).map { start * power(ratio, it) }
        } else {
            (0 until 4).map { start + step * it }
        }
        val answer = if (geometric) terms.last() * ratio else terms.last() + step
        return numeric(
            id = "gen:seq:$index:${raw and 0xFFFF}",
            title = "What comes next?",
            prompt = terms.joinToString(", ") + ", ?",
            answer = answer,
            offsets = listOf(step, 1, -step, terms.last()),
            explanation = if (geometric) {
                "Every term is ×$ratio of the one before, so the next is $answer."
            } else {
                "The gap is a constant $step, so the next term is $answer."
            },
            difficulty = if (geometric) ChallengeDifficulty.INTERMEDIATE else ChallengeDifficulty.BEGINNER,
        )
    }

    private fun clock(raw: Long, index: Int): Challenge {
        val hour = 1 + mod(raw, 12).toInt()
        val advance = 3 + mod(raw shr 8, 17).toInt()
        val answer = mod(hour + advance - 1L, 12).toInt() + 1
        return numeric(
            id = "gen:clock:$index:${raw and 0xFFFF}",
            title = "Clock arithmetic",
            prompt = "A clock reads ${hour}:00. What does it read $advance hours later?",
            answer = answer,
            offsets = listOf(1, -1, 12 - advance),
            format = { "$it:00" },
            explanation = "$hour + $advance is ${hour + advance} on a 24-hour reckoning, which wraps to $answer on a twelve-hour face.",
            difficulty = ChallengeDifficulty.BEGINNER,
        )
    }

    private fun orderOfOperations(raw: Long, index: Int): Challenge {
        val a = 4 + mod(raw, 12).toInt()
        val b = 2 + mod(raw shr 8, 6).toInt()
        val c = 2 + mod(raw shr 16, 9).toInt()
        return numeric(
            id = "gen:ops:$index:${raw and 0xFFFF}",
            title = "Order of operations",
            prompt = "What is $a + $b × $c?",
            answer = a + b * c,
            offsets = listOf(b * c, -b, c),
            explanation = "Multiply first: $b × $c is ${b * c}, then add $a for ${a + b * c}.",
            difficulty = ChallengeDifficulty.BEGINNER,
        )
    }

    /**
     * Builds a four-option question whose wrong answers cannot collide with the right one.
     *
     * Distractors come from offsets, and any offset that lands on the answer or repeats another option is
     * replaced by a fresh unit step. A question with two correct rows is worse than no question — it pays
     * out for a guess — so the set is guaranteed rather than hoped for.
     */
    private fun numeric(
        id: String,
        title: String,
        prompt: String,
        answer: Int,
        offsets: List<Int>,
        explanation: String,
        difficulty: ChallengeDifficulty,
        format: (Int) -> String = { it.toString() },
    ): Challenge {
        val wrong = LinkedHashSet<Int>()
        offsets.forEach { if (it != 0) wrong.add(answer + it) }
        var filler = 1
        while (wrong.size < WRONG_OPTION_COUNT) {
            val candidate = answer + filler
            if (candidate != answer) wrong.add(candidate)
            filler += 1
        }
        val options = (listOf(answer) + wrong.take(WRONG_OPTION_COUNT)).map(format)
        val ordered = options.shuffled(java.util.Random(id.hashCode().toLong()))
        return Challenge(
            id = id,
            category = ChallengeCategory.KNOWLEDGE,
            difficulty = difficulty,
            title = title,
            summary = "One question. No pen needed.",
            instructions = "Pick the correct answer. The working is shown either way.",
            evaluationCriteria = "Exactly one option is correct.",
            estimatedMinutes = 2,
            rewardMinutes = if (difficulty == ChallengeDifficulty.BEGINNER) 5 else 8,
            content = ChallengeContent.MultipleChoice(
                prompt = prompt,
                code = null,
                options = ordered,
                correctIndex = ordered.indexOf(format(answer)),
                explanation = explanation,
            ),
        )
    }

    private fun mod(value: Long, bound: Int): Int = (((value % bound) + bound) % bound).toInt()

    private fun mod(value: Long, bound: Long): Long = (value % bound + bound) % bound

    private fun power(base: Int, exponent: Int): Int {
        var out = 1
        repeat(exponent) { out *= base }
        return out
    }

    private fun nextRandom(state: Long): Long {
        var x = if (state == 0L) 1L else state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        return x
    }

    private companion object {
        const val WRONG_OPTION_COUNT = 3
        val KINDS = listOf("arithmetic", "percentage", "sequence", "clock", "operations")
    }
}
