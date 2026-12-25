package com.wisephone.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.wisephone.claude.ClaudeClient
import com.wisephone.claude.ClaudeException
import com.wisephone.data.AppDatabase
import com.wisephone.data.SecretStore
import com.wisephone.data.SettingsRepository
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val repo: SettingsRepository,
    private val secrets: SecretStore,
    private val changes: PolicyChanges,
    private val claude: ClaudeClient,
    private val db: AppDatabase,
) : ViewModel() {

    val settings = repo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val blockLog = db.blockLog().recent().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val cacheCount = db.filterDecisions().count().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /** Ticks every 15s so pending-change countdowns stay current. */
    val now = flow {
        while (true) {
            emit(System.currentTimeMillis()); delay(15_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), System.currentTimeMillis())

    private val _apiKeyMasked = MutableStateFlow(SecretStore.mask(secrets.get(SecretStore.Key.ANTHROPIC_API_KEY)))
    val apiKeyMasked = _apiKeyMasked.asStateFlow()
    private val _meTokenMasked = MutableStateFlow(SecretStore.mask(secrets.get(SecretStore.Key.MANAGEENGINE_TOKEN)))
    val meTokenMasked = _meTokenMasked.asStateFlow()

    /** Short status line shown as a snackbar-like message. */
    private val _message = MutableStateFlow<String?>(null)
    val message = _message.asStateFlow()

    private val _testing = MutableStateFlow(false)
    val testing = _testing.asStateFlow()

    fun dismissMessage() { _message.value = null }

    // ----- Keys -----

    fun saveApiKey(key: String) {
        secrets.set(SecretStore.Key.ANTHROPIC_API_KEY, key)
        _apiKeyMasked.value = SecretStore.mask(secrets.get(SecretStore.Key.ANTHROPIC_API_KEY))
        _message.value = "API key saved."
    }

    fun saveMeToken(token: String) {
        secrets.set(SecretStore.Key.MANAGEENGINE_TOKEN, token)
        _meTokenMasked.value = SecretStore.mask(secrets.get(SecretStore.Key.MANAGEENGINE_TOKEN))
        _message.value = "ManageEngine token saved."
    }

    fun saveModel(model: String) = launchWithMessage("Model saved.") { repo.setModel(model) }
    fun saveMeServerUrl(url: String) = launchWithMessage("Server URL saved.") { repo.setMeServerUrl(url) }
    fun saveMeDeviceId(id: String) = launchWithMessage("Device ID saved.") { repo.setMeDeviceId(id) }

    fun testConnection() {
        viewModelScope.launch {
            _testing.value = true
            _message.value = try {
                val reply = claude.send(
                    system = "You are a connection test. Reply with one short friendly sentence.",
                    userMessage = "Say hello to the Wisephone.",
                    effort = "low",
                    maxTokens = 2000,
                )
                "Connected to ${settings.value?.model}: ${reply.text}"
            } catch (e: ClaudeException) {
                e.message
            }
            _testing.value = false
        }
    }

    // ----- Policies (all routed through PolicyChanges) -----

    fun setBrowsingPolicy(text: String) = launchOutcome { changes.setBrowsingPolicy(text) }
    fun setAppPolicy(text: String) = launchOutcome { changes.setAppPolicy(text) }
    fun addAllowlist(domain: String) = launchOutcome { changes.addAllowlist(domain) }
    fun removeAllowlist(domain: String) = launchOutcome { changes.removeAllowlist(domain) }
    fun addBlocklist(domain: String) = launchOutcome { changes.addBlocklist(domain) }
    fun removeBlocklist(domain: String) = launchOutcome { changes.removeBlocklist(domain) }
    fun setCooldownHours(h: Int) = launchOutcome { changes.setCooldownHours(h) }
    fun setCacheTtlDays(d: Int) = launchOutcome { changes.setCacheTtlDays(d) }

    fun cancelPending(id: String) = launchWithMessage("Pending change cancelled.") { changes.cancel(id) }
    fun confirmPending(id: String) = viewModelScope.launch {
        _message.value = if (changes.confirm(id)) "Change applied." else "This change isn't ready yet."
    }

    // ----- History -----

    fun clearSearchHistory() = launchWithMessage("Search history cleared.") { db.searchHistory().clear() }
    fun clearBlockLog() = launchWithMessage("Block log cleared.") { db.blockLog().clear() }
    fun clearAppRequests() = launchWithMessage("App request log cleared.") { db.appRequests().clear() }
    fun clearDecisionCache() = launchWithMessage("Filter cache cleared.") { db.filterDecisions().clear() }

    // ----- Export / import -----

    suspend fun exportJson(): String = changes.exportJson()

    fun importJson(text: String) = viewModelScope.launch {
        _message.value = try {
            changes.importJson(text)
        } catch (e: Exception) {
            "Import failed: that file isn't a Wisephone settings export."
        }
    }

    fun showMessage(text: String) { _message.value = text }

    private fun launchWithMessage(msg: String, block: suspend () -> Unit) {
        viewModelScope.launch { block(); _message.value = msg }
    }

    private fun launchOutcome(block: suspend () -> PolicyChanges.Outcome) {
        viewModelScope.launch {
            _message.value = when (block()) {
                PolicyChanges.Outcome.APPLIED -> "Applied."
                PolicyChanges.Outcome.QUEUED -> "This loosens a restriction, so it's queued. Confirm it after 24 hours."
                PolicyChanges.Outcome.NO_CHANGE -> "Nothing to change."
            }
        }
    }
}
