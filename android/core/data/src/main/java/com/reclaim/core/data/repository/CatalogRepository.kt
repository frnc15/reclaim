package com.reclaim.core.data.repository

import com.reclaim.core.data.local.PackageUsageTotal
import com.reclaim.core.data.local.ReclaimDatabase
import com.reclaim.core.data.local.toDomain
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.AppPolicy
import com.reclaim.core.domain.model.DayKey
import com.reclaim.core.domain.model.GrantTarget
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * One row per installed application: what the user configured plus what today's usage says about it.
 *
 * Shared-pool minutes are deliberately absent: the ledger decides which app draws on the bank at the
 * moment it runs over, so a per-app share here would be a guess. Screens read that from
 * `AppAllowanceStatus.poolMinutesAllocated`, which the same ledger computes.
 */
data class AppRow(
    val packageName: String,
    val label: String,
    val policy: AppPolicy,
    val usedMinutes: Int,
    val launches: Int,
    /** Minutes earned for this app specifically, through challenges that named it. */
    val earnedForAppMinutes: Int,
    val graceMinutesUsed: Int,
)

data class CatalogSnapshot(
    val rows: List<AppRow>,
    val totalForegroundMinutes: Int,
    val managedCount: Int,
) {
    val managedRows: List<AppRow> get() = rows.filter { it.policy.isManaged }
    val essentialRows: List<AppRow> get() = rows.filter { it.policy.isEssential }

    /** Apps worth listing in "used today": something happened, or the user is watching it. */
    val activeRows: List<AppRow> get() = rows.filter { it.usedMinutes > 0 || it.policy.isManaged }
}

@Singleton
class CatalogRepository @Inject constructor(
    private val db: ReclaimDatabase,
) {

    fun observeCatalog(dayKey: DayKey): Flow<CatalogSnapshot> = combine(
        db.appPolicyDao().observeAll(),
        db.usageDao().observeDayTotals(dayKey.iso),
        db.grantDao().observeForDay(dayKey.iso),
        db.graceDao().observeForDay(dayKey.iso),
    ) { apps, totals, grants, grace ->
        val usageByPackage = totals.associateBy(PackageUsageTotal::packageName)
        val earnedByPackage = grants
            .mapNotNull { grant -> (GrantTarget.fromKey(grant.targetKey) as? GrantTarget.App)?.packageName to grant.minutes }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.sum() }
        val graceByPackage = grace.groupBy { it.packageName }
            .mapValues { entry -> entry.value.sumOf { it.minutes } }

        val rows = apps.map { entity ->
            val total = usageByPackage[entity.packageName]
            AppRow(
                packageName = entity.packageName,
                label = entity.label,
                policy = entity.toDomain(),
                usedMinutes = ceilMinutes(total?.foregroundMillis ?: 0L),
                launches = total?.launchCount ?: 0,
                earnedForAppMinutes = earnedByPackage[entity.packageName] ?: 0,
                graceMinutesUsed = graceByPackage[entity.packageName] ?: 0,
            )
        }

        CatalogSnapshot(
            rows = rows,
            totalForegroundMinutes = ceilMinutes(totals.sumOf { it.foregroundMillis }),
            managedCount = rows.count { it.policy.isManaged },
        )
    }

    /** Wall-clock time of the newest usage row, or null when nothing has ever been collected. */
    suspend fun lastCollectedAt(): Long? = db.usageDao().lastCollectedAt()

    suspend fun setManaged(packageName: String, isManaged: Boolean) =
        db.appPolicyDao().setManaged(packageName, isManaged)

    suspend fun setEssential(packageName: String, isEssential: Boolean) =
        db.appPolicyDao().setEssential(packageName, isEssential)

    suspend fun setCategory(packageName: String, category: AppCategory) =
        db.appPolicyDao().setCategory(packageName, category.name)

    suspend fun setAllowance(
        packageName: String,
        baseMinutes: Int,
        maxEarnedMinutes: Int,
        graceMinutes: Int,
        graceUsesPerDay: Int,
        cooldownMinutes: Int,
    ) = db.appPolicyDao().updateAllowance(
        packageName,
        baseMinutes.coerceAtLeast(0),
        maxEarnedMinutes.coerceAtLeast(0),
        graceMinutes.coerceAtLeast(0),
        graceUsesPerDay.coerceAtLeast(0),
        cooldownMinutes.coerceAtLeast(0),
    )

    companion object {
        /** Enforcement is minute-grained; a partial minute counts as spent, never as spare. */
        fun ceilMinutes(millis: Long): Int = ((millis + 59_999L) / 60_000L).toInt()
    }
}
