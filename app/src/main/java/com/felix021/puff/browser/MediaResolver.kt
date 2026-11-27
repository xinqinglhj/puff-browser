package com.felix021.puff.browser

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.felix021.puff.data.BrowserSettings
import com.felix021.puff.util.AppLog
import com.felix021.puff.util.MediaUtils
import java.io.ByteArrayInputStream

/**
 * 剧集页媒体地址解析：在不可见 WebView 里加载页面，抓第一个 m3u8/mp4 请求。
 * 只取地址（命中后返回空响应、立即销毁），不下载视频本体。
 *
 * 影视站常有三种情况，单靠请求嗅探覆盖不全，需并行探测：
 * 1. 页面直接拉媒体资源（shouldInterceptRequest 命中）；
 * 2. hls.js 等要等用户手势/延时才发起请求 → 从 window.player_aaaa.url 等全局配置里读；
 * 3. 播放器在同源 iframe 里 → 探针会进到 iframe 文档里找视频和配置。
 *
 * 每次 resolve 有独立 session：切集时旧 WebView 的延时探针/请求回调一律丢弃，
 * 否则旧结果会把新一次的「解析中」提前结束（表现为切集后一直转圈或跳到错误剧集）。
 */
class MediaResolver(
    private val activity: Activity,
    private val settingsProvider: () -> BrowserSettings,
    private val darkProvider: () -> Boolean,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private val extras = mutableListOf<WebView>()
    private var session = 0
    private var done = false
    private var callback: ((String?) -> Unit)? = null

    private fun finish(my: Int, found: String?) {
        if (my != session || done) return
        done = true
        val cb = callback
        handler.post {
            if (my != session) return@post
            teardown()
            cb?.invoke(found)
        }
    }

    fun resolve(pageUrl: String, onResult: (String?) -> Unit) {
        teardown()
        done = false
        callback = onResult
        val my = session
        AppLog.i("Resolve", "start $pageUrl")

        val client = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                if (my != session) return null
                val url = request.url.toString()
                if (MediaUtils.isMediaUrl(url)) {
                    AppLog.i("Resolve", "hit request ${url.take(200)}")
                    handler.post { finish(my, url) }
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (my != session) return
                AppLog.d("Resolve", "page finished $url")
                probe(my, view)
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
                if (my != session || done) return false
                val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                val child = WebView(activity)
                WebViewFactory.configure(activity, child, settingsProvider(), false, darkProvider())
                child.settings.javaScriptCanOpenWindowsAutomatically = true
                child.settings.blockNetworkImage = true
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
        // 只取地址：不加载图片，HTML/脚本解析更快（播放器配置在脚本里）
        wv.settings.blockNetworkImage = true
        wv.webViewClient = client
        wv.webChromeClient = chrome
        webView = wv
        // 用主线程 Handler 计时：隐藏 WebView 从不 attach 到窗口，View.postDelayed 会一直排队不执行
        handler.postDelayed({
            if (my == session && !done) {
                AppLog.w("Resolve", "timeout ${RESOLVE_TIMEOUT_MS}ms $pageUrl")
            }
            finish(my, null)
        }, RESOLVE_TIMEOUT_MS)
        wv.loadUrl(pageUrl)
        // 广告重的站点 onPageFinished 可能拖到十几秒：加载后按固定节奏探针，别干等它
        for (delay in LOAD_PROBE_DELAYS_MS) {
            handler.postDelayed({ if (!done) probe(my, wv) }, delay)
        }
    }

    /** 探针：页面上的播放器配置/video 源/内联脚本里的 m3u8（含同源 iframe） */
    private fun probe(my: Int, view: WebView) {
        if (my != session || done) return
        view.evaluateJavascript(PROBE_JS) { raw ->
            if (my != session || done) return@evaluateJavascript
            val found = raw?.trim('"')?.replace("\\/", "/")
            if (!found.isNullOrEmpty() && found != "null" &&
                (found.startsWith("http://") || found.startsWith("https://")) &&
                MediaUtils.isMediaUrl(found)
            ) {
                AppLog.i("Resolve", "hit probe ${found.take(200)}")
                finish(my, found)
            }
        }
    }

    fun cancel() {
        if (webView != null || callback != null || extras.isNotEmpty()) {
            AppLog.d("Resolve", "cancel")
        }
        teardown()
    }

    /** 使当前 session 失效并销毁隐藏 WebView（必须在主线程调用） */
    private fun teardown() {
        session++
        handler.removeCallbacksAndMessages(null)
        webView?.let { wv ->
            runCatching {
                wv.stopLoading()
                wv.destroy()
            }
        }
        extras.forEach { runCatching { it.destroy() } }
        extras.clear()
        webView = null
        done = false
        callback = null
    }

    private companion object {
        const val RESOLVE_TIMEOUT_MS = 15_000L
        val LOAD_PROBE_DELAYS_MS = longArrayOf(800, 1_600, 2_500, 4_000, 6_000, 8_000, 10_000, 12_500)
        const val PROBE_JS = """
(function(){
  function abs(u){ try { return new URL(u, location.href).href; } catch(e) { return ''; } }
  function isMedia(u){
    return /^https?:/i.test(u) && /\.(m3u8|mp4|m4v|webm|flv)(?:[?#]|$)/i.test(u);
  }
  function own(o, k){ try { return o[k]; } catch(e) { return ''; } }
  function take(u){ u = abs(typeof u === 'string' ? u : ''); return isMedia(u) ? u : ''; }
  // 配置对象或 JSON 字符串（MacCMS 两种写法都有），取其中的 url 字段
  function fromValue(v){
    if (!v) return '';
    if (typeof v === 'string') {
      var t = v.trim();
      if (t.charAt(0) !== '{') return '';
      try { return take(own(JSON.parse(t), 'url')); } catch(e) { return ''; }
    }
    if (typeof v === 'object') return take(own(v, 'url'));
    return '';
  }
  function fromWindow(win){
    var names = ['player_aaaa', 'player_data', 'player', 'video', 'videoInfo', 'playerInfo'];
    for (var n = 0; n < names.length; n++) {
      var found = fromValue(own(win, names[n]));
      if (found) return found;
    }
    try {
      for (var k in win) {
        var found = fromValue(own(win, k));
        if (found) return found;
      }
    } catch(e) {}
    return '';
  }
  function scan(doc) {
    if (!doc) return '';
    try {
      var vs = doc.querySelectorAll('video');
      for (var i = 0; i < vs.length; i++) {
        var u = take(vs[i].currentSrc || vs[i].src || '');
        if (u) return u;
      }
      var ss = doc.querySelectorAll('video source[src], source[src]');
      for (var j = 0; j < ss.length; j++) {
        var su = take(ss[j].src || ss[j].getAttribute('src') || '');
        if (su) return su;
      }
      var scripts = doc.querySelectorAll('script:not([src])');
      for (var s = 0; s < scripts.length; s++) {
        var t = (scripts[s].textContent || '').replace(/\\\//g, '/');
        if (!t) continue;
        var m = t.match(/https?:\/\/[^\s"'\\<>]+?\.(?:m3u8|mp4|m4v|webm|flv)(?:\?[^\s"'\\<>]*)?/i);
        if (m) { var mu = take(m[0]); if (mu) return mu; }
      }
    } catch(e) {}
    return '';
  }
  var found = fromWindow(window) || scan(document);
  for (var f = 0; f < window.frames.length && !found; f++) {
    try {
      var win = window.frames[f];
      var doc = win.document;
      found = fromWindow(win) || scan(doc);
    } catch(e) {}
  }
  return found;
})()
"""
    }
}
