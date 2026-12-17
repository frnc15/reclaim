package com.reclaim.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reclaim.core.domain.engine.ChallengeOffer
import com.reclaim.core.domain.engine.label
import com.reclaim.core.domain.model.ChallengeDifficulty

/**
 * The offers for one grant target, and the honest reason when there are none.
 *
 * Rewards are shown as they will actually be paid — the selector has already trimmed anything the caps
 * would cut — because discovering at payout that a 15-minute challenge was worth 4 is the fastest way to
 * stop someone doing the next one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EarnScreen(
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    viewModel: EarnViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Coming back from a runner re-uses this entry, so the board is re-read: the grant that just landed
    // has to show up in the tally and trim the offers before anyone is promised minutes that are gone.
    LaunchedEffect(Unit) { viewModel.load() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Earn minutes", style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "for ${state.targetLabel}",
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Back, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = viewModel::load) {
                        Icon(Icons.Refresh, contentDescription = "Refresh")
                    }
                },
            )
        },
    ) { padding ->
        val board = state.board
        if (state.loading || board == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(if (state.loading) "Reading today's ledger…" else state.notice ?: "Nothing to show.")
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Headline(board.headroomMinutes, board.earnedTodayMinutes, board.capMinutes) }
            item { Tally(board.attemptsToday, board.passedToday, board.minutesFromChallengesToday) }
            board.blocked?.let { blocked ->
                item {
                    NoticeCard(
                        tone = NoticeTone.Warn,
                        icon = Icons.Lock,
                        title = "Earning is closed right now",
                        body = blocked.detail,
                    )
                }
            }
            if (board.offers.isNotEmpty()) {
                item { SectionHeader("Choose one", "each pays into ${state.targetLabel}") }
            }
            items(board.offers, key = { it.challenge.id }) { offer ->
                OfferCard(offer = offer, onStart = { onOpen(offer.challenge.id) })
            }
            if (board.offers.isEmpty() && board.blocked == null) {
                item {
                    NoticeCard(
                        tone = NoticeTone.Info,
                        icon = Icons.Info,
                        title = "Nothing left that fits",
                        body = "Every challenge in today's set is either done already or worth more than the " +
                            "minutes still available. Wait for the cap to reset, or raise the daily maximum " +
                            "in Settings.",
                    )
                }
            }
            item {
                Text(
                    text = "Programming and knowledge questions are graded on the device. Physical, focus and " +
                        "creative work is timed and attested — the app can measure how long it took, not what " +
                        "you did. The caps are what keep that trade worth having.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            item { TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Back to today") } }
        }
    }
}

@Composable
private fun Headline(headroomMinutes: Int, earnedToday: Int, cap: Int) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Nothing is claimed about *why* there is no room: the notice below names the cap, and this
            // screen has no business guessing between the day's ceiling and one app's own limit.
            Text(
                text = when {
                    headroomMinutes > 0 -> "$headroomMinutes min still available today"
                    earnedToday == 0 -> "No minutes can be earned right now"
                    else -> "Today's earning cap is spent"
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "$earnedToday of $cap min earned",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Tally(attempts: Int, passed: Int, minutes: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        Stat("$attempts", "opened")
        Stat("$passed", "passed")
        Stat("$minutes", "min earned")
    }
}

@Composable
private fun RowScope.Stat(value: String, label: String) {
    OutlinedCard(Modifier.weight(1f)) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun OfferCard(offer: ChallengeOffer, onStart: () -> Unit) {
    val challenge = offer.challenge
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = challenge.category.label(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = challenge.difficulty.label(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(1.dp))
            }
            Text(challenge.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (challenge.summary.isNotBlank()) {
                Text(
                    challenge.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Clock, contentDescription = null, modifier = Modifier.width(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("~${challenge.estimatedMinutes} min", style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.width(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Bolt, contentDescription = null, modifier = Modifier.width(14.dp))
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = if (offer.trimmed) "+${offer.paysMinutes} min (trimmed)" else "+${offer.paysMinutes} min",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.width(1.dp))
                Box(Modifier.weight(1f))
                Button(onClick = onStart) { Text("Start") }
            }
        }
    }
}

private fun ChallengeDifficulty.label(): String = when (this) {
    ChallengeDifficulty.BEGINNER -> "beginner"
    ChallengeDifficulty.INTERMEDIATE -> "intermediate"
    ChallengeDifficulty.ADVANCED -> "advanced"
}
