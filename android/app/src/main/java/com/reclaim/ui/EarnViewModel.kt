package com.reclaim.ui

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reclaim.core.data.inventory.AppInventory
import com.reclaim.core.domain.engine.EarnBoard
import com.reclaim.core.domain.engine.ChallengeService
import com.reclaim.core.domain.model.GrantTarget
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the earn screen shows for one target: the board, plus what the target is actually called. */
data class EarnUiState(
    val loading: Boolean = true,
    val board: EarnBoard? = null,
    val targetLabel: String = "",
    val notice: String? = null,
)

/**
 * Drives the list of challenges available for one grant target.
 *
 * The board is re-read rather than cached in state: the caps that decide what may still be offered depend
 * on minutes consumed since the screen was opened, and an offer that turns out to be unpayable is worse
 * than no offer.
 */
@HiltViewModel
class EarnViewModel @Inject constructor(
    private val challenges: ChallengeService,
    private val inventory: AppInventory,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val target: GrantTarget = GrantTarget.fromKey(savedStateHandle.get<String>(ARG_TARGET).orEmpty())

    private val _state = MutableStateFlow(EarnUiState())
    val state: StateFlow<EarnUiState> = _state.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            val label = when (val t = target) {
                is GrantTarget.App -> inventory.labelFor(t.packageName)
                GrantTarget.EntertainmentPool -> "the shared pool"
            }
            val board = runCatching { challenges.boardFor(target) }.getOrNull()
            _state.update {
                it.copy(
                    loading = false,
                    targetLabel = label,
                    board = board,
                    notice = if (board == null) "The ledger could not be read. Pull to try again." else it.notice,
                )
            }
        }
    }

    fun consumeNotice() = _state.update { it.copy(notice = null) }

    companion object {
        const val ARG_TARGET = "target"
    }
}
