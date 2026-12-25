package com.wisephone.apps

import com.wisephone.claude.ClaudeClient
import com.wisephone.claude.ClaudeClient.Companion.enumProp
import com.wisephone.claude.ClaudeClient.Companion.objectSchema
import com.wisephone.claude.ClaudeClient.Companion.stringProp
import com.wisephone.claude.ClaudeException
import com.wisephone.claude.str
import com.wisephone.data.AppRequestDao
import com.wisephone.data.AppRequestEntry
import com.wisephone.data.AppRequestStatus
import com.wisephone.data.SettingsRepository
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

data class AppCandidate(
    val name: String,
    val packageName: String,
    val developer: String,
    val category: String,
    val summary: String,
)

class AppsRepository(
    private val claude: ClaudeClient,
    private val dao: AppRequestDao,
    private val settings: SettingsRepository,
    val installer: AppInstaller,
) {
    val requests = dao.all()

    /** Resolve a free-text request to up to 3 real Play Store apps, using web search. */
    suspend fun findCandidates(query: String, reason: String): List<AppCandidate> {
        val reply = claude.send(
            system = RESOLVE_SYSTEM_PROMPT,
            userMessage = "Request: $query\nReason: $reason",
            webSearch = true,
            effort = "medium",
        )
        val json = ClaudeClient.parseJsonObject(reply.text)
        val list = json["candidates"]?.jsonArray ?: throw ClaudeException("Couldn't identify an app for that.")
        return list.take(3).map {
            val o = it.jsonObject
            AppCandidate(o.str("name"), o.str("package_name").trim(), o.str("developer"), o.str("category"), o.str("summary"))
        }.filter { PACKAGE_REGEX.matches(it.packageName) }
    }

    /**
     * Judge a request and record it. Guardrails run before and after Claude; they always win.
     * @return the stored request.
     */
    suspend fun submit(candidate: AppCandidate, query: String, reason: String): AppRequestEntry {
        AppGuardrails.violation(candidate.packageName, candidate.name, candidate.category)?.let {
            return record(candidate, query, reason, "deny", it, "", AppRequestStatus.DENIED)
        }

        val s = settings.current()
        val verdict = claude.sendForJson(
            system = EVALUATE_SYSTEM_PROMPT,
            userMessage = buildString {
                appendLine("App policy:")
                appendLine(s.appPolicy)
                appendLine()
                appendLine("Requested app: ${candidate.name} (${candidate.packageName}) by ${candidate.developer}")
                appendLine("Category: ${candidate.category}")
                appendLine("About: ${candidate.summary}")
                appendLine("What the user asked for: $query")
                appendLine("User's reason: $reason")
            },
            schema = EVALUATE_SCHEMA,
            effort = "medium",
        )
        val decision = verdict.str("decision")
        val why = verdict.str("reason")
        val risk = verdict.str("risk_notes")

        // Second guardrail pass, now with Claude's own view of the category.
        AppGuardrails.violation(candidate.packageName, candidate.name, verdict.str("category"))?.let {
            return record(candidate, query, reason, "deny", it, risk, AppRequestStatus.DENIED)
        }

        return when (decision) {
            "approve" -> record(candidate, query, reason, decision, why, risk, AppRequestStatus.INSTALLING)
            "cooldown" -> record(
                candidate, query, reason, decision, why, risk, AppRequestStatus.COOLDOWN,
                eligibleAt = System.currentTimeMillis() + s.cooldownHours * 60L * 60 * 1000,
            )
            else -> record(candidate, query, reason, "deny", why, risk, AppRequestStatus.DENIED)
        }
    }

    /** After a cooldown elapses the user must reconfirm. Guardrails are checked again. */
    suspend fun reconfirm(id: Long): String? {
        val r = dao.get(id) ?: return "Request not found."
        if (r.status != AppRequestStatus.COOLDOWN) return null
        val eligible = r.eligibleAt ?: 0
        if (System.currentTimeMillis() < eligible) return "Still in cooldown."
        AppGuardrails.violation(r.packageName, r.appName)?.let {
            dao.update(r.copy(status = AppRequestStatus.DENIED, decisionReason = it, updatedAt = now()))
            return it
        }
        dao.update(r.copy(status = AppRequestStatus.INSTALLING, updatedAt = now()))
        return null
    }

    suspend fun cancel(id: Long) = setStatus(id, AppRequestStatus.CANCELLED)
    suspend fun requestRemoval(id: Long) = setStatus(id, AppRequestStatus.REMOVING)

    /** Move INSTALLING → INSTALLED and REMOVING → REMOVED based on what's actually on the phone. */
    suspend fun refreshStatuses(all: List<AppRequestEntry>) {
        for (r in all) {
            val installed = installer.isInstalled(r.packageName)
            when {
                r.status == AppRequestStatus.INSTALLING && installed -> dao.update(r.copy(status = AppRequestStatus.INSTALLED, updatedAt = now()))
                r.status == AppRequestStatus.REMOVING && !installed -> dao.update(r.copy(status = AppRequestStatus.REMOVED, updatedAt = now()))
            }
        }
    }

    private suspend fun setStatus(id: Long, status: AppRequestStatus) {
        dao.get(id)?.let { dao.update(it.copy(status = status, updatedAt = now())) }
    }

    private suspend fun record(
        c: AppCandidate, query: String, reason: String, decision: String, why: String, risk: String,
        status: AppRequestStatus, eligibleAt: Long? = null,
    ): AppRequestEntry {
        val entry = AppRequestEntry(
            query = query, reason = reason, appName = c.name, packageName = c.packageName, developer = c.developer,
            decision = decision, decisionReason = why, riskNotes = risk, status = status, eligibleAt = eligibleAt,
        )
        return entry.copy(id = dao.insert(entry))
    }

    private fun now() = System.currentTimeMillis()

    private companion object {
        val PACKAGE_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")

        const val RESOLVE_SYSTEM_PROMPT =
            "You help identify Android apps on the Google Play Store. Given a request (an app name or a " +
                "description of a need), use web search to find up to 3 real apps that best fit, most likely " +
                "first. Confirm each package name from its Play Store listing (play.google.com/store/apps/" +
                "details?id=PACKAGE). If the request names one specific app, return just that one.\n" +
                "Reply with ONLY a JSON object, no other text, in exactly this shape:\n" +
                "{\"candidates\":[{\"name\":\"...\",\"package_name\":\"...\",\"developer\":\"...\"," +
                "\"category\":\"Play Store category\",\"summary\":\"one sentence\"}]}"

        const val EVALUATE_SYSTEM_PROMPT =
            "You review app install requests for a deliberately limited phone. The owner wrote the app " +
                "policy to protect their own attention; the person asking is the same owner in the moment, " +
                "so weigh the stated reason but hold to the policy.\n" +
                "- approve: clearly fits the policy.\n" +
                "- deny: clearly against the policy.\n" +
                "- cooldown: borderline, or has an infinite feed or heavy engagement design.\n" +
                "Always deny alternative web browsers, app stores, VPNs, and anything that could modify or " +
                "remove device management.\n" +
                "reason: one or two plain sentences for the user. risk_notes: what to watch out for, or empty. " +
                "category: a short label for what kind of app this really is."

        val EVALUATE_SCHEMA = objectSchema(
            mapOf(
                "decision" to enumProp("approve", "deny", "cooldown"),
                "reason" to stringProp(),
                "risk_notes" to stringProp(),
                "category" to stringProp(),
            )
        )
    }
}
