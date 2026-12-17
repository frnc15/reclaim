package com.reclaim.core.data.challenge

import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeContent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the shipped bank at build time.
 *
 * The decoder is intentionally forgiving, which means a typo in [bankFile] would quietly shrink the offer
 * pool instead of failing. These tests make that loud: every entry has to parse, and the shape of the pool
 * (coverage per category, reward bounds, distinct options) is asserted rather than eyeballed.
 */
class ChallengeBankTest {

    private val bank: String by lazy { readBank() }

    @Test
    fun `bank parses with no rejected entries`() {
        val decode = ChallengeBankCodec.decode(bank)
        assertEquals("rejected: ${decode.rejected}", emptyList<String>(), decode.rejected)
        assertTrue("bank is suspiciously small: ${decode.challenges.size}", decode.challenges.size >= 60)
    }

    @Test
    fun `ids are unique`() {
        val ids = ChallengeBankCodec.decode(bank).challenges.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `every category the selector rotates over is present`() {
        val counts = ChallengeBankCodec.decode(bank).challenges.groupingBy { it.category }.eachCount()
        ChallengeCategory.entries.forEach { category ->
            val count = counts[category] ?: 0
            assertTrue("$category has only $count entries", count >= MIN_PER_CATEGORY)
        }
    }

    @Test
    fun `rewards stay inside the bounds the ledger expects`() {
        ChallengeBankCodec.decode(bank).challenges.forEach { challenge ->
            assertTrue(
                "${challenge.id} pays ${challenge.rewardMinutes}",
                challenge.rewardMinutes in MIN_REWARD..MAX_REWARD,
            )
            assertTrue("${challenge.id} estimates ${challenge.estimatedMinutes} min", challenge.estimatedMinutes <= 30)
        }
    }

    @Test
    fun `multiple choice rows have distinct options and no fixed answer position`() {
        val choices = ChallengeBankCodec.decode(bank).challenges.mapNotNull { challenge ->
            (challenge.content as? ChallengeContent.MultipleChoice)?.let { it to challenge.id }
        }
        choices.forEach { (choice, id) ->
            assertEquals("$id has duplicate options", choice.options.size, choice.options.distinct().size)
            assertTrue("$id has only ${choice.options.size} options", choice.options.size >= 4)
        }
        // A bank where the right answer is always option A trains people to tap the first row. The authored
        // file is permuted per entry; this catches a batch of new entries that forgot to be.
        val positions = choices.map { it.first.correctIndex }.toSet()
        assertTrue("answers sit in only ${positions.size} distinct positions", positions.size >= 3)
    }

    @Test
    fun `written tasks ask for enough words to be worth grading`() {
        ChallengeBankCodec.decode(bank).challenges.forEach { challenge ->
            val written = challenge.content as? ChallengeContent.WrittenTask ?: return@forEach
            assertTrue("${challenge.id} minWords=${written.minWords}", written.minWords in 5..400)
            assertTrue("${challenge.id} has no criteria", written.criteria.size >= 2)
        }
    }

    @Test
    fun `timed tasks are short enough to be plausible between blocks`() {
        ChallengeBankCodec.decode(bank).challenges.forEach { challenge ->
            val timed = challenge.content as? ChallengeContent.TimedTask ?: return@forEach
            assertTrue("${challenge.id} runs ${timed.minutes} min", timed.minutes in 1..30)
            assertTrue("${challenge.id} estimates ${challenge.estimatedMinutes} min", challenge.estimatedMinutes >= timed.minutes)
        }
    }

    private fun readBank(): String {
        // Gradle runs unit tests from the module directory; the fallback keeps an IDE-run test working.
        val candidates = listOf(
            File("src/main/assets/challenges/bank.json"),
            File("core/data/src/main/assets/challenges/bank.json"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: throw AssertionError("bank.json not found from ${File(".").absolutePath}")
    }

    private companion object {
        const val MIN_PER_CATEGORY = 5
        const val MIN_REWARD = 5
        const val MAX_REWARD = 20
    }
}
