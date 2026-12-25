package com.wisephone.settings

import com.wisephone.data.Defaults
import com.wisephone.data.FilterDecisionDao
import com.wisephone.data.PendingChange
import com.wisephone.data.PendingType
import com.wisephone.data.SettingsRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * The single place that changes policy settings, so the "friction on loosening" rule is enforced
 * consistently:
 *
 * - Changes that TIGHTEN (add to blocklist, remove from allowlist, longer cooldown, shorter cache
 *   TTL) apply immediately.
 * - Changes that LOOSEN (any policy text edit, allowlist add, blocklist remove, shorter cooldown,
 *   longer cache TTL) are queued as [PendingChange]s. They can only be confirmed after
 *   [Defaults.LOOSEN_DELAY_MS] has passed, and must be confirmed by hand.
 */
class PolicyChanges(
    private val settings: SettingsRepository,
    private val decisions: FilterDecisionDao,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Outcome { APPLIED, QUEUED, NO_CHANGE }

    suspend fun setBrowsingPolicy(text: String): Outcome {
        val t = text.trim()
        if (t.isEmpty() || t == settings.current().browsingPolicy) return Outcome.NO_CHANGE
        return queue(PendingType.BROWSING_POLICY, t)
    }

    suspend fun setAppPolicy(text: String): Outcome {
        val t = text.trim()
        if (t.isEmpty() || t == settings.current().appPolicy) return Outcome.NO_CHANGE
        return queue(PendingType.APP_POLICY, t)
    }

    suspend fun addAllowlist(domain: String): Outcome {
        val d = normalizeDomain(domain) ?: return Outcome.NO_CHANGE
        if (d in settings.current().allowlist) return Outcome.NO_CHANGE
        return queue(PendingType.ALLOWLIST_ADD, d)
    }

    suspend fun removeAllowlist(domain: String): Outcome {
        settings.setAllowlist(settings.current().allowlist - domain)
        return Outcome.APPLIED
    }

    suspend fun addBlocklist(domain: String): Outcome {
        val d = normalizeDomain(domain) ?: return Outcome.NO_CHANGE
        val s = settings.current()
        if (d in s.blocklist) return Outcome.NO_CHANGE
        settings.setBlocklist(s.blocklist + d)
        return Outcome.APPLIED
    }

    suspend fun removeBlocklist(domain: String): Outcome {
        if (domain !in settings.current().blocklist) return Outcome.NO_CHANGE
        return queue(PendingType.BLOCKLIST_REMOVE, domain)
    }

    suspend fun setCooldownHours(hours: Int): Outcome {
        val h = hours.coerceAtLeast(0)
        val current = settings.current().cooldownHours
        return when {
            h == current -> Outcome.NO_CHANGE
            h > current -> { settings.setCooldownHours(h); Outcome.APPLIED }
            else -> queue(PendingType.COOLDOWN_HOURS, h.toString())
        }
    }

    suspend fun setCacheTtlDays(days: Int): Outcome {
        val d = days.coerceAtLeast(1)
        val current = settings.current().cacheTtlDays
        return when {
            d == current -> Outcome.NO_CHANGE
            d < current -> { settings.setCacheTtlDays(d); Outcome.APPLIED }
            else -> queue(PendingType.CACHE_TTL_DAYS, d.toString())
        }
    }

    suspend fun cancel(id: String) {
        settings.setPendingChanges(settings.current().pendingChanges.filterNot { it.id == id })
    }

    /** Apply a pending change. Does nothing if its delay hasn't elapsed yet. */
    suspend fun confirm(id: String): Boolean {
        val pending = settings.current().pendingChanges
        val change = pending.find { it.id == id } ?: return false
        if (now() < change.effectiveAt) return false
        apply(change)
        settings.setPendingChanges(settings.current().pendingChanges.filterNot { it.id == id })
        return true
    }

    // ---------- Export / import (no secrets) ----------

    @Serializable
    data class Export(
        val model: String,
        val browsingPolicy: String,
        val appPolicy: String,
        val allowlist: List<String>,
        val blocklist: List<String>,
        val cooldownHours: Int,
        val cacheTtlDays: Int,
        val meServerUrl: String,
        val meDeviceId: String,
    )

    suspend fun exportJson(): String {
        val s = settings.current()
        return json.encodeToString(
            Export.serializer(),
            Export(s.model, s.browsingPolicy, s.appPolicy, s.allowlist.sorted(), s.blocklist.sorted(),
                s.cooldownHours, s.cacheTtlDays, s.meServerUrl, s.meDeviceId),
        )
    }

    /** Import goes through the same rules: tightening applies now, loosening is queued. */
    suspend fun importJson(text: String): String {
        val e = json.decodeFromString(Export.serializer(), text)
        val s = settings.current()
        val outcomes = mutableListOf<Outcome>()
        if (e.model.isNotBlank()) settings.setModel(e.model)
        if (e.meServerUrl.isNotBlank()) settings.setMeServerUrl(e.meServerUrl)
        if (e.meDeviceId.isNotBlank()) settings.setMeDeviceId(e.meDeviceId)
        outcomes += setBrowsingPolicy(e.browsingPolicy)
        outcomes += setAppPolicy(e.appPolicy)
        e.blocklist.forEach { outcomes += addBlocklist(it) }
        (s.blocklist - e.blocklist.toSet()).forEach { outcomes += removeBlocklist(it) }
        e.allowlist.forEach { outcomes += addAllowlist(it) }
        (s.allowlist - e.allowlist.toSet()).forEach { outcomes += removeAllowlist(it) }
        outcomes += setCooldownHours(e.cooldownHours)
        outcomes += setCacheTtlDays(e.cacheTtlDays)
        val applied = outcomes.count { it == Outcome.APPLIED }
        val queued = outcomes.count { it == Outcome.QUEUED }
        return "Imported: $applied change(s) applied now, $queued loosening change(s) queued for 24h."
    }

    // ---------- internals ----------

    private suspend fun queue(type: PendingType, value: String): Outcome {
        val t = now()
        // Replace any earlier pending change of the same kind for the same target, which also
        // restarts its clock (so you can't pre-queue a change and edit it later).
        val existing = settings.current().pendingChanges.filterNot {
            it.type == type && (type in SINGLE_VALUE_TYPES || it.value == value)
        }
        val change = PendingChange(UUID.randomUUID().toString(), type, value, t, t + Defaults.LOOSEN_DELAY_MS)
        settings.setPendingChanges(existing + change)
        return Outcome.QUEUED
    }

    private suspend fun apply(change: PendingChange) {
        val s = settings.current()
        when (change.type) {
            PendingType.BROWSING_POLICY -> {
                settings.setBrowsingPolicy(change.value)
                decisions.clear() // old decisions were made under the old policy
            }
            PendingType.APP_POLICY -> settings.setAppPolicy(change.value)
            PendingType.ALLOWLIST_ADD -> settings.setAllowlist(s.allowlist + change.value)
            PendingType.BLOCKLIST_REMOVE -> settings.setBlocklist(s.blocklist - change.value)
            PendingType.COOLDOWN_HOURS -> settings.setCooldownHours(change.value.toInt())
            PendingType.CACHE_TTL_DAYS -> settings.setCacheTtlDays(change.value.toInt())
        }
    }

    private fun normalizeDomain(input: String): String? =
        input.trim().lowercase()
            .removePrefix("https://").removePrefix("http://").removePrefix("www.")
            .substringBefore('/')
            .takeIf { it.contains('.') && !it.contains(' ') }

    private companion object {
        val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
        val SINGLE_VALUE_TYPES = setOf(
            PendingType.BROWSING_POLICY, PendingType.APP_POLICY, PendingType.COOLDOWN_HOURS, PendingType.CACHE_TTL_DAYS,
        )
    }
}

fun PendingChange.describe(): String = when (type) {
    PendingType.BROWSING_POLICY -> "Change browsing policy"
    PendingType.APP_POLICY -> "Change app policy"
    PendingType.ALLOWLIST_ADD -> "Allow $value"
    PendingType.BLOCKLIST_REMOVE -> "Unblock $value"
    PendingType.COOLDOWN_HOURS -> "Shorten app cooldown to ${value}h"
    PendingType.CACHE_TTL_DAYS -> "Lengthen filter cache to ${value} days"
}
