package com.reclaim.core.data.challenge

import android.content.Context
import android.util.Log
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.repository.ChallengeSource
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The authored bank, read once from packaged assets.
 *
 * Packed into the APK rather than fetched because the reward has to be payable on a plane: if the wall can
 * only offer challenges the phone managed to download, enforcement quietly degrades into a notification.
 * A failed read returns empty instead of throwing — the catalogue still has generated questions, so the
 * earn screen degrades to a shorter list rather than breaking.
 */
@Singleton
class AssetChallengeSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : ChallengeSource {

    @Volatile
    private var cached: List<Challenge>? = null

    override suspend fun challenges(): List<Challenge> = cached ?: withContext(Dispatchers.IO) {
        load().also { cached = it }
    }

    private fun load(): List<Challenge> {
        val text = runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrElse {
            Log.w(TAG, "challenge bank unreadable: ${it.message}")
            return emptyList()
        }
        val decoded = ChallengeBankCodec.decode(text)
        decoded.rejected.forEach { Log.w(TAG, "bank entry rejected — $it") }
        Log.d(TAG, "bank loaded: ${decoded.challenges.size} challenges, ${decoded.rejected.size} rejected")
        return decoded.challenges
    }

    private companion object {
        const val ASSET = "challenges/bank.json"
        const val TAG = "ReclaimBank"
    }
}
