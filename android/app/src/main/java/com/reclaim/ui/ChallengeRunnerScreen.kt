package com.reclaim.ui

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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reclaim.core.domain.engine.EvaluationFailure
import com.reclaim.core.domain.engine.Submission
import com.reclaim.core.domain.engine.label
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeContent
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * The screen a challenge is actually done on.
 *
 * Each content type gets its own input because what is being asked is different: one right answer, some
 * writing that has to reach a length, or time spent away from the phone. Only the first of those is
 * verified by the app; the other two say so on screen rather than pretending otherwise.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChallengeRunnerScreen(
    onExit: () -> Unit,
    onDone: () -> Unit,
    viewModel: ChallengeRunnerViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The countdown has to keep moving while the screen is open, and stop when it is not: a timed task is
    // measured from the monotonic clock anyway, so a paused ticker only costs an unfilled number.
    LaunchedEffect(state.challenge, state.answered) {
        if (state.challenge?.content is ChallengeContent.TimedTask && !state.answered) {
            while (true) {
                viewModel.tick()
                delay(1_000)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            state.challenge?.category?.label() ?: "Challenge",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        state.challenge?.let {
                            Text(
                                "pays +${it.rewardMinutes} min · ~${it.estimatedMinutes} min",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { viewModel.abandon(); onExit() }) {
                        Icon(Icons.Back, contentDescription = "Leave")
                    }
                },
            )
        },
    ) { padding ->
        val challenge = state.challenge
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                state.loading -> Centered("Loading…")
                challenge == null -> Column(
                    Modifier.padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "This challenge is not in today's set.",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "Either the day rolled over while it was open, or the entry is missing from the bank.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(onClick = onExit) { Text("Back to the offers") }
                }

                state.submission != null -> ResultPanel(state = state, onExit = onExit, onDone = onDone, onRetry = viewModel::reset)
                else -> ChallengeBody(
                    challenge = challenge,
                    state = state,
                    onChoose = viewModel::choose,
                    onType = viewModel::type,
                    onToggle = viewModel::toggleCriterion,
                    onAttest = viewModel::attest,
                    onSubmit = viewModel::submit,
                )
            }
        }
    }
}

@Composable
private fun ChallengeBody(
    challenge: Challenge,
    state: RunnerUiState,
    onChoose: (Int) -> Unit,
    onType: (String) -> Unit,
    onToggle: (Int) -> Unit,
    onAttest: (Boolean) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(challenge.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(challenge.instructions, style = MaterialTheme.typography.bodyMedium)

        when (val content = challenge.content) {
            is ChallengeContent.MultipleChoice -> ChoiceForm(content, state.choice, onChoose)
            is ChallengeContent.WrittenTask -> WrittenForm(content, state, onType, onToggle)
            is ChallengeContent.TimedTask -> TimedForm(content, state, onAttest)
        }

        OutlinedCard {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "How this is judged",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(challenge.evaluationCriteria, style = MaterialTheme.typography.bodySmall)
            }
        }

        if (state.busy) {
            Centered("Grading…")
        } else {
            Button(
                onClick = onSubmit,
                enabled = state.canSubmit,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (challenge.content is ChallengeContent.TimedTask) "Claim minutes" else "Submit")
            }
        }
    }
}

@Composable
private fun ChoiceForm(
    content: ChallengeContent.MultipleChoice,
    selected: Int?,
    onChoose: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(content.prompt, style = MaterialTheme.typography.bodyLarge)
        content.code?.let { snippet ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        content.options.forEachIndexed { index, option ->
            Card(Modifier.fillMaxWidth().clickable { onChoose(index) }) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.RadioButton(
                        selected = selected == index,
                        onClick = { onChoose(index) },
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(option, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

@Composable
private fun WrittenForm(
    content: ChallengeContent.WrittenTask,
    state: RunnerUiState,
    onType: (String) -> Unit,
    onToggle: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(content.prompt, style = MaterialTheme.typography.bodyLarge)
        OutlinedTextField(
            value = state.text,
            onValueChange = onType,
            minLines = 8,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Write it here.") },
        )
        val enough = state.words >= content.minWords
        Text(
            text = "${state.words} of ${content.minWords} words",
            style = MaterialTheme.typography.labelMedium,
            color = if (enough) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Tick only what you actually did. The app cannot read your meaning, so this is the part you are " +
                "confirming — and it has to take longer than it would to paste.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content.criteria.forEachIndexed { index, criterion ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = state.criteria.getOrElse(index) { false }, onCheckedChange = { onToggle(index) })
                Text(criterion, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun TimedForm(
    content: ChallengeContent.TimedTask,
    state: RunnerUiState,
    onAttest: (Boolean) -> Unit,
) {
    val total = content.minutes * 60
    val done = state.timerElapsed
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(content.prompt, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(6.dp))
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(168.dp)) {
            CircularProgressIndicator(
                progress = { 1f - state.remainingSeconds.toFloat() / total.toFloat() },
                strokeWidth = 8.dp,
                color = if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                text = "%d:%02d".format(Locale.US, state.remainingSeconds / 60, state.remainingSeconds % 60),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Text(
            text = if (done) "Time is up." else "Put the phone down. This clock runs on uptime, not on the " +
                "device time, so changing the clock will not finish it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = state.attested, onCheckedChange = onAttest, enabled = done)
            Text(content.attestation, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun ResultPanel(state: RunnerUiState, onExit: () -> Unit, onDone: () -> Unit, onRetry: () -> Unit) {
    when (val result = state.submission) {
        is Submission.Passed -> NoticeCard(
            tone = NoticeTone.Good,
            icon = Icons.Check,
            title = if (result.minutes > 0) "+${result.minutes} minutes granted" else "Graded as done",
            body = if (result.minutes > 0) {
                "The ledger has it. Switch back to the app and the wall is gone — these minutes expire with today."
            } else {
                "You earned it, but nothing was paid: see the reason below."
            },
            action = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onExit) { Text("Back to the offers") }
                    TextButton(onClick = onDone) { Text("Back to today") }
                }
            },
        )

        is Submission.Failed -> NoticeCard(
            tone = NoticeTone.Warn,
            icon = Icons.Warning,
            title = "Not this time",
            body = result.verdict.detail + if (result.verdict.reason == EvaluationFailure.WRONG_ANSWER) {
                " That question is spent for today, so the next one will be different."
            } else {
                ""
            },
            action = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onExit) { Text("Back to the offers") }
                    if (result.verdict.reason == EvaluationFailure.RAN_SHORT) {
                        TextButton(onClick = onRetry) { Text("Keep going") }
                    }
                }
            },
        )

        is Submission.Refused -> NoticeCard(
            tone = NoticeTone.Warn,
            icon = Icons.Info,
            title = "Done, but not paid",
            body = result.detail,
            action = { Button(onClick = onDone) { Text("Back to today") } },
        )

        null -> Unit
    }
}

@Composable
private fun Centered(text: String) {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
