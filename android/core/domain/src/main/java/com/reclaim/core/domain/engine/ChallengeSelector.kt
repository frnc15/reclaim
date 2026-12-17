package com.reclaim.core.domain.engine

import com.reclaim.core.domain.model.AppAllowanceStatus
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeDifficulty
import com.reclaim.core.domain.model.EarnLimit

/** One challenge the user can start, with the minutes it will actually pay after the caps. */
data class ChallengeOffer(
    val challenge: Challenge,
    val paysMinutes: Int,
    /** True when the caps will trim the advertised reward — said out loud rather than discovered at payout. */
    val trimmed: Boolean,
)

sealed interface OfferResult {
    data class Ready(val items: List<ChallengeOffer>, val headroomMinutes: Int) : OfferResult
    data class Blocked(val limit: EarnLimit, val detail: String) : OfferResult
}

/**
 * Chooses what to put in front of someone who is one challenge away from more screen time.
 *
 * Three things matter here and none of them is cleverness: never offer work that will be refused after it
 * is done, never offer the same question twice in a day, and never show five of the same category. The
 * ordering is seeded from the day and the target rather than random, so the list survives a process death
 * and a re-open instead of reshuffling under the user's finger.
 */
class ChallengeSelector {

    fun offers(
        catalogue: List<Challenge>,
        status: AppAllowanceStatus?,
        headroomMinutes: Int,
        minGrantMinutes: Int,
        retiredToday: Set<String>,
        count: Int = DEFAULT_COUNT,
    ): OfferResult {
        if (status == null) {
            return OfferResult.Blocked(EarnLimit.NOT_MANAGED, "This app has no allowance to extend.")
        }
        if (status.earnBlockedBy != EarnLimit.NONE) {
            return OfferResult.Blocked(status.earnBlockedBy, status.earnBlockedBy.explain())
        }
        if (headroomMinutes < minGrantMinutes) {
            return OfferResult.Blocked(
                EarnLimit.GLOBAL_DAILY_CAP,
                "Only $headroomMinutes min of earning left today, and the minimum grant is $minGrantMinutes.",
            )
        }

        val pool = catalogue.filter { it.id !in retiredToday && it.rewardMinutes >= minGrantMinutes }
        if (pool.isEmpty()) {
            return OfferResult.Blocked(EarnLimit.NONE, "Nothing left in today's bank.")
        }

        val fitting = pool.filter { it.rewardMinutes <= headroomMinutes }
        // Trimming is allowed but has to be visible, so it is the fallback rather than the norm.
        val candidates = fitting.ifEmpty { pool.sortedBy { it.rewardMinutes } }

        val rotation = rotate(candidates, seed(status.dayKey.iso, status.packageName))
        return OfferResult.Ready(
            items = quickWinFirst(rotation).take(count).map { challenge ->
                val pays = minOf(challenge.rewardMinutes, headroomMinutes)
                ChallengeOffer(challenge, pays, trimmed = pays < challenge.rewardMinutes)
            },
            headroomMinutes = headroomMinutes,
        )
    }

    /**
     * Round-robins across categories so a five-minute break does not look like a maths test.
     *
     * Buckets are shuffled independently, which is what keeps the spread: picking strictly from the front of
     * an unshuffled bank would show the same first item of every category every day.
     */
    private fun rotate(candidates: List<Challenge>, seed: Long): List<Challenge> {
        val buckets = candidates
            .groupBy { it.category }
            .mapValues { (category, items) -> shuffle(items, seed + category.ordinal + 1L) }
        val out = ArrayList<Challenge>(candidates.size)
        while (buckets.values.any { it.isNotEmpty() }) {
            buckets.values.forEach { bucket -> if (bucket.isNotEmpty()) out += bucket.removeAt(0) }
        }
        return out
    }

    /** A quick win leads: the first grant is the one that has to happen. */
    private fun quickWinFirst(list: List<Challenge>): List<Challenge> {
        val quick = list.firstOrNull {
            it.estimatedMinutes <= QUICK_WIN_MINUTES && it.difficulty == ChallengeDifficulty.BEGINNER
        } ?: return list
        return listOf(quick) + list.filterNot { it === quick }
    }

    private fun seed(dayIso: String, packageName: String): Long =
        (dayIso.hashCode().toLong() * 31 + packageName.hashCode()) xor DAY_MIX

    /** Deterministic Fisher–Yates: the same day and target always produce the same bank order. */
    private fun shuffle(items: List<Challenge>, seed: Long): MutableList<Challenge> {
        val out = items.toMutableList()
        var state = seed
        for (i in out.lastIndex downTo 1) {
            state = nextRandom(state)
            val j = (state.toULong() % (i + 1).toULong()).toInt()
            val tmp = out[i]
            out[i] = out[j]
            out[j] = tmp
        }
        return out
    }

    private fun nextRandom(state: Long): Long {
        // xorshift64: no allocation, no dependency, and stable across devices and runs.
        var x = if (state == 0L) 1L else state
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        return x
    }

    companion object {
        const val DEFAULT_COUNT = 5
        private const val QUICK_WIN_MINUTES = 6
        private const val DAY_MIX = 0x5DEECE66DL
    }
}

/** Categories the bank is expected to cover; used by the bank validator and the copy. */
val allChallengeCategories: List<ChallengeCategory> = ChallengeCategory.entries
