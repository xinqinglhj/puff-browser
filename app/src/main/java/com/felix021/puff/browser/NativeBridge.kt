package com.felix021.puff.browser

import android.net.Uri
import android.util.Log
import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * 页面 JS → Kotlin 的唯一桥。
 *
 * 安全约束：
 * - 每次主文档导航生成新的 [TabManager.nonceFor]；只有我们注入的脚本（主文档 +
 *   同源 iframe，闭包里带 nonce）能通过校验，跨域 iframe 即使能调用 JS 接口也拿不到 nonce。
 * - 方法只收不发（requestAutofill 仅回填本机已存凭据），下载/凭据上报都会校验当前顶层 URL。
 */
class NativeBridge(
    private val tabId: String,
    private val tabManager: TabManager,
) {
    private fun trusted(nonce: String): Boolean = nonce == tabManager.nonceFor(tabId)

    @JavascriptInterface
    fun onCredentials(nonce: String, json: String) {
        if (!trusted(nonce)) return
        try {
            val o = JSONObject(json)
            val user = o.optString("username")
            val pass = o.optString("password")
            if (pass.isEmpty() || user.length > 320 || pass.length > 256) return
            val url = tabManager.urlOf(tabId) ?: return
            if (!url.startsWith("https://")) return
            val host = Uri.parse(url).host ?: return
            if (host.isEmpty()) return
            tabManager.postCredentials(host, user, pass)
        } catch (e: Exception) {
            Log.w("Puff", "bridge error", e)
        }
    }

    /** 页面层拦截到的下载链接（新版 WebView 不再回调 onDownloadStart 的兜底主路径） */
    @JavascriptInterface
    fun download(nonce: String, url: String) {
        if (!trusted(nonce)) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        tabManager.postDownload(url)
    }

    /** 用户在表单内真实聚焦后，按需回填本机保存的账号密码 */
    @JavascriptInterface
    fun requestAutofill(nonce: String) {
        if (!trusted(nonce)) return
        tabManager.requestAutofill(tabId)
    }

    /** 元素屏蔽取词：页面回传唯一选择器，按当前站点保存 */
    @JavascriptInterface
    fun onPickAdElement(nonce: String, selector: String) {
        if (!trusted(nonce)) return
        tabManager.pickAdElement(tabId, selector)
    }
}
