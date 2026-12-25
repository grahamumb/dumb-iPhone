package com.wisephone.data

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

private val Context.dataStore by preferencesDataStore(name = "settings")

/** Everything in Settings that is NOT a secret. Secrets live in [SecretStore]. */
data class Settings(
    val model: String,
    val browsingPolicy: String,
    val appPolicy: String,
    val allowlist: Set<String>,
    val blocklist: Set<String>,
    val cooldownHours: Int,
    val cacheTtlDays: Int,
    val meServerUrl: String,
    val meDeviceId: String,
    val pendingChanges: List<PendingChange>,
)

/** A loosening change waiting out its delay. See settings/PolicyChanges.kt. */
@Serializable
data class PendingChange(
    val id: String,
    val type: PendingType,
    val value: String,
    val createdAt: Long,
    val effectiveAt: Long,
)

@Serializable
enum class PendingType { BROWSING_POLICY, APP_POLICY, ALLOWLIST_ADD, BLOCKLIST_REMOVE, COOLDOWN_HOURS, CACHE_TTL_DAYS }

/**
 * Raw read/write access to settings. UI code should go through PolicyChanges for anything that
 * can loosen restrictions, so the 24h delay is enforced in one place.
 */
class SettingsRepository(private val context: Context) {

    val settings: Flow<Settings> = context.dataStore.data.map { it.toSettings() }

    suspend fun current(): Settings = settings.first()

    suspend fun setModel(model: String) = edit { it[MODEL] = model.trim() }
    suspend fun setBrowsingPolicy(text: String) = edit { it[BROWSING_POLICY] = text }
    suspend fun setAppPolicy(text: String) = edit { it[APP_POLICY] = text }
    suspend fun setAllowlist(domains: Set<String>) = edit { it[ALLOWLIST] = domains }
    suspend fun setBlocklist(domains: Set<String>) = edit { it[BLOCKLIST] = domains }
    suspend fun setCooldownHours(hours: Int) = edit { it[COOLDOWN_HOURS] = hours }
    suspend fun setCacheTtlDays(days: Int) = edit { it[CACHE_TTL_DAYS] = days }
    suspend fun setMeServerUrl(url: String) = edit { it[ME_SERVER_URL] = url.trim() }
    suspend fun setMeDeviceId(id: String) = edit { it[ME_DEVICE_ID] = id.trim() }

    suspend fun setPendingChanges(changes: List<PendingChange>) = edit {
        it[PENDING] = json.encodeToString(ListSerializer(PendingChange.serializer()), changes)
    }

    private suspend fun edit(block: (MutablePreferences) -> Unit) {
        context.dataStore.edit { block(it) }
    }

    private fun Preferences.toSettings() = Settings(
        model = this[MODEL] ?: Defaults.MODEL,
        browsingPolicy = this[BROWSING_POLICY] ?: Defaults.BROWSING_POLICY,
        appPolicy = this[APP_POLICY] ?: Defaults.APP_POLICY,
        allowlist = this[ALLOWLIST] ?: emptySet(),
        blocklist = this[BLOCKLIST] ?: emptySet(),
        cooldownHours = this[COOLDOWN_HOURS] ?: Defaults.COOLDOWN_HOURS,
        cacheTtlDays = this[CACHE_TTL_DAYS] ?: Defaults.CACHE_TTL_DAYS,
        meServerUrl = this[ME_SERVER_URL] ?: "",
        meDeviceId = this[ME_DEVICE_ID] ?: "",
        pendingChanges = this[PENDING]?.let {
            runCatching { json.decodeFromString(ListSerializer(PendingChange.serializer()), it) }.getOrNull()
        } ?: emptyList(),
    )

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        val MODEL = stringPreferencesKey("model")
        val BROWSING_POLICY = stringPreferencesKey("browsing_policy")
        val APP_POLICY = stringPreferencesKey("app_policy")
        val ALLOWLIST = stringSetPreferencesKey("allowlist")
        val BLOCKLIST = stringSetPreferencesKey("blocklist")
        val COOLDOWN_HOURS = intPreferencesKey("cooldown_hours")
        val CACHE_TTL_DAYS = intPreferencesKey("cache_ttl_days")
        val ME_SERVER_URL = stringPreferencesKey("me_server_url")
        val ME_DEVICE_ID = stringPreferencesKey("me_device_id")
        val PENDING = stringPreferencesKey("pending_changes")
    }
}

object Defaults {
    const val MODEL = "claude-opus-5"
    const val COOLDOWN_HOURS = 24
    const val CACHE_TTL_DAYS = 7

    /** How long a loosening change waits before it can be confirmed. Deliberately not a setting. */
    const val LOOSEN_DELAY_MS = 24L * 60 * 60 * 1000

    const val BROWSING_POLICY =
        "Allow reference, documentation, how-to, shopping, maps, banking, travel, and work tools. " +
            "Block social media feeds, short-form video, infinite-scroll news, and entertainment streaming. " +
            "Allow specific pages on otherwise-blocked sites when the purpose is clearly practical " +
            "(for example a specific YouTube tutorial)."

    const val APP_POLICY =
        "Approve utilities, transit, parking, banking, travel, health, work, and single-purpose tools. " +
            "Deny social media, short-form video, games, dating, gambling, alternative web browsers, VPNs, " +
            "and app stores. Put anything with an infinite feed or heavy engagement design into cooldown."
}
