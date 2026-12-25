package com.wisephone.apps

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wisephone.claude.ClaudeException
import com.wisephone.data.AppRequestEntry
import com.wisephone.data.AppRequestStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AppsUiState(
    val query: String = "",
    val reason: String = "",
    val busy: String? = null,
    val candidates: List<AppCandidate> = emptyList(),
    val lastResult: AppRequestEntry? = null,
    val error: String? = null,
)

class AppsViewModel(private val repo: AppsRepository) : ViewModel() {

    private val _state = MutableStateFlow(AppsUiState())
    val state = _state.asStateFlow()

    val requests = repo.requests.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val installer get() = repo.installer

    /** Bumped by the poller so install checklists re-read the phone's package state. */
    private val _tick = MutableStateFlow(0L)
    val tick = _tick.asStateFlow()

    init {
        // While anything is installing or being removed, check the phone every 10 seconds.
        viewModelScope.launch {
            while (true) {
                val active = requests.value.filter {
                    it.status == AppRequestStatus.INSTALLING || it.status == AppRequestStatus.REMOVING
                }
                if (active.isNotEmpty()) repo.refreshStatuses(active)
                _tick.value = System.currentTimeMillis()
                delay(10_000)
            }
        }
    }

    fun onQueryChange(q: String) = _state.update { it.copy(query = q) }
    fun onReasonChange(r: String) = _state.update { it.copy(reason = r) }

    fun findApps() {
        val s = _state.value
        if (s.query.isBlank() || s.reason.isBlank()) {
            _state.update { it.copy(error = "Say what app you need and why.") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = "Looking up apps…", error = null, candidates = emptyList(), lastResult = null) }
            try {
                val found = repo.findCandidates(s.query.trim(), s.reason.trim())
                when {
                    found.isEmpty() -> _state.update { it.copy(busy = null, error = "Couldn't find a matching app.") }
                    found.size == 1 -> evaluate(found.first())
                    else -> _state.update { it.copy(busy = null, candidates = found) }
                }
            } catch (e: ClaudeException) {
                _state.update { it.copy(busy = null, error = e.message) }
            }
        }
    }

    fun choose(candidate: AppCandidate) = viewModelScope.launch { evaluate(candidate) }

    private suspend fun evaluate(candidate: AppCandidate) {
        _state.update { it.copy(busy = "Reviewing ${candidate.name}…", candidates = emptyList()) }
        try {
            val result = repo.submit(candidate, _state.value.query.trim(), _state.value.reason.trim())
            _state.update { AppsUiState(lastResult = result) }
        } catch (e: ClaudeException) {
            _state.update { it.copy(busy = null, error = e.message) }
        }
    }

    fun reconfirm(id: Long) = viewModelScope.launch {
        repo.reconfirm(id)?.let { msg -> _state.update { it.copy(error = msg) } }
    }

    fun cancel(id: Long) = viewModelScope.launch { repo.cancel(id) }
    fun remove(id: Long) = viewModelScope.launch { repo.requestRemoval(id) }
    fun refreshNow() = viewModelScope.launch {
        repo.refreshStatuses(requests.value)
        _tick.value = System.currentTimeMillis()
    }
    fun dismissResult() = _state.update { it.copy(lastResult = null, error = null) }
}
