package com.reclaim.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reclaim.R
import com.reclaim.core.data.repository.AppRow
import com.reclaim.core.domain.model.AppCategory
import com.reclaim.core.domain.model.EnforcementEvent
import com.reclaim.core.domain.model.EnforcementEventType
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.domain.model.InterventionMode
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The enforcement console: what is allowed to block, what today's ledger says, and what the app has
 * actually done about it.
 *
 * Nothing here is decorative. Each control writes through the same store the enforcement loop reads,
 * and each status line is re-derived from the ledger on a timer, so a screen that has been open since
 * breakfast cannot show stale minutes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnforcementScreen(
    onEarn: (String) -> Unit = {},
    viewModel: EnforcementViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Permission grants happen outside the app, so the checklist is only ever as fresh as the last
    // resume; the timer alone would leave it wrong for up to fifteen seconds after returning.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { viewModel.refresh(); viewModel.restartService() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var editing by remember { mutableStateOf<AppRow?>(null) }
    var showAllApps by remember { mutableStateOf(false) }
    var showRules by remember { mutableStateOf(false) }

    val notificationLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh()
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Grant state can change while the system dialog is up, and the service has to be (re)started
        // from here because only a foreground context may start a foreground service.
        viewModel.restartService()
        viewModel.refresh()
    }
    fun openSettings(intent: android.content.Intent) = runCatching { permissionLauncher.launch(intent) }

    LaunchedEffect(Unit) { viewModel.startPolling() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Reclaim", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = state.dayKey?.let { "Today · ${it.iso}" }
                                ?: stringResource(R.string.app_tagline),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refresh() }) {
                        Icon(Icons.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!state.initialised) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ModeCard(
                    mode = state.settings.intervention,
                    health = state.health,
                    onMode = viewModel::setInterventionMode,
                    onFix = { intent -> openSettings(intent) },
                    usageAccessIntent = viewModel.usageAccessIntent(),
                    overlayIntent = viewModel.overlayIntent(),
                    accessibilityIntent = viewModel.accessibilityIntent(),
                    batteryIntent = viewModel.batteryIntent(),
                    onRequestNotifications = {
                        viewModel.notificationPermission?.let { notificationLauncher.launch(it) }
                    },
                    onRestart = viewModel::restartService,
                )
            }
            item {
                TodayCard(state = state, onCollect = viewModel::collectNow, onScan = viewModel::refreshInventory)
            }
            item {
                ChallengesCard(
                    opened = state.challengesOpenedToday,
                    passed = state.challengesPassedToday,
                    minutes = state.challengeMinutesToday,
                    clockSuspect = state.clockSuspect,
                    // Minutes have to be earned for a specific app or for the shared pool; a blocked app is
                    // the obvious target from this screen, and the pool is the answer when nothing is blocked.
                    onEarn = { onEarn(state.blockedApps.firstOrNull()?.packageName ?: GrantTarget.POOL_KEY) },
                )
            }
            if (state.clockSuspect) {
                item {
                    NoticeCard(
                        tone = NoticeTone.Warn,
                        icon = Icons.Clock,
                        title = "Clock tampering detected",
                        body = "The device time moved faster than the phone's own uptime counter, so the day was " +
                            "not rolled forward. Earnings are paused until the real day catches up.",
                    )
                }
            }
            if (state.blockedApps.isNotEmpty()) {
                item {
                    NoticeCard(
                        tone = NoticeTone.Info,
                        icon = Icons.Lock,
                        title = "${pluralise(state.blockedApps.size, "app")} out of time",
                        body = state.blockedApps.joinToString { it.label } +
                            " — earn minutes with a challenge or wait for tomorrow's reset.",
                        action = {
                            Button(onClick = { onEarn(state.blockedApps.first().packageName) }) {
                                Text("Earn minutes for ${state.blockedApps.first().label}")
                            }
                        },
                    )
                }
            }
            item {
                SectionHeader("Managed apps", state.managedCountLabel())
            }
            if (state.managedRows.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Shield,
                        title = "Nothing is being restricted yet",
                        body = "Pick the apps that steal time. Reclaim counts every app so you can see where the " +
                            "day actually went before you decide.",
                        action = { TextButton(onClick = { showAllApps = true }) { Text("Choose apps") } },
                    )
                }
            } else {
                items(state.managedRows, key = { "managed:" + it.packageName }) { row ->
                    AppRowCard(
                        row = row,
                        status = state.statusFor(row.packageName),
                        onClick = { editing = row },
                    )
                }
            }
            item {
                SectionHeader("Used today", "${pluralise(state.catalog.activeRows.size, "app")} with usage")
            }
            items(state.usedTodayRows(), key = { "used:" + it.packageName }) { row ->
                AppUsageRow(
                    row = row,
                    managed = row.policy.isManaged,
                    onManaged = { viewModel.setManaged(row, it) },
                    onEdit = { editing = row },
                )
            }
            item {
                OutlinedButton(
                    onClick = { showAllApps = true },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Manage which apps to track or restrict") }
            }
            item {
                SectionHeader("Day rules", "")
            }
            item {
                RulesCard(settings = state.settings, onExpand = { showRules = true })
            }
            item {
                SectionHeader("Enforcement log", "last ${state.recentEvents.size}")
            }
            if (state.recentEvents.isEmpty()) {
                item {
                    Text(
                        "No interventions, grants or clock anomalies recorded yet.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            } else {
                items(state.recentEvents, key = { it.at.wallMillis.toString() + it.type }) { event ->
                    EventRow(event) {
                        state.catalog.rows.firstOrNull { it.packageName == event.packageName }?.let { editing = it }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    editing?.let { row ->
        AppRuleSheet(
            row = row,
            onDismiss = { editing = null },
            onManaged = {
                viewModel.setManaged(row, it)
                editing = null
            },
            onEssential = {
                viewModel.setEssential(row, it)
                editing = null
            },
            onCategory = { viewModel.setCategory(row, it) },
            onSave = { base, earned, grace, uses, cooldown ->
                viewModel.setAllowance(row, base, earned, grace, uses, cooldown)
                editing = null
            },
        )
    }

    if (showAllApps) {
        AllAppsDialog(
            rows = state.catalog.rows,
            onDismiss = { showAllApps = false },
            onManaged = { row, on -> viewModel.setManaged(row, on) },
            onEssential = { row, on -> viewModel.setEssential(row, on) },
        )
    }

    LaunchedEffect(state.notice) {
        state.notice?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeNotice()
        }
    }

    if (showRules) {
        // Kept as a dialog rather than inline fields: the rules are read most of the time and edited
        // once, and an always-visible form would push the day's numbers below the fold.
        RulesDialog(settings = state.settings, onDismiss = { showRules = false }, viewModel = viewModel)
    }
}

@Composable
private fun ModeCard(
    mode: InterventionMode,
    health: EnforcementHealthView,
    onMode: (InterventionMode) -> Unit,
    onFix: (android.content.Intent) -> Unit,
    usageAccessIntent: android.content.Intent,
    overlayIntent: android.content.Intent,
    accessibilityIntent: android.content.Intent,
    batteryIntent: android.content.Intent,
    onRequestNotifications: () -> Unit,
    onRestart: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Enforcement", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                InterventionMode.entries.forEachIndexed { index, value ->
                    SegmentedButton(
                        selected = mode == value,
                        onClick = { onMode(value) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = InterventionMode.entries.size),
                        label = { Text(value.label()) },
                    )
                }
            }
            Text(mode.description(), style = MaterialTheme.typography.bodySmall)
            HorizontalDivider()
            PermissionRow(
                icon = Icons.DataUsage,
                title = "Usage access",
                detail = if (health.usageAccess) "Screen time is being counted" else "Required to count minutes at all",
                granted = health.usageAccess,
                action = { onFix(usageAccessIntent) },
            )
            PermissionRow(
                icon = Icons.Visibility,
                title = "Display over other apps",
                detail = if (health.overlay) "The wall can be drawn" else "Needed to interrupt an app",
                granted = health.overlay,
                enabled = mode != InterventionMode.OFF,
                action = { onFix(overlayIntent) },
            )
            PermissionRow(
                icon = Icons.Accessibility,
                title = "Accessibility service",
                detail = if (health.accessibility) "Launches are detected instantly" else "Falls back to polling every 15 minutes",
                granted = health.accessibility,
                enabled = mode != InterventionMode.OFF,
                action = { onFix(accessibilityIntent) },
            )
            PermissionRow(
                icon = Icons.Battery,
                title = "Ignore battery optimisation",
                detail = if (health.ignoringBatteryOptimizations) "Collection survives doze" else "Android may delay the 15-minute poll",
                granted = health.ignoringBatteryOptimizations,
                action = { onFix(batteryIntent) },
                onActionLabel = "Open",
            )
            PermissionRow(
                icon = Icons.Notifications,
                title = "Notifications",
                detail = if (health.notifications) "Nudges can be delivered" else "Without this, a spent allowance goes silent",
                granted = health.notifications,
                action = onRequestNotifications,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(health.serviceRunning)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (health.serviceRunning) "Enforcement service running" else "Enforcement service stopped",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onRestart) { Text("Restart") }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    granted: Boolean,
    enabled: Boolean = true,
    action: () -> Unit,
    onActionLabel: String = "Grant",
) {
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null) },
        headlineContent = { Text(title) },
        supportingContent = { Text(detail, style = MaterialTheme.typography.bodySmall) },
        trailingContent = {
            if (granted) {
                Icon(Icons.Check, contentDescription = "Granted", tint = MaterialTheme.colorScheme.primary)
            } else if (enabled) {
                Button(onClick = action) { Text(onActionLabel) }
            } else {
                Text("—")
            }
        },
    )
}

@Composable
private fun TodayCard(state: EnforcementUiState, onCollect: () -> Unit, onScan: () -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Today", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Metric("${state.dayTotalConsumedMinutes}", "min used")
                Metric("+${state.dayTotalEarnedMinutes}", "min earned")
                Metric("${state.poolRemainingMinutes}", "min in bank")
            }
            val total = state.dayTotalConsumedMinutes + state.poolRemainingMinutes
            if (total > 0) {
                LinearProgressIndicator(
                    progress = { state.dayTotalConsumedMinutes.toFloat() / total.toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                buildString {
                    append(
                        state.health.lastCollectedAtWallMillis?.let {
                            "Last counted ${formatClock(it)} · "
                        } ?: "No usage counted yet · "
                    )
                    append(if (state.health.collectionScheduled) "collector scheduled" else "collector NOT scheduled")
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onCollect) { Text("Count now") }
                OutlinedButton(onClick = onScan) { Text("Rescan apps") }
            }
        }
    }
}

@Composable
private fun Metric(value: String, label: String) {
    Column {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun AppRowCard(row: AppRow, status: AppAllowanceView?, onClick: () -> Unit) {
    Card(Modifier.clickable(onClick = onClick)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (row.policy.isEssential) AssistChip(onClick = onClick, label = { Text("always allowed") })
            }
            val entitlement = status?.entitlementMinutes ?: (row.policy.baseMinutes + row.earnedForAppMinutes)
            val used = status?.consumedMinutes ?: row.usedMinutes
            val remaining = status?.remainingMinutes ?: (entitlement - used).coerceAtLeast(0)
            LinearProgressIndicator(
                progress = { if (entitlement <= 0) 1f else (used.toFloat() / entitlement.toFloat()).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                when {
                    status != null && status.blocked ->
                        "Out of time · over by ${status.overrunMinutes} min"
                    status != null ->
                        "$used of $entitlement min · $remaining left" +
                            (if (status.sharedMinutesAvailable > 0) " · ${status.sharedMinutesAvailable} in bank" else "")
                    else -> "$used of $entitlement min · ${row.launches} launches"
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun AppUsageRow(row: AppRow, managed: Boolean, onManaged: (Boolean) -> Unit, onEdit: () -> Unit) {
    ListItem(
        headlineContent = { Text(row.label) },
        supportingContent = {
            Text(
                "${row.usedMinutes} min · ${row.launches} launches · ${row.policy.category.label()}",
                style = MaterialTheme.typography.bodySmall,
            )
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onEdit) { Text("Set up") }
                Switch(checked = managed, onCheckedChange = onManaged)
            }
        },
        modifier = Modifier.clickable(onClick = onEdit),
    )
}

@Composable
private fun RulesCard(
    settings: com.reclaim.core.domain.model.EnforcementSettings,
    onExpand: () -> Unit,
) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Day starts at ${"%02d:00".format(settings.dayStartHour)} · earn cap ${settings.maxEarnedMinutesPerDay} min · " +
                        "min grant ${settings.minGrantMinutes} min",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onExpand) { Text("Edit") }
            }
            val cap = settings.entertainmentCapMinutesPerDay
            Text(
                if (cap == null) "No aggregate entertainment cap" else "Entertainment capped at $cap min/day",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun EventRow(event: EnforcementEvent, onOpenApp: () -> Unit) {
    ListItem(
        leadingContent = { Icon(event.icon(), contentDescription = null) },
        headlineContent = { Text(event.headline(), style = MaterialTheme.typography.bodyMedium) },
        supportingContent = { Text("${formatClock(event.at.wallMillis)} · ${event.detail ?: event.packageName ?: ""}") },
        modifier = if (event.packageName != null) Modifier.clickable(onClick = onOpenApp) else Modifier,
    )
}

@Composable
private fun AllAppsDialog(
    rows: List<AppRow>,
    onDismiss: () -> Unit,
    onManaged: (AppRow, Boolean) -> Unit,
    onEssential: (AppRow, Boolean) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var showEssential by remember { mutableStateOf(false) }
    val visible = rows.filter {
        query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, true)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Apps") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                androidx.compose.material3.OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Also list apps I marked always-allowed", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Switch(checked = showEssential, onCheckedChange = { showEssential = it })
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                visible.filter { showEssential || !it.policy.isEssential }.forEach { row ->
                    ListItem(
                        headlineContent = { Text(row.label) },
                        supportingContent = { Text(row.policy.category.label(), style = MaterialTheme.typography.bodySmall) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onEssential(row, !row.policy.isEssential) }) {
                                    Text(if (row.policy.isEssential) "Allowed" else "Exempt?")
                                }
                                Switch(checked = row.policy.isManaged, onCheckedChange = { onManaged(row, it) })
                            }
                        },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRuleSheet(
    row: AppRow,
    onDismiss: () -> Unit,
    onManaged: (Boolean) -> Unit,
    onEssential: (Boolean) -> Unit,
    onCategory: (AppCategory) -> Unit,
    onSave: (Int, Int, Int, Int, Int) -> Unit,
) {
    var base by remember { mutableStateOf(row.policy.baseMinutes.toFloat()) }
    var maxEarned by remember { mutableStateOf(row.policy.maxEarnedMinutes.toFloat()) }
    var grace by remember { mutableStateOf(row.policy.graceMinutes.toFloat()) }
    var graceUses by remember { mutableStateOf(row.policy.graceUsesPerDay.toFloat()) }
    var cooldown by remember { mutableStateOf(row.policy.cooldownMinutes.toFloat()) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(row.label, style = MaterialTheme.typography.titleLarge)
            Text(row.packageName, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            CategoryChooser(row.policy.category, onCategory)
            ToggleRow("Restrict this app", row.policy.isManaged) { onManaged(it) }
            ToggleRow("Always allowed (calls, maps, banking…)", row.policy.isEssential) { onEssential(it) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            SliderRow("Daily allowance", base, 0f..240f, 15f, "${base.toInt()} min") { base = it }
            SliderRow("Extra from challenges", maxEarned, 0f..180f, 15f, "${maxEarned.toInt()} min") { maxEarned = it }
            SliderRow("Grace per tap", grace, 0f..15f, 1f, "${grace.toInt()} min") { grace = it }
            SliderRow("Grace taps per day", graceUses, 0f..5f, 1f, "${graceUses.toInt()}") { graceUses = it }
            SliderRow("Cooldown between grants", cooldown, 0f..60f, 5f, "${cooldown.toInt()} min") { cooldown = it }
            Spacer(Modifier.height(8.dp))
            Button(onClick = {
                onSave(base.toInt(), maxEarned.toInt(), grace.toInt(), graceUses.toInt(), cooldown.toInt())
            }, modifier = Modifier.fillMaxWidth()) { Text("Save rules") }
        }
    }
}

@Composable
private fun CategoryChooser(selected: AppCategory, onPick: (AppCategory) -> Unit) {
    Column {
        Text("Category", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppCategory.entries.chunked(3).forEach { chunk ->
                chunk.forEach { category ->
                    FilterChip(
                        selected = category == selected,
                        onClick = { onPick(category) },
                        label = { Text(category.label()) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RulesDialog(
    settings: com.reclaim.core.domain.model.EnforcementSettings,
    onDismiss: () -> Unit,
    viewModel: EnforcementViewModel,
) {
    var dayStart by remember { mutableStateOf(settings.dayStartHour.toFloat()) }
    var earnCap by remember { mutableStateOf(settings.maxEarnedMinutesPerDay.toFloat()) }
    var minGrant by remember { mutableStateOf(settings.minGrantMinutes.toFloat()) }
    var entertainment by remember { mutableStateOf((settings.entertainmentCapMinutesPerDay ?: 0).toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Day rules") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SliderRow("Day starts at", dayStart, 0f..12f, 1f, "%02d:00".format(dayStart.toInt())) { dayStart = it }
                SliderRow("Maximum minutes earnable per day", earnCap, 0f..240f, 15f, "${earnCap.toInt()} min") { earnCap = it }
                SliderRow("Smallest grant worth issuing", minGrant, 1f..30f, 1f, "${minGrant.toInt()} min") { minGrant = it }
                SliderRow(
                    "Aggregate entertainment cap",
                    entertainment,
                    0f..300f,
                    15f,
                    if (entertainment.toInt() == 0) "off (per-app rules only)" else "${entertainment.toInt()} min",
                ) { entertainment = it }
                Text(
                    "The day-start hour decides when allowances reset, so a late night still counts as " +
                        "yesterday. The earn cap is what stops a long challenge streak buying an unlimited day.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                viewModel.setDayStartHour(dayStart.toInt())
                viewModel.setDailyEarnCap(earnCap.toInt())
                viewModel.setMinimumGrant(minGrant.toInt())
                viewModel.setEntertainmentCap(entertainment.toInt().takeIf { it > 0 })
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun InterventionMode.label(): String = when (this) {
    InterventionMode.OFF -> "Off"
    InterventionMode.NOTIFY -> "Notify"
    InterventionMode.BLOCK -> "Block"
}

private fun InterventionMode.description(): String = when (this) {
    InterventionMode.OFF -> "Usage is counted and reported. Nothing is interrupted."
    InterventionMode.NOTIFY -> "A notification appears when an allowance runs out; the screen is never covered."
    InterventionMode.BLOCK -> "A full-screen wall appears when an allowance runs out, with grace and challenge options."
}

private fun AppCategory.label(): String = when (this) {
    AppCategory.PRODUCTIVE -> "productive"
    AppCategory.EDUCATIONAL -> "educational"
    AppCategory.SOCIAL_MEDIA -> "social media"
    AppCategory.ENTERTAINMENT -> "entertainment"
    AppCategory.OTHER -> "unclassified"
}

private fun EnforcementEventType.label(): String = when (this) {
    EnforcementEventType.GRANT_AWARDED -> "earned"
    EnforcementEventType.GRACE_USED -> "grace used"
    EnforcementEventType.INTERVENTION_SHOWN -> "wall shown"
    EnforcementEventType.INTERVENTION_DISMISSED -> "wall dismissed"
    EnforcementEventType.NUDGE_SHOWN -> "nudged"
    EnforcementEventType.CLOCK_ROLLBACK -> "clock rolled back"
    EnforcementEventType.CLOCK_FORWARD_JUMP -> "clock jumped forward"
    EnforcementEventType.CLOCK_REBOOT -> "device rebooted"
    EnforcementEventType.CLOCK_TIMEZONE_CHANGE -> "time zone changed"
    EnforcementEventType.MONITORING_STARTED -> "monitoring started"
    EnforcementEventType.MONITORING_STOPPED -> "monitoring stopped"
    EnforcementEventType.UNKNOWN -> "event"
}

private fun EnforcementEvent.headline(): String =
    type.label() + (packageName?.let { " · $it" } ?: "")

private fun EnforcementEvent.icon(): ImageVector = when (type) {
    EnforcementEventType.GRANT_AWARDED -> Icons.Bolt
    EnforcementEventType.GRACE_USED -> Icons.Clock
    EnforcementEventType.INTERVENTION_SHOWN, EnforcementEventType.INTERVENTION_DISMISSED -> Icons.Lock
    EnforcementEventType.NUDGE_SHOWN -> Icons.Notifications
    EnforcementEventType.CLOCK_ROLLBACK, EnforcementEventType.CLOCK_FORWARD_JUMP -> Icons.Warning
    EnforcementEventType.CLOCK_REBOOT -> Icons.Refresh
    EnforcementEventType.CLOCK_TIMEZONE_CHANGE -> Icons.Globe
    EnforcementEventType.MONITORING_STARTED, EnforcementEventType.MONITORING_STOPPED -> Icons.DataUsage
    EnforcementEventType.UNKNOWN -> Icons.Info
}

private fun pluralise(count: Int, noun: String): String =
    if (count == 1) "1 $noun" else "$count ${noun}s"

private fun EnforcementUiState.managedCountLabel(): String =
    "${catalog.managedCount} restricted · ${catalog.totalForegroundMinutes} min across all apps"

/** Per-app view of [com.reclaim.core.domain.model.AppAllowanceStatus] without leaking the domain type. */
data class AppAllowanceView(
    val entitlementMinutes: Int,
    val consumedMinutes: Int,
    val remainingMinutes: Int,
    val sharedMinutesAvailable: Int,
    val overrunMinutes: Int,
    val blocked: Boolean,
)

@Composable
private fun EmptyState(icon: ImageVector, title: String, body: String, action: @Composable () -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null)
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodySmall)
            action()
        }
    }
}

/**
 * Today's challenge tally, and the door to the earn screen.
 *
 * Deliberately a count of *attempts* rather than a count of minutes won: the gap between "opened five,
 * passed two" is the useful signal, and it is the same number the reports show.
 */
@Composable
private fun ChallengesCard(
    opened: Int,
    passed: Int,
    minutes: Int,
    clockSuspect: Boolean,
    onEarn: () -> Unit,
) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Bolt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Challenges today", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Box(Modifier.weight(1f))
                Text("$passed / $opened", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                text = when {
                    clockSuspect -> "Earning is paused while the device clock looks edited."
                    opened == 0 -> "Nothing attempted yet. A challenge trades a few minutes of work for screen " +
                        "time you would otherwise have spent anyway."
                    else -> "$minutes min earned from challenges today."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onEarn, modifier = Modifier.fillMaxWidth()) {
                Text(if (opened == 0) "Earn minutes with a challenge" else "Earn more")
            }
        }
    }
}

private val clockFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun formatClock(wallMillis: Long): String =
    Instant.ofEpochMilli(wallMillis).atZone(ZoneId.systemDefault()).toLocalTime().format(clockFormatter)
