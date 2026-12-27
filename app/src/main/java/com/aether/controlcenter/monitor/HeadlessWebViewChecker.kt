package com.aether.controlcenter.monitor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import com.aether.controlcenter.util.appJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Renders JavaScript-heavy pages (e.g. YouTube, React/Vue SPAs) in an offscreen WebView and returns the live DOM HTML. */
object HeadlessWebViewChecker {
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun renderHtml(context: Context, url: String, timeoutMs: Long = 30_000L, settleMs: Long = 4500L, desktop: Boolean = false): String? {
        val handler = Handler(Looper.getMainLooper())
        val html = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String?> { cont ->
                    val webView = WebView(context)
                    var finished = false
                    fun cleanup() {
                        runCatching { webView.stopLoading() }
                        runCatching { webView.loadUrl("about:blank") }
                        runCatching { webView.removeAllViews() }
                        // Free the renderer and the C++ side of the WebView right away.
                        runCatching { webView.destroy() }
                    }
                    cont.invokeOnCancellation { handler.post { cleanup() } }
                    fun finish(value: String?) {
                        if (finished) return
                        finished = true
                        cleanup()
                        if (cont.isActive) cont.resume(value)
                    }
                    // Only the live DOM is needed: images are not downloaded, which cuts megabytes of
                    // decode buffers per page. (Each offscreen instance hosts a full Chromium renderer,
                    // so it is destroyed immediately after the HTML has been read.)
                    runCatching { webView.settings.blockNetworkImage = true }
                    webView.settings.javaScriptEnabled = true
                    webView.settings.domStorageEnabled = true
                    webView.settings.loadWithOverviewMode = true
                    webView.settings.useWideViewPort = true
                    if (desktop) {
                        webView.settings.userAgentString = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
                    }
                    webView.webChromeClient = WebChromeClient()
                    webView.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, urlStr: String?) {
                            handler.postDelayed({
                                if (finished) return@postDelayed
                                view?.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                                    val decoded = if (raw.isNullOrBlank() || raw == "null") "" else runCatching { appJson.decodeFromString<String>(raw) }.getOrDefault(raw)
                                    finish(decoded)
                                } ?: finish(null)
                            }, settleMs)
                        }
                    }
                    handler.post { runCatching { webView.loadUrl(url) }.onFailure { finish(null) } }
                }
            }
        }
        return html
    }
}
