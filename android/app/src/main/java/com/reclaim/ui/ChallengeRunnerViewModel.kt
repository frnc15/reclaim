package com.reclaim.ui

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reclaim.core.domain.engine.ChallengeCatalogue
import com.reclaim.core.domain.engine.ChallengeEvaluator
import com.reclaim.core.domain.engine.ChallengeService
import com.reclaim.core.domain.engine.EnforcementCoordinator
import com.reclaim.core.domain.engine.Submission
import com.reclaim.core.domain.model.Challenge
import com.reclaim.core.domain.model.ChallengeAnswer
import com.reclaim.core.domain.model.ChallengeContent
import com.reclaim.core.domain.model.GrantTarget
import com.reclaim.core.enforcement.InterventionNotifier
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * One challenge in progress.
 *
 * The opening instant is captured from [SystemClock.elapsedRealtime] and is never re-read from the wall
 * clock, which is why a timed task cannot be finished by setting the device time forward: the grader
 * receives that same monotonic instant and compares it against the one it reads at submission.
 */
data class RunnerUiState(
    val loading: Boolean = true,
    val challenge: Challenge? = null,
    val unresolvable: Boolean = false,
    val choice: Int? = null,
    val text: String = "",
    val criteria: List<Boolean> = emptyList(),
    val attested: Boolean = false,
    val remainingSeconds: Long = 0,
    val submission: Submission? = null,
    val busy: Boolean = false,
) {
    val words: Int get() = ChallengeEvaluator.wordCount(text)
    val answered: Boolean get() = submission != null

    /** Only meaningful for timed work: whether the required length has actually elapsed. */
    val timerElapsed: Boolean get() = challenge?.content !is ChallengeContent.TimedTask || remainingSeconds <= 0L

    val canSubmit: Boolean
        get() = !busy && !answered && challenge != null && when (challenge.content) {
            is ChallengeContent.MultipleChoice -> choice != null
            is ChallengeContent.WrittenTask -> words > 0 && criteria.all { it }
            is ChallengeContent.TimedTask -> attested
        }
}

@HiltViewModel
class ChallengeRunnerViewModel @Inject constructor(
    private val challenges: ChallengeService,
    private val catalogue: ChallengeCatalogue,
    private val coordinator: EnforcementCoordinator,
    private val notifier: InterventionNotifier,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val challengeId: String = savedStateHandle.get<String>(ARG_CHALLENGE).orEmpty()
    private val target: GrantTarget =
        GrantTarget.fromKey(savedStateHandle.get<String>(EarnViewModel.ARG_TARGET).orEmpty())

    private val startedAtElapsedMillis = SystemClock.elapsedRealtime()

    private val _state = MutableStateFlow(RunnerUiState())
    val state: StateFlow<RunnerUiState> = _state.asStateFlow()

    /** Set once an outcome has been written, so leaving afterwards is not an abandonment. */
    private var settled = false

    init {
        viewModelScope.launch {
            val snap = runCatching { coordinator.snapshot() }.getOrNull()
            val challenge = snap?.let { runCatching { catalogue.forDay(it.dayKey) }.getOrNull() }
                ?.firstOrNull { it.id == challengeId }
            if (challenge == null) {
                _state.update { it.copy(loading = false, unresolvable = true) }
                return@launch
            }
            _state.update {
                it.copy(
                    loading = false,
                    challenge = challenge,
                    criteria = (challenge.content as? ChallengeContent.WrittenTask)?.criteria?.map { false }.orEmpty(),
                    remainingSeconds = (challenge.content as? ChallengeContent.TimedTask)
                        ?.let { task -> TimeUnit.MINUTES.toSeconds(task.minutes.toLong()) }
                        ?: 0L,
                )
            }
        }
    }

    fun choose(index: Int) = _state.update { if (it.answered) it else it.copy(choice = index) }

    fun type(value: String) = _state.update { if (it.answered) it else it.copy(text = value) }

    fun toggleCriterion(index: Int) = _state.update {
        it.copy(criteria = it.criteria.mapIndexed { i, on -> if (i == index) !on else on })
    }

    fun attest(value: Boolean) = _state.update { if (it.answered) it else it.copy(attested = value) }

    /** Drives the visible countdown. The verdict is recomputed by the grader, not taken from here. */
    fun tick() {
        val timed = _state.value.challenge?.content as? ChallengeContent.TimedTask ?: return
        val elapsed = SystemClock.elapsedRealtime() - startedAtElapsedMillis
        val left = TimeUnit.MINUTES.toMillis(timed.minutes.toLong()) - elapsed
        _state.update { it.copy(remainingSeconds = TimeUnit.MILLISECONDS.toSeconds(left.coerceAtLeast(0L))) }
    }

    fun submit() {
        val current = _state.value
        val challenge = current.challenge ?: return
        if (current.busy || current.answered) return
        val answer = when (challenge.content) {
            is ChallengeContent.MultipleChoice -> current.choice?.let { ChallengeAnswer.Choice(it) }
            is ChallengeContent.WrittenTask -> ChallengeAnswer.Written(current.text, current.criteria)
            is ChallengeContent.TimedTask -> ChallengeAnswer.Timed(current.attested)
        }
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val result = runCatching {
                challenges.submit(challenge, target, startedAtElapsedMillis, answer)
            }.getOrNull()
            settled = result != null
            // A nudge that outlives the minutes it was complaining about reads as a broken app.
            if (result is Submission.Passed) notifier.cancel()
            _state.update { it.copy(busy = false, submission = result) }
        }
    }

    /** Opened and left without an answer. Still history: "opened three, finished one" needs the misses. */
    fun abandon() {
        val challenge = _state.value.challenge ?: return
        if (settled) return
        settled = true
        viewModelScope.launch {
            runCatching { challenges.recordAbandoned(challenge, target, startedAtElapsedMillis) }
        }
    }

    /** Lets a wrong answer be tried again on a different question, not on this one. */
    fun reset() {
        _state.update { it.copy(submission = null, choice = null, attested = false, busy = false) }
        settled = false
    }

    companion object {
        const val ARG_CHALLENGE = "challengeId"
    }
}
