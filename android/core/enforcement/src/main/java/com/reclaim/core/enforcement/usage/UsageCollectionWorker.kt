package com.reclaim.core.enforcement.usage

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.CoroutineWorker
import androidx.work.Data
import com.reclaim.core.data.usage.UsageStatsGateway
import com.reclaim.core.domain.engine.EnforcementSnapshot
import com.reclaim.core.domain.engine.EnforcementVerdict
import com.reclaim.core.enforcement.EnforcementLog
import com.reclaim.core.enforcement.di.EnforcementEntryPoint
import dagger.hilt.EntryPoints
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The polling half of monitoring: ten to twenty minutes of screen time, folded into the ledger.
 *
 * There is no network constraint anywhere in this file, and that is the point. Restrictions are decided
 * from local rows, so airplane mode, a dead backend, or a captive portal cannot unlock an allowance. The
 * worker's only failure mode that matters is *not running*, which is why battery-exemption guidance is
 * part of onboarding rather than left to chance.
 */
class UsageCollectionWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val deps = EntryPoints.get(applicationContext, EnforcementEntryPoint::class.java)

        // Labels and installs change; a stale name on an intervention screen reads as a broken app.
        runCatching { deps.inventory().refresh() }

        val snapshot = runCatching { deps.coordinator().snapshot() }.getOrNull()
            ?: return@withContext Result.retry()

        // Count every installed app, not just the managed ones: the reports and the "used today"
        // list need a denominator, and enforcement consults the managed subset later anyway.
        val tracked = deps.inventory().installedPackages().toSet()
        val outcome = runCatching {
            deps.gateway().collect(snapshot.dayKey, tracked, snapshot.settings.dayStartHour)
        }.getOrElse { return@withContext Result.retry() }

        EnforcementLog.detail(
            "collect day=${snapshot.dayKey.iso} tracked=${tracked.size} outcome=${outcome::class.simpleName}"
        )
        when (outcome) {
            UsageStatsGateway.CollectOutcome.PermissionMissing ->
                return@withContext Result.success(noUsageAccess())

            is UsageStatsGateway.CollectOutcome.Written -> {
                EnforcementLog.decision("wrote ${outcome.buckets.size} buckets for ${snapshot.dayKey.iso}")
                if (!deps.probe().isAccessibilityEnabled()) nudgeMostRecentBlock(deps, snapshot)
            }

            else -> Unit
        }

        runCatching { deps.store().pruneHistory(snapshot.dayKey.plusDays(-RETENTION_DAYS)) }
        // Challenge history ages with the rest of it: the privacy promise covers what someone typed into
        // a writing task, not only how long YouTube was open.
        runCatching { deps.challenges().pruneHistory(snapshot.dayKey.plusDays(-RETENTION_DAYS)) }
        Result.success(
            Data.Builder()
                .putLong(KEY_COLLECTED_AT, snapshot.reading.wallMillis)
                .putInt(KEY_ROWS, if (outcome is UsageStatsGateway.CollectOutcome.Written) outcome.buckets.size else 0)
                .build()
        )
    }

    /**
     * Fallback enforcement for the case the spec calls out explicitly: ordinary background services
     * cannot intercept every launch, and a phone can have usage access without accessibility.
     *
     * Without real-time detection the wall would have nothing to fire on, so the collector's own read
     * says whether the app that was most recently in front of the user is out of time, and alerts
     * through the notification channel instead.
     */
    private suspend fun nudgeMostRecentBlock(
        deps: EnforcementEntryPoint,
        snapshot: EnforcementSnapshot,
    ) {
        val blocked = snapshot.status.blockedPackages
            .mapNotNull { pkg ->
                val last = snapshot.day.bucketsFor(pkg).maxOfOrNull { it.bucketEndWallMillis } ?: return@mapNotNull null
                pkg to last
            }
            .maxByOrNull { it.second }
            ?.first
            ?: return

        when (val verdict = deps.coordinator().verdictFor(blocked, snapshot)) {
            is EnforcementVerdict.Intervene -> deps.notifier().nudge(verdict.context)
            is EnforcementVerdict.Nudge -> deps.notifier().nudge(verdict.context)
            else -> Unit
        }
    }

    private fun noUsageAccess() = Data.Builder().putString(KEY_NOTE, "usage-access-missing").build()

    companion object {
        const val WORK_NAME = "reclaim.usage.collection"
        private const val RETENTION_DAYS = 120L
        private const val INTERVAL_MINUTES = 15L
        const val KEY_COLLECTED_AT = "collectedAt"
        const val KEY_ROWS = "rows"
        const val KEY_NOTE = "note"

        fun schedule(context: Context, replaceExisting: Boolean = false) {
            val request = PeriodicWorkRequestBuilder<UsageCollectionWorker>(
                INTERVAL_MINUTES, TimeUnit.MINUTES
            )
                // Explicitly unconstrained: waiting for a connection would mean enforcement depends on one.
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build())
                .setBackoffCriteria(
                    androidx.work.BackoffPolicy.EXPONENTIAL,
                    5, TimeUnit.MINUTES,
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                if (replaceExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }

        fun cancel(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)

        /**
         * True when a periodic run is queued and not in a failed terminal state.
         *
         * A list of work infos has no single state, so "scheduled" is decided per entry: an enqueued
         * or running info counts, a cancelled one does not.
         */
        fun isScheduled(context: Context): Boolean =
            WorkManager.getInstance(context).getWorkInfosForUniqueWork(WORK_NAME).get()
                .orEmpty().any { !it.state.isFinished }

        /** Collect on demand, for the "check now" affordance the status screen offers. */
        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueue(OneTimeWorkRequestBuilder<UsageCollectionWorker>().build())
        }
    }
}
