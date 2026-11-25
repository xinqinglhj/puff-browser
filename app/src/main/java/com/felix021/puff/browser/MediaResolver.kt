package com.felix021.puff.browser

import android.app.Activity
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.felix021.puff.data.BrowserSettings
import com.felix021.puff.util.MediaUtils
import java.io.ByteArrayInputStream

/**
 * 剧集页媒体地址解析：在不可见 WebView 里加载页面，抓第一个 m3u8/mp4 请求。
 * 只取地址（命中后返回空响应、立即销毁），不下载视频本体；需要 JS 才能出地址的站点
 * （hls.js 先拉 m3u8）也能覆盖，window.open 弹窗播放器会转进子 WebView 继续嗅探。
 */
class MediaResolver(
    private val activity: Activity,
    private val settingsProvider: () -> BrowserSettings,
    private val darkProvider: () -> Boolean,
) {
    private var webView: WebView? = null
    private val extras = mutableListOf<WebView>()
    private var timeout: Runnable? = null
    private var done = false

    fun resolve(pageUrl: String, onResult: (String?) -> Unit) {
        cancel()
        done = false
        fun finish(found: String?) {
            if (done) return
            done = true
            activity.runOnUiThread {
                cancel()
                onResult(found)
            }
        }

        val client = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val url = request.url.toString()
                if (MediaUtils.isMediaUrl(url)) {
                    view.post { finish(url) }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(
                    "(function(){var v=document.querySelector('video');" +
                        "var s=v?(v.currentSrc||v.src||''):'';" +
                        "if(!s){var o=document.querySelector('video source[src]');s=o?o.src:'';}" +
                        "return s;})()",
                ) { raw ->
                    val s = raw?.trim('"')
                    if (s != null && (s.startsWith("http://") || s.startsWith("https://")) &&
                        MediaUtils.isMediaUrl(s)
                    ) {
                        finish(s)
                    }
                }
            }
        }

        lateinit var chrome: WebChromeClient
        chrome = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message,
            ): Boolean {
                if (done) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val child = WebView(activity)
                WebViewFactory.configure(activity, child, settingsProvider(), false, darkProvider())
                child.settings.javaScriptCanOpenWindowsAutomatically = true
                child.webViewClient = client
                child.webChromeClient = chrome
                transport.webView = child
                resultMsg.sendToTarget()
                extras.add(child)
                return true
            }
        }

        val wv = WebView(activity)
        WebViewFactory.configure(activity, wv, settingsProvider(), false, darkProvider())
        wv.settings.javaScriptCanOpenWindowsAutomatically = true
        wv.webViewClient = client
        wv.webChromeClient = chrome
        webView = wv
        timeout = Runnable { finish(null) }.also { wv.postDelayed(it, 20_000) }
        wv.loadUrl(pageUrl)
    }

    fun cancel() {
        webView?.let { wv ->
            timeout?.let { wv.removeCallbacks(it) }
            runCatching {
                wv.stopLoading()
                wv.destroy()
            }
        }
        extras.forEach { runCatching { it.destroy() } }
        extras.clear()
        webView = null
        timeout = null
    }
}
