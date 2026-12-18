package app.yomikku.extension.en.kdtnovels

import android.annotation.SuppressLint
import android.app.Application
import android.view.View
import android.webkit.WebView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.coroutines.resume

/** A chapter page opened off screen: the site only gives a chapter's text to its own page's script. */
internal class ChapterPage(private val userAgent: String?) {

    /**
     * Opens [url] and returns what [script] evaluates to once it's a string and not null, or null when that doesn't
     * happen in time.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun read(url: String, script: String): String? = withContext(Dispatchers.Main) {
        val webView = WebView(Injekt.get<Application>())
        try {
            webView.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // Only the addresses are needed; the reader loads the images itself
                blockNetworkImage = true
                userAgent?.let { userAgentString = it }
            }
            // Not attached to a window, so it has no size unless given one
            val width = View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY)
            val height = View.MeasureSpec.makeMeasureSpec(HEIGHT, View.MeasureSpec.EXACTLY)
            webView.measure(width, height)
            webView.layout(0, 0, WIDTH, HEIGHT)
            webView.loadUrl(url, mapOf("Accept-Language" to "en-US,en;q=0.9"))
            withTimeoutOrNull(TIMEOUT_MS) {
                var result: String? = null
                while (result == null) {
                    delay(POLL_MS)
                    result = webView.evaluate(script)
                }
                result
            }
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    private suspend fun WebView.evaluate(script: String): String? {
        val value = suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
        }
        return value?.takeIf { it != "null" }?.let { Json.decodeFromString<String>(it) }
    }

    private companion object {
        const val WIDTH = 1080
        const val HEIGHT = 1920
        const val POLL_MS = 200L
        const val TIMEOUT_MS = 45_000L
    }
}
