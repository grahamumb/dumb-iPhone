package com.wisephone.search

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

private sealed interface PdfState {
    data object Loading : PdfState
    data class Error(val message: String) : PdfState
    data class Ready(val renderer: PdfRenderer) : PdfState
}

/**
 * Shows a PDF (typically a restaurant menu) inside the app, since the browser has downloads turned
 * off. The URL goes through the same filter first, then the file is fetched to the app's private
 * cache and drawn page by page with Android's built-in PdfRenderer. Pinch to zoom.
 */
@Composable
fun PdfScreen(url: String, purpose: String?, filter: UrlFilter, onClose: () -> Unit) {
    val context = LocalContext.current
    BackHandler { onClose() }

    val state by produceState<PdfState>(PdfState.Loading, url) {
        value = withContext(Dispatchers.IO) {
            try {
                val check = filter.check(url, purpose)
                if (!check.allow) return@withContext PdfState.Error(check.reason)
                val file = File(context.cacheDir, "viewer.pdf")
                download(url, file)
                PdfState.Ready(PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)))
            } catch (e: Exception) {
                PdfState.Error("Couldn't open this PDF: ${e.message ?: "unknown error"}")
            }
        }
    }

    DisposableEffect(state) {
        onDispose { (state as? PdfState.Ready)?.renderer?.close() }
    }

    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close PDF") }
                Text(
                    url.substringAfterLast('/').substringBefore('?').ifBlank { UrlTools.displayHost(url) },
                    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        when (val s = state) {
            PdfState.Loading -> Centered { CircularProgressIndicator() }
            is PdfState.Error -> Centered { Text(s.message, textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp)) }
            is PdfState.Ready -> ZoomablePages(s.renderer)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun ZoomablePages(renderer: PdfRenderer) {
    // PdfRenderer allows one open page at a time, so all rendering goes through one lock.
    val lock = remember { Mutex() }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        Modifier
            .fillMaxSize()
            // Two-finger pinch/pan only; one finger is left to the list so it still scrolls.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.size >= 2) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                            offset = if (scale == 1f) Offset.Zero else offset + event.calculatePan()
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(renderer.pageCount) { index ->
                val bitmap by produceState<Bitmap?>(null, index) {
                    value = withContext(Dispatchers.IO) { lock.withLock { renderPage(renderer, index) } }
                }
                val b = bitmap
                if (b == null) {
                    Box(Modifier.fillMaxWidth().aspectRatio(0.77f), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    Image(
                        b.asImageBitmap(), contentDescription = "Page ${index + 1}",
                        modifier = Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth,
                    )
                }
            }
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

/** Renders at 1600px wide: sharp enough to zoom into small menu text, small enough for memory. */
private fun renderPage(renderer: PdfRenderer, index: Int): Bitmap {
    renderer.openPage(index).use { page ->
        val width = 1600
        val height = (width.toFloat() * page.height / page.width).toInt().coerceAtMost(8000)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(AndroidColor.WHITE) // PDFs assume a white page
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        return bitmap
    }
}

private val http = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS)
    .build()

private const val MAX_PDF_BYTES = 40L * 1024 * 1024

/** Download with the browser's cookies (some menu sites need the session), capped at 40 MB. */
private fun download(url: String, target: File) {
    val request = Request.Builder().url(url).apply {
        CookieManager.getInstance().getCookie(url)?.let { header("Cookie", it) }
    }.build()
    http.newCall(request).execute().use { resp ->
        if (!resp.isSuccessful) throw IllegalStateException("server said ${resp.code}")
        val body = resp.body ?: throw IllegalStateException("empty response")
        if (body.contentLength() > MAX_PDF_BYTES) throw IllegalStateException("file is too large")
        target.outputStream().use { out ->
            val input = body.byteStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > MAX_PDF_BYTES) throw IllegalStateException("file is too large")
                out.write(buffer, 0, n)
            }
        }
    }
}
