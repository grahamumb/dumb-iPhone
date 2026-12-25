package com.wisephone.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wisephone.claude.ClaudeException
import com.wisephone.claude.ClaudeReply
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val busy: String? = null, // non-null = what we're doing ("Thinking…")
    val answeredQuery: String? = null,
    val answer: ClaudeReply? = null,
    val error: String? = null,
)

/** How the user submitted: let Claude decide, or force one mode. */
enum class SearchMode { AUTO, ANSWER, NAVIGATE }

class SearchViewModel(private val repo: SearchRepository) : ViewModel() {

    private val _state = MutableStateFlow(SearchUiState())
    val state = _state.asStateFlow()

    val recent = repo.recent.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** One-shot "open this URL in the browser" events for the screen to act on. */
    private val _openUrl = Channel<String>(Channel.BUFFERED)
    val openUrl = _openUrl.receiveAsFlow()

    private var job: Job? = null

    fun onQueryChange(q: String) = _state.update { it.copy(query = q) }

    fun submit(mode: SearchMode, queryOverride: String? = null) {
        val query = (queryOverride ?: _state.value.query).trim()
        if (query.isEmpty()) return
        job?.cancel()
        _state.update { it.copy(query = query, error = null) }
        job = viewModelScope.launch {
            try {
                repo.remember(query)
                when (mode) {
                    SearchMode.ANSWER -> answer(query)
                    SearchMode.NAVIGATE -> {
                        setBusy("Finding the page…")
                        val url = repo.findUrl(query)
                        if (url == null) fail("Couldn't find a page for that.") else open(url)
                    }
                    SearchMode.AUTO -> {
                        setBusy("Thinking…")
                        when (val route = repo.route(query)) {
                            is Route.Navigate -> open(route.url)
                            Route.Answer -> answer(query)
                        }
                    }
                }
            } catch (e: ClaudeException) {
                fail(e.message ?: "Something went wrong.")
            }
        }
    }

    fun clearHistory() = viewModelScope.launch { repo.clearHistory() }

    fun clearAnswer() = _state.update { it.copy(answer = null, answeredQuery = null, error = null) }

    private suspend fun answer(query: String) {
        setBusy("Searching…")
        val reply = repo.answer(query)
        _state.update { it.copy(busy = null, answer = reply, answeredQuery = query) }
    }

    private suspend fun open(url: String) {
        _state.update { it.copy(busy = null) }
        _openUrl.send(url)
    }

    private fun setBusy(label: String) = _state.update { it.copy(busy = label) }
    private fun fail(message: String) = _state.update { it.copy(busy = null, error = message) }
}
