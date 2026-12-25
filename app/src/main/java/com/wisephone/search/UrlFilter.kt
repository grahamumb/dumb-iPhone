package com.wisephone.search

import android.net.Uri
import com.wisephone.claude.ClaudeClient
import com.wisephone.claude.ClaudeClient.Companion.boolProp
import com.wisephone.claude.ClaudeClient.Companion.enumProp
import com.wisephone.claude.ClaudeClient.Companion.objectSchema
import com.wisephone.claude.ClaudeClient.Companion.stringProp
import com.wisephone.claude.ClaudeException
import com.wisephone.claude.bool
import com.wisephone.claude.str
import com.wisephone.data.BlockLogDao
import com.wisephone.data.BlockLogEntry
import com.wisephone.data.FilterDecisionDao
import com.wisephone.data.FilterDecisionEntry
import com.wisephone.data.SettingsRepository

/**
 * Result of checking a URL. [source] says which rule decided, for the block log and debugging.
 * [restricted] is true when the site is feed-style (YouTube, Reddit…), where every page is judged
 * individually against the browsing session's purpose. The browser closes when such a page is blocked.
 */
data class FilterResult(val allow: Boolean, val reason: String, val source: String, val restricted: Boolean = false)

/**
 * Decides whether a navigation may proceed. Decision order (from the spec):
 * 1. owner blocklist → block
 * 2. owner allowlist → allow
 * 3. cached decision → reuse
 * 4. ask Claude with the browsing policy (and the session's purpose), then cache the answer
 *
 * Restricted sites never get a domain-wide allow. Each page is checked against the purpose
 * (usually the search that opened the browser), and cached per purpose, so a drain-unclogging
 * video doesn't unlock the rest of YouTube.
 *
 * Fails closed: if Claude can't be reached, the page is blocked.
 */
class UrlFilter(
    private val settings: SettingsRepository,
    private val decisions: FilterDecisionDao,
    private val blockLog: BlockLogDao,
    private val claude: ClaudeClient,
    private val pageInfo: PageInfoFetcher,
) {
    /**
     * @param purpose what the user was trying to do when the browser opened (their search), or null
     *   if the browser was opened from a plain URL or a link in another app.
     */
    suspend fun check(url: String, purpose: String? = null): FilterResult {
        val result = decide(url, purpose?.trim()?.takeIf { it.isNotEmpty() })
        if (!result.allow) blockLog.insert(BlockLogEntry(url = url, reason = result.reason, source = result.source))
        return result
    }

    private suspend fun decide(url: String, purpose: String?): FilterResult {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return FilterResult(false, "Only web pages (http/https) can be opened here.", "scheme")
        }
        val host = UrlTools.normalizeHost(uri.host) ?: return FilterResult(false, "Invalid address.", "invalid")
        val s = settings.current()

        // 1 & 2: owner lists. Blocklist wins over allowlist. An explicit allowlist entry is the
        // owner's own decision, so it also unlocks restricted sites.
        if (s.blocklist.any { UrlTools.hostMatches(host, it) }) {
            return FilterResult(false, "$host is on your blocklist.", "blocklist")
        }
        if (s.allowlist.any { UrlTools.hostMatches(host, it) }) {
            return FilterResult(true, "$host is on your allowlist.", "allowlist")
        }

        // 3: cache. Expire old entries first so the TTL is honoured.
        val ttlMs = s.cacheTtlDays.toLong() * 24 * 60 * 60 * 1000
        decisions.deleteOlderThan(System.currentTimeMillis() - ttlMs)
        val pathKey = UrlTools.pathKey(uri, host)
        val domainEntry = decisions.get(host)
        val restricted = isHardRestricted(host) || domainEntry?.scope == SCOPE_RESTRICTED

        if (restricted) {
            // A site's own search results are just a list of links, and every result opened from
            // them is checked on its own, so the results page itself is allowed.
            if (UrlTools.isSearchResultsPage(uri)) {
                return FilterResult(true, "Search results on $host.", "search-page", restricted = true)
            }
            decisions.get(purposeKey(pathKey, purpose))?.let {
                return FilterResult(it.allow, it.reason, "cache", restricted = true)
            }
        } else {
            decisions.get(pathKey)?.let { return FilterResult(it.allow, it.reason, "cache") }
            domainEntry?.takeIf { it.scope == "domain" }?.let { return FilterResult(it.allow, it.reason, "cache") }
        }

        // 4: ask Claude. On restricted sites the URL alone rarely says what the page is
        // (watch?v=abc123), so fetch its title and description first.
        val info = if (restricted) pageInfo.fetch(url) else null
        return try {
            val verdict = claude.sendForJson(
                system = FILTER_SYSTEM_PROMPT,
                userMessage = buildString {
                    appendLine("Browsing policy:")
                    appendLine(s.browsingPolicy)
                    appendLine()
                    appendLine("What the user opened the browser to do: ${purpose ?: "(not stated)"}")
                    if (restricted) appendLine("This site is known to be restricted (feed-style).")
                    appendLine("URL: $url")
                    info?.title?.let { appendLine("Page title: $it") }
                    info?.description?.let { appendLine("Page description: $it") }
                },
                schema = FILTER_SCHEMA,
                effort = "low",
            )
            val allow = verdict.bool("allow")
            val reason = verdict.str("reason").ifBlank { if (allow) "Allowed by policy." else "Blocked by policy." }
            val isRestricted = restricted || verdict.str("site_type") == "restricted"

            if (isRestricted && !restricted) {
                // Newly discovered restricted site: remember that, then judge this page again,
                // this time with its title and against the purpose.
                decisions.put(FilterDecisionEntry(host, allow = false, scope = SCOPE_RESTRICTED, reason = "Restricted site"))
                return decide(url, purpose)
            }
            if (isRestricted) {
                // Cache only this page, for this purpose.
                decisions.put(FilterDecisionEntry(purposeKey(pathKey, purpose), allow, "path", reason))
                FilterResult(allow, reason, "claude", restricted = true)
            } else {
                val scope = if (verdict.str("scope") == "path") "path" else "domain"
                decisions.put(FilterDecisionEntry(if (scope == "path") pathKey else host, allow, scope, reason))
                FilterResult(allow, reason, "claude")
            }
        } catch (e: ClaudeException) {
            FilterResult(false, "Couldn't check this page: ${e.message}", "error", restricted)
        }
    }

    private fun isHardRestricted(host: String) = RESTRICTED_DOMAINS.any { UrlTools.hostMatches(host, it) }

    /** Cache key for a restricted-site page: the same page may be fine for one purpose and not another. */
    private fun purposeKey(pathKey: String, purpose: String?) =
        "$pathKey#purpose=${purpose?.lowercase()?.hashCode() ?: 0}"

    private companion object {
        const val SCOPE_RESTRICTED = "restricted"

        /**
         * Feed-style sites that are always treated as restricted, whatever Claude says. Every page
         * on them is judged individually against the session's purpose.
         */
        val RESTRICTED_DOMAINS = listOf(
            "youtube.com", "youtu.be", "youtube-nocookie.com", "reddit.com", "redd.it",
            "facebook.com", "fb.com", "instagram.com", "tiktok.com", "x.com", "twitter.com",
            "threads.net", "snapchat.com", "pinterest.com", "tumblr.com", "linkedin.com",
            "twitch.tv", "kick.com", "vimeo.com", "dailymotion.com", "9gag.com", "imgur.com",
            "netflix.com", "hulu.com", "disneyplus.com", "primevideo.com", "max.com", "peacocktv.com",
            "news.google.com", "news.ycombinator.com",
        )

        const val FILTER_SYSTEM_PROMPT =
            "You are the web filter on a deliberately limited phone. The owner wrote the browsing policy " +
                "to protect their own attention. Decide whether the URL may be opened.\n" +
                "- Judge from the URL and, when given, the page title and description. You cannot see " +
                "the page itself. On a restricted site, if the title and description don't clearly show " +
                "the page serves the purpose, block.\n" +
                "- site_type \"restricted\": sites built around feeds, recommendations, short video, " +
                "streaming, or endless scrolling (YouTube, Reddit, social networks, news aggregators). " +
                "On restricted sites, allow ONLY a specific page that directly serves what the user " +
                "opened the browser to do (e.g. one video that answers their how-to search). Always " +
                "block home pages, feeds, browse/trending/explore pages, channels, shorts, and pages " +
                "unrelated to that purpose. If no purpose is stated, allow only pages that are clearly " +
                "practical from the URL alone.\n" +
                "- site_type \"open\": ordinary reference, shopping, work, or service sites. Judge these " +
                "by the policy alone; the purpose doesn't matter. Use scope \"domain\" when the verdict " +
                "applies to the whole site, \"path\" when it depends on this page.\n" +
                "- Login, checkout, and account pages of an allowed service are allowed.\n" +
                "- When genuinely unsure, block.\n" +
                "- reason: one short, plain sentence shown to the user (for an off-task page, say what " +
                "the session was for)."

        val FILTER_SCHEMA = objectSchema(
            mapOf(
                "allow" to boolProp(),
                "site_type" to enumProp("open", "restricted"),
                "scope" to enumProp("domain", "path"),
                "reason" to stringProp(),
            )
        )
    }
}

object UrlTools {
    /** Lower-case the host and drop a leading "www." or "m." so variants of a site match. */
    fun normalizeHost(host: String?): String? =
        host?.lowercase()?.removePrefix("www.")?.removePrefix("m.")?.takeIf { it.isNotBlank() }

    /** True if [host] is [entry] or a subdomain of it (entry "google.com" matches "maps.google.com"). */
    fun hostMatches(host: String, entry: String): Boolean {
        val e = normalizeHost(entry.trim().removePrefix("https://").removePrefix("http://").substringBefore('/'))
            ?: return false
        return host == e || host.endsWith(".$e")
    }

    /**
     * Cache key for a path-scoped decision: host + path + query, no fragment. Timestamp and
     * tracking parameters are dropped so "watch?v=abc&t=30s" reuses the decision for "watch?v=abc".
     */
    fun pathKey(uri: Uri, host: String): String {
        val path = uri.encodedPath?.trimEnd('/').orEmpty()
        val params = uri.encodedQuery?.split('&')
            ?.filter { p -> p.isNotEmpty() && IGNORED_PARAMS.none { p == it || p.startsWith("$it=") } && !p.startsWith("utm_") }
            ?.sorted()
            .orEmpty()
        val query = if (params.isEmpty()) "" else "?" + params.joinToString("&")
        return host + path + query
    }

    private val IGNORED_PARAMS = listOf("t", "si", "feature", "pp", "start", "fbclid", "gclid", "ref", "ab_channel")

    private val schemeRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")
    private val bareDomainRegex = Regex("^([a-zA-Z0-9-]+\\.)+[a-zA-Z]{2,}(:\\d+)?(/\\S*)?$")

    /**
     * If the input is obviously a URL or bare domain ("example.com/page"), return a full https URL
     * so it can skip the LLM router. Otherwise null.
     */
    fun asDirectUrl(input: String): String? {
        val t = input.trim()
        if (t.contains(' ')) return null
        if (schemeRegex.containsMatchIn(t)) return t
        if (bareDomainRegex.matches(t)) return "https://$t"
        return null
    }

    private val SEARCH_PATHS = Regex("(^|/)(results|search)/?$", RegexOption.IGNORE_CASE)
    private val SEARCH_PARAMS = listOf("search_query", "q", "query", "term", "keywords")

    /**
     * True for a site's own search results page with an actual query, e.g.
     * youtube.com/results?search_query=unclog+drain or reddit.com/search?q=drain.
     * A bare /search (no query) doesn't count, since some sites show a feed there.
     */
    fun isSearchResultsPage(uri: Uri): Boolean {
        val path = uri.path.orEmpty()
        if (!SEARCH_PATHS.containsMatchIn(path)) return false
        return SEARCH_PARAMS.any { !uri.getQueryParameter(it).isNullOrBlank() }
    }

    fun displayHost(url: String): String = normalizeHost(Uri.parse(url).host) ?: url
}
