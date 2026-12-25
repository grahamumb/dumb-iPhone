package com.wisephone.search

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Why a page is hidden. [closeOnly] is set when an off-task page on a restricted site
 * (YouTube, Reddit…) was blocked: the session is over, so the only way out is Close.
 */
private data class Blocked(val url: String, val reason: String, val closeOnly: Boolean)

/**
 * The only browser on the phone. Every navigation passes through [UrlFilter]:
 * - real page loads (link clicks, first load, form posts): in shouldInterceptRequest
 * - server redirects: in shouldOverrideUrlLoading
 * - in-page navigations on single-page apps like YouTube, where the page rewrites its own
 *   address without loading a new page: in doUpdateVisitedHistory
 *
 * @param purpose the search that opened the browser. Pages on restricted sites must serve it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    startUrl: String,
    purpose: String?,
    filter: UrlFilter,
    onOpenPdf: (String) -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard: ClipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var currentUrl by remember { mutableStateOf(startUrl) }
    var progress by remember { mutableFloatStateOf(0f) }
    var blocked by remember { mutableStateOf<Blocked?>(null) }
    var checkingUrl by remember { mutableStateOf<String?>(null) } // in-page navigation being checked
    var canGoForward by remember { mutableStateOf(false) }

    // URLs already allowed by a real page load, so doUpdateVisitedHistory doesn't check them twice.
    val approved = remember { ConcurrentHashMap.newKeySet<String>() }

    val webView = remember {
        WebView(context).apply {
            settings.apply {
                javaScriptEnabled = true // most sites need it
                domStorageEnabled = true
                setSupportMultipleWindows(false) // target=_blank loads here, through the filter
                javaScriptCanOpenWindowsAutomatically = false
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                safeBrowsingEnabled = true
                mediaPlaybackRequiresUserGesture = true
            }
            // No addJavascriptInterface: web content gets no bridge into the app.
            // Downloads are off, except PDFs (menus, mostly), which open in the in-app viewer.
            // The PDF's URL already passed the filter as a main-frame request.
            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                val isPdf = mimeType.equals("application/pdf", ignoreCase = true) ||
                    url.substringBefore('?').endsWith(".pdf", ignoreCase = true) ||
                    contentDisposition.orEmpty().contains(".pdf", ignoreCase = true)
                if (isPdf) onOpenPdf(url)
                else Toast.makeText(context, "Downloads are turned off on this phone.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Stop the page cold: halt loading and pause any audio/video still playing underneath. */
    fun freezePage() {
        webView.stopLoading()
        webView.evaluateJavascript(PAUSE_MEDIA_JS, null)
        webView.onPause()
    }

    fun showBlocked(url: String, result: FilterResult) {
        blocked = Blocked(url, result.reason, closeOnly = result.restricted)
        checkingUrl = null
        if (result.restricted) freezePage()
    }

    // Attach the filtering clients once (they need the helper functions above, so this can't
    // live in the WebView's own remember block).
    remember(webView) {
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme?.lowercase()
                if (scheme == "http" || scheme == "https") {
                    // Server redirects don't pass through shouldInterceptRequest, so check them
                    // here: cancel, check off the UI thread, then load only if allowed.
                    if (request.isForMainFrame && request.isRedirect) {
                        val url = request.url.toString()
                        scope.launch {
                            val result = filter.check(url, purpose)
                            if (result.allow) view.loadUrl(url) else showBlocked(url, result)
                        }
                        return true
                    }
                    return false // everything else is checked in shouldInterceptRequest
                }
                // intent://, market://, tel:, mailto:, etc. must never leave this WebView.
                if (request.isForMainFrame) {
                    val url = request.url.toString()
                    blocked = Blocked(url, "Only web pages (http/https) can be opened here.", closeOnly = false)
                }
                return true
            }

            // Runs on a WebView background thread for every request. Blocking here with
            // runBlocking is safe (not the UI thread).
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!request.isForMainFrame) return null
                val url = request.url.toString()
                val result = runBlocking { filter.check(url, purpose) }
                if (result.allow) {
                    approved += stripFragment(url)
                    return null
                }
                view.post { showBlocked(url, result) }
                return WebResourceResponse(
                    "text/html", "utf-8", 403, "Blocked", emptyMap(),
                    ByteArrayInputStream(ByteArray(0)),
                )
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                currentUrl = url
            }

            // Fires for every address change, including single-page-app navigations that never
            // load a new page (YouTube moving from a video to the home feed, say).
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                currentUrl = url
                canGoForward = view.canGoForward()
                if (!url.startsWith("http") || stripFragment(url) in approved) {
                    checkingUrl = null
                    return
                }
                checkingUrl = url
                view.evaluateJavascript(PAUSE_MEDIA_JS, null) // nothing plays until the page is approved
                scope.launch {
                    val result = filter.check(url, purpose)
                    if (currentUrl != url) return@launch // user already moved on; that URL gets its own check
                    if (result.allow) {
                        approved += stripFragment(url)
                        checkingUrl = null
                    } else {
                        showBlocked(url, result)
                    }
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progress = newProgress / 100f
            }
        }
        webView.loadUrl(startUrl)
    }

    DisposableEffect(Unit) {
        onDispose { webView.destroy() }
    }

    fun goBack() {
        val b = blocked
        when {
            b?.closeOnly == true -> onExit()
            b != null -> {
                blocked = null
                if (webView.canGoBack()) webView.goBack() else onExit()
            }
            webView.canGoBack() -> webView.goBack()
            else -> onExit()
        }
    }

    BackHandler { goBack() }

    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onExit) { Icon(Icons.Default.Close, "Close browser") }
                IconButton(onClick = { goBack() }, enabled = blocked?.closeOnly != true) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                }
                IconButton(onClick = { webView.goForward() }, enabled = canGoForward && blocked == null) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, "Forward")
                }
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (Uri.parse(currentUrl).scheme == "https") {
                        Icon(Icons.Default.Lock, null, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        currentUrl.removePrefix("https://").removePrefix("http://"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                IconButton(onClick = {
                    clipboard.setText(AnnotatedString(currentUrl))
                    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                }) { Icon(Icons.Default.ContentCopy, "Copy link") }
                IconButton(onClick = { blocked = null; webView.reload() }, enabled = blocked?.closeOnly != true) {
                    Icon(Icons.Default.Refresh, "Reload")
                }
            }
        }
        if (progress in 0.01f..0.99f) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        }

        Box(Modifier.fillMaxSize()) {
            AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
            when {
                blocked != null -> BlockScreen(blocked!!, purpose, onBack = { goBack() }, onClose = onExit)
                checkingUrl != null -> CheckingCover()
            }
        }
    }
}

private fun stripFragment(url: String) = url.substringBefore('#')

private const val PAUSE_MEDIA_JS = "document.querySelectorAll('video,audio').forEach(m=>m.pause())"

/** Hides the page while an in-page navigation is being checked, so nothing is visible before approval. */
@Composable
private fun CheckingCover() {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text("Checking this page…", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Shown in place of a blocked page. Deliberately has no "proceed anyway". */
@Composable
private fun BlockScreen(b: Blocked, purpose: String?, onBack: () -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.Block, null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(16.dp))
            Text(if (b.closeOnly) "Off task" else "Page blocked", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(UrlTools.displayHost(b.url), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text(b.reason, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            if (b.closeOnly && purpose != null) {
                Spacer(Modifier.height(8.dp))
                Text("This session was for: \"$purpose\"", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(24.dp))
            if (b.closeOnly) {
                Button(onClick = onClose) { Text("Close browser") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = onClose) { Text("Close") }
                    Button(onClick = onBack) { Text("Back") }
                }
            }
        }
    }
}
