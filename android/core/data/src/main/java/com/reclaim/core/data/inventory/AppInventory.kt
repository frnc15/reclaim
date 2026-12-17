package com.reclaim.core.data.inventory

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.reclaim.core.common.ReclaimClock
import com.reclaim.core.data.local.AppPolicyDao
import com.reclaim.core.data.local.toEntity
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AppPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Enumerates what the user can actually open, using launcher activities rather than
 * `QUERY_ALL_PACKAGES`.
 *
 * That is both the privacy-preserving choice Play reviewers look for and the correct scope: an app
 * with no launcher icon is not somewhere a user can waste an afternoon. Rows are never overwritten
 * with defaults, so opting an app in, its allowance and its category survive every refresh; an app
 * that disappears from the launcher is marked not installed rather than deleted, which keeps its
 * history if it comes back.
 */
@Singleton
class AppInventory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appsDao: AppPolicyDao,
    private val clock: ReclaimClock,
) {

    suspend fun refresh(): Int = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(launcher, PackageManager.ResolveInfoFlags.of(0L))
        val seen = LinkedHashMap<String, String>()
        resolved.forEach { info ->
            val pkg = info.activityInfo?.packageName ?: return@forEach
            if (pkg == context.packageName) return@forEach
            if (pkg !in seen) {
                val label = runCatching { info.loadLabel(pm).toString() }.getOrDefault(pkg)
                seen[pkg] = label.ifBlank { pkg }
            }
        }
        if (seen.isEmpty()) return@withContext 0

        val now = clock.now().wallMillis
        val existing = appsDao.all().associateBy { it.packageName }
        seen.forEach { (pkg, label) ->
            if (pkg in existing) {
                appsDao.touch(pkg, label, now)
            } else {
                val category = AppCategoryHeuristic.classify(pkg)
                appsDao.upsert(
                    AppPolicy(packageName = pkg, label = label, category = category).toEntity(now, true)
                )
            }
        }
        existing.values.filter { it.isInstalled && it.packageName !in seen }.forEach {
            appsDao.setInstalled(it.packageName, false)
        }
        seen.size
    }

    /** Best-known display name, falling back to the package when the app was never enumerated. */
    suspend fun labelFor(packageName: String): String =
        appsDao.labelOf(packageName) ?: packageName

    /**
     * Every installed application, managed or not.
     *
     * The collector counts all of them: "used today" and the reports screens are meaningless if only
     * restricted apps have numbers, and the user cannot decide what to restrict from a blank chart.
     * Enforcement still consults the managed subset, so this costs rows, not interventions.
     */
    suspend fun installedPackages(): List<String> =
        appsDao.all().filter { it.isInstalled }.map { it.packageName }
}

/**
 * Seed categories for the handful of apps that dominate distracted usage.
 *
 * This is a starting point the user can change in-app, not a claim about an app's nature. Anything
 * unlisted lands in OTHER, which suggests no restriction — the default for an unknown app has to be
 * "leave it alone".
 */
internal object AppCategoryHeuristic {

    private val SOCIAL = setOf(
        "com.instagram.android",
        "com.facebook.katana",
        "com.snapchat.android",
        "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill",
        "com.reddit.frontpage",
        "com.twitter.android",
        "org.telegram.messenger",
        "com.whatsapp",
    )

    private val ENTERTAINMENT = setOf(
        "com.google.android.youtube",
        "com.netflix.ninja",
        "com.amazon.mp3",
        "com.amazon.avod.thirdpartyclient",
        "com.spotify.music",
        "tv.twitch.android.app",
    )

    private val EDUCATIONAL = setOf(
        "com.duolingo",
        "org.khanacademy.android",
        "com.ichi2.anki",
    )

    fun classify(packageName: String): AppCategory = when {
        packageName in SOCIAL -> AppCategory.SOCIAL_MEDIA
        packageName in ENTERTAINMENT -> AppCategory.ENTERTAINMENT
        packageName in EDUCATIONAL -> AppCategory.EDUCATIONAL
        else -> AppCategory.OTHER
    }
}
