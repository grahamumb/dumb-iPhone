package com.wisephone.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class PageInfo(val title: String?, val description: String?)

/**
 * Fetches a page's title and description outside the WebView, so the filter can judge pages whose
 * URL says nothing about their content (e.g. youtube.com/watch?v=abc123).
 *
 * This is a plain HTTP GET with no cookies and no JavaScript. It never renders the page, and it
 * reads at most [MAX_BYTES].
 */
class PageInfoFetcher {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun fetch(url: String): PageInfo = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                // A normal mobile browser UA, so sites return the real page instead of an error.
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36")
                .header("Accept-Language", "en-US,en;q=0.8")
                .build()
            http.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext PageInfo(null, null)
                val source = resp.body?.source() ?: return@withContext PageInfo(null, null)
                source.request(MAX_BYTES)
                val html = source.buffer.snapshot().utf8().take(MAX_BYTES.toInt())
                PageInfo(
                    title = meta(html, "og:title") ?: TITLE.find(html)?.groupValues?.get(1),
                    description = meta(html, "og:description") ?: meta(html, "description"),
                ).let { PageInfo(it.title?.clean(), it.description?.clean()?.take(300)) }
            }
        } catch (e: Exception) {
            PageInfo(null, null) // the filter still decides; it just has less to go on
        }
    }

    private fun meta(html: String, name: String): String? {
        val tag = Regex("<meta[^>]+(?:property|name)=[\"']${Regex.escape(name)}[\"'][^>]*>", RegexOption.IGNORE_CASE)
            .find(html)?.value ?: return null
        return CONTENT.find(tag)?.groupValues?.get(1)
    }

    private fun String.clean(): String = this
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("\\s+"), " ").trim()

    private companion object {
        const val MAX_BYTES = 400_000L
        val TITLE = Regex("<title[^>]*>([^<]{1,300})</title>", RegexOption.IGNORE_CASE)
        val CONTENT = Regex("content=[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
    }
}
