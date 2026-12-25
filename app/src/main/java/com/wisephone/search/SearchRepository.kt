package com.wisephone.search

import com.wisephone.claude.ClaudeClient
import com.wisephone.claude.ClaudeClient.Companion.enumProp
import com.wisephone.claude.ClaudeClient.Companion.objectSchema
import com.wisephone.claude.ClaudeClient.Companion.stringProp
import com.wisephone.claude.ClaudeReply
import com.wisephone.claude.str
import com.wisephone.data.SearchHistoryDao
import com.wisephone.data.SearchHistoryEntry

/** Where a query should go. */
sealed interface Route {
    data class Navigate(val url: String) : Route
    data object Answer : Route
}

/** Routing ("answer or open a page?") and answering, plus recent-search history. */
class SearchRepository(
    private val claude: ClaudeClient,
    private val history: SearchHistoryDao,
) {
    val recent = history.recent()

    suspend fun remember(query: String) {
        history.deleteQuery(query) // keep one copy, moved to the top
        history.insert(SearchHistoryEntry(query = query))
    }

    suspend fun clearHistory() = history.clear()

    /** Plain URLs and bare domains skip the LLM; everything else asks Claude. */
    suspend fun route(query: String): Route {
        UrlTools.asDirectUrl(query)?.let { return Route.Navigate(it) }
        val json = claude.sendForJson(ROUTER_SYSTEM_PROMPT, query, ROUTER_SCHEMA, effort = "low")
        val url = json.str("url")
        return if (json.str("mode") == "navigate" && url.startsWith("http")) Route.Navigate(url) else Route.Answer
    }

    suspend fun answer(query: String): ClaudeReply =
        claude.send(ANSWER_SYSTEM_PROMPT, query, webSearch = true, effort = "medium")

    /** Ask Claude for the best URL for a query (used when the user taps "Take me there"). */
    suspend fun findUrl(query: String): String? {
        UrlTools.asDirectUrl(query)?.let { return it }
        val json = claude.sendForJson(
            ROUTER_SYSTEM_PROMPT + "\nThe user has asked to be taken to a page, so mode must be \"navigate\".",
            query,
            ROUTER_SCHEMA,
            effort = "low",
        )
        return json.str("url").takeIf { it.startsWith("http") }
    }

    private companion object {
        const val ROUTER_SYSTEM_PROMPT =
            "You route queries typed into a phone's search bar. Decide whether the user wants an answer " +
                "(mode \"answer\") or wants to go to a specific website or page (mode \"navigate\").\n" +
                "- Site names, brands used as destinations, and 'open X' / 'go to X' → navigate, with the " +
                "site's official https URL (e.g. \"wikipedia\" → https://www.wikipedia.org).\n" +
                "- Questions, facts, how-tos, opening hours, comparisons → answer; set url to \"\".\n" +
                "- reason: a few words."

        val ROUTER_SCHEMA = objectSchema(
            mapOf(
                "mode" to enumProp("answer", "navigate"),
                "url" to stringProp("Full https URL when mode is navigate, otherwise empty string"),
                "reason" to stringProp(),
            )
        )

        const val ANSWER_SYSTEM_PROMPT =
            "You answer questions for someone on their phone. Be concise: lead with the direct answer, " +
                "then only the detail that matters. Use Markdown sparingly (short lists, bold for key facts). " +
                "Use web search whenever the answer depends on current or local information, such as " +
                "opening hours, prices, news, or schedules. Do not pad the answer with caveats."
    }
}
