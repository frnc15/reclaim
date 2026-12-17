package com.reclaim.core.data.challenge

import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeCategory
import com.reclaim.core.domain.model.ChallengeContent
import com.reclaim.core.domain.model.ChallengeDifficulty
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A parsed bank plus the entries that were thrown away, and why.
 *
 * [rejected] is not noise: a bank that silently loses a third of its entries still "works", and the only
 * symptom would be a thin challenge list nobody can explain. The unit test asserts it stays empty.
 */
data class BankDecode(
    val challenges: List<Challenge>,
    val rejected: List<String>,
)

/**
 * Turns the shipped JSON bank into domain challenges.
 *
 * Written against the element API rather than `@Serializable` classes so the module needs no compiler
 * plugin, and deliberately forgiving: one bad entry drops that entry, not the bank. Anything that survives
 * still has to pass [Challenge.isWellFormed], because a multiple-choice row with an out-of-range answer
 * index would pay out for any tap.
 */
object ChallengeBankCodec {

    private val json = Json { isLenient = true; ignoreUnknownKeys = true }

    fun decode(text: String): BankDecode {
        val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            ?: return BankDecode(emptyList(), listOf("bank is not a JSON object"))
        val items = runCatching { root["challenges"]?.jsonArray }.getOrNull()
            ?: return BankDecode(emptyList(), listOf("bank has no `challenges` array"))

        val accepted = ArrayList<Challenge>(items.size)
        val rejected = ArrayList<String>()
        items.forEachIndexed { index, element ->
            val obj = runCatching { element.jsonObject }.getOrNull()
            val id = obj?.string("id") ?: "entry #$index"
            val challenge = obj?.let(::parse)
            when {
                challenge == null -> rejected += "$id: unparseable"
                !challenge.isWellFormed -> rejected += "$id: malformed content"
                else -> accepted += challenge
            }
        }
        return BankDecode(accepted, rejected)
    }

    private fun parse(obj: JsonObject): Challenge? {
        val category = obj.string("category")?.let { name ->
            ChallengeCategory.entries.firstOrNull { it.name == name }
        } ?: return null
        val difficulty = obj.string("difficulty")?.let { name ->
            ChallengeDifficulty.entries.firstOrNull { it.name == name }
        } ?: ChallengeDifficulty.BEGINNER
        val content = when (obj.string("type")) {
            "choice" -> choice(obj) ?: return null
            "written" -> written(obj) ?: return null
            "timed" -> timed(obj) ?: return null
            else -> return null
        }
        val id = obj.string("id") ?: return null
        val title = obj.string("title") ?: return null
        return Challenge(
            id = id,
            category = category,
            difficulty = difficulty,
            title = title,
            summary = obj.string("summary").orEmpty(),
            instructions = obj.string("instructions") ?: title,
            evaluationCriteria = obj.string("evaluation") ?: "Finish it as described.",
            estimatedMinutes = obj.int("minutes") ?: 5,
            rewardMinutes = obj.int("reward") ?: return null,
            content = content,
        )
    }

    private fun choice(obj: JsonObject): ChallengeContent.MultipleChoice? {
        val prompt = obj.string("prompt") ?: return null
        val explanation = obj.string("explanation") ?: return null
        val options = runCatching { obj["options"]?.jsonArray?.mapNotNull { it.text() } }.getOrNull() ?: return null
        val answer = obj.int("answer") ?: return null
        if (options.size < 2 || options.any { it.isBlank() }) return null
        return ChallengeContent.MultipleChoice(
            prompt = prompt,
            code = obj.string("code"),
            options = options,
            correctIndex = answer,
            explanation = explanation,
        )
    }

    private fun written(obj: JsonObject): ChallengeContent.WrittenTask? {
        val prompt = obj.string("prompt") ?: return null
        val checklist = runCatching { obj["checklist"]?.jsonArray?.mapNotNull { it.text() } }.getOrNull() ?: return null
        val minWords = obj.int("minWords") ?: return null
        return ChallengeContent.WrittenTask(
            prompt = prompt,
            minWords = minWords,
            criteria = checklist.filter { it.isNotBlank() },
        )
    }

    private fun timed(obj: JsonObject): ChallengeContent.TimedTask? {
        val prompt = obj.string("prompt") ?: return null
        val attestation = obj.string("attestation") ?: return null
        val minutes = obj.int("durationMinutes") ?: return null
        return ChallengeContent.TimedTask(minutes = minutes, prompt = prompt, attestation = attestation)
    }

    private fun JsonObject.string(key: String): String? = this[key].text()?.takeIf { it.isNotBlank() }

    private fun JsonObject.int(key: String): Int? =
        this[key]?.takeUnless { it is JsonNull }?.let { runCatching { it.jsonPrimitive.intOrNull }.getOrNull() }

    /** A null, missing or non-primitive element reads as absent, so a stray object cannot become an option. */
    private fun JsonElement?.text(): String? {
        val element = this ?: return null
        if (element is JsonNull) return null
        return runCatching { element.jsonPrimitive.contentOrNull }.getOrNull()
    }
}
