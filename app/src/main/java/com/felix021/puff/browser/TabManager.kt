package com.felix021.puff.browser

import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.runtime.mutableStateOf
import com.felix021.puff.AppContainer
import com.felix021.puff.data.BrowserSettings
import com.felix021.puff.data.ThemeMode
import com.felix021.puff.data.resolveUa
import com.felix021.puff.util.AppLog
import com.felix021.puff.util.Downloader
import com.felix021.puff.util.MediaUtils
import com.felix021.puff.util.UrlUtils
import java.util.UUID
import org.json.JSONArray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.felix021.puff.R

/**
 * 多标签管理：每个标签一个 WebView 实例，仅当前标签 attach 到视图树。
 * WebView 必须用 Activity context 创建（下拉/弹窗依赖）。
 */
class TabManager(
    val context: Context,
    internal val container: AppContainer,
    private val onCredentials: (host: String, user: String, pass: String) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _tabs = MutableStateFlow<List<TabState>>(emptyList())
    val tabs: StateFlow<List<TabState>> = _tabs
    private val _currentId = MutableStateFlow<String?>(null)
    val currentId: StateFlow<String?> = _currentId

    /** 当前标签导航状态 (canGoBack, canGoForward) */
    val nav = mutableStateOf(Pair(false, false))

    val webViews = HashMap<String, WebView>()
    var webContainer: FrameLayout? = null

    /** 各标签的 JS 桥 nonce（每次主文档导航轮换） */
    private val nonces = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 各标签当前主文档 host：子资源白名单判断必须按所属标签取，避免后台标签串味 */
    private val pageHosts = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 各标签当前文档已注入的广告隐藏 CSS：commitVisible/onPageFinished 双回调时不重复注入 */
    private val injectedAdCss = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 当前已 resume 的 WebView，避免重复 onResume/onPause */
    private var resumedWv: WebView? = null

    /** 历史去重节流：同一标签同 URL 短时间只记一次（onPageFinished 与 doUpdateVisitedHistory 会双回调） */
    private val recentHistory = HashMap<String, Pair<String, Long>>()

    /** 由起始页首次导航进入的标签：WebView 无历史时「后退」回到起始页 */
    private val homeInHistory = HashMap<String, Boolean>()

    /** target=_blank / window.open 新建的标签 → 来源标签：无历史时「后退」关闭本标签回到来源 */
    private val popupOpeners = HashMap<String, String>()

    /** 视频意图回调（BrowserController 注入）：mediaUrl 为空表示需要解析剧集页 */
    var onVideoRequest: ((pageUrl: String, mediaUrl: String?, title: String, episodes: List<Pair<String, String>>) -> Unit)? = null

    private class PendingVideo(
        val title: String,
        val episodes: List<Pair<String, String>>,
        val until: Long,
    )

    /** 页内播放按钮点了之后等待媒体请求的标签（shouldInterceptRequest 线程读写） */
    private val pendingVideos = java.util.concurrent.ConcurrentHashMap<String, PendingVideo>()

    /** 「仅 HTTPS」升级记录：https 目标 → 原始 http 地址（主文档打不开时回退一次） */
    private val httpsUpgrades = HashMap<String, Pair<String, String>>()

    /** file chooser 由 Activity 实现（BrowserController 注册 ActivityResultLauncher 后注入） */
    var fileChooserHandler: ((android.webkit.WebChromeClient.FileChooserParams, android.webkit.ValueCallback<Array<android.net.Uri>>) -> Unit)? = null

    /** 文件选择器是否打开：打开期间系统可能发 RUNNING_CRITICAL，当前 WebView 也须保住 */
    var fileChooserOpen = false

    /** HTML5 全屏视频状态（Compose 侧用它决定返回键行为） */
    val fullscreen = mutableStateOf(false)
    private var fullscreenView: View? = null
    private var fullscreenCallback: android.webkit.WebChromeClient.CustomViewCallback? = null

    private class PendingPerm(
        val request: android.webkit.PermissionRequest? = null,
        val geo: Pair<String, android.webkit.GeolocationPermissions.Callback>? = null,
    )

    private val pendingPerms = HashMap<Int, PendingPerm>()
    private var permSeq = 7100

    /** WebRTC 相机/麦克风权限：申请结果在 handlePagePermissionResult 回填 */
    fun requestPagePermissions(
        activity: android.app.Activity,
        perms: Array<String>,
        request: android.webkit.PermissionRequest,
    ) {
        val code = permSeq++
        pendingPerms[code] = PendingPerm(request = request)
        androidx.core.app.ActivityCompat.requestPermissions(activity, perms, code)
    }

    /** 定位权限：申请结果在 handlePagePermissionResult 回填 */
    fun requestGeolocation(
        activity: android.app.Activity,
        origin: String,
        callback: android.webkit.GeolocationPermissions.Callback,
    ) {
        val code = permSeq++
        pendingPerms[code] = PendingPerm(geo = origin to callback)
        androidx.core.app.ActivityCompat.requestPermissions(
            activity,
            arrayOf(
                android.Manifest.permission.ACCESS_FINE_LOCATION,
                android.Manifest.permission.ACCESS_COARSE_LOCATION,
            ),
            code,
        )
    }

    fun handlePagePermissionResult(requestCode: Int, grantResults: IntArray) {
        val pending = pendingPerms.remove(requestCode) ?: return
        val granted = grantResults.isNotEmpty() &&
            grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
        pending.request?.let { if (granted) it.grant(it.resources) else it.deny() }
        pending.geo?.let { (origin, cb) -> cb.invoke(origin, granted, false) }
    }

    /** 全屏视频：盖到 Activity 内容层并隐藏系统栏 */
    fun enterFullscreen(view: View, callback: android.webkit.WebChromeClient.CustomViewCallback) {
        val activity = context as? android.app.Activity ?: run {
            callback.onCustomViewHidden()
            return
        }
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (fullscreenView != null) exitFullscreen()
        fullscreenView = view
        fullscreenCallback = callback
        root.addView(
            view,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        val controller = androidx.core.view.WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        controller.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        fullscreen.value = true
    }

    fun exitFullscreen() {
        val v = fullscreenView ?: return
        (v.parent as? ViewGroup)?.removeView(v)
        fullscreenView = null
        fullscreen.value = false
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        (context as? android.app.Activity)?.let { activity ->
            androidx.core.view.WindowInsetsControllerCompat(activity.window, activity.window.decorView)
                .show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    private var lastAppliedUa: String? = null
    private var lastAppliedDark: Boolean? = null
    private var lastAppliedZoom: Int? = null
    private var lastAppliedFont: String? = null
    private var lastAppliedAd: String? = null
    private var lastAppliedDev: Boolean? = null
    private var lastAppliedRemote: Boolean? = null
    private var erudaJs: String? = null

    /** 页面内查找（WebView 的 findAllAsync 无公开状态回调，这里只做动作入口） */
    fun findInPage(text: String, forward: Boolean = true) {
        val wv = currentWebView ?: return
        if (text.isEmpty()) {
            wv.clearMatches()
            return
        }
        if (!forward) wv.findNext(false)
        else wv.findAllAsync(text)
    }

    fun findNext(forward: Boolean) {
        val wv = currentWebView ?: return
        wv.findNext(forward)
    }

    fun clearFind() {
        currentWebView?.clearMatches()
    }

    fun stopLoading() {
        val id = _currentId.value ?: return
        webViews[id]?.stopLoading()
        updateState(id) { it.copy(loading = false, progress = 100) }
    }

    /**
     * 页面内开发者工具：注入（幂等）/ 移除 eruda。
     * [desktopMode] 决定视觉补偿系数 z：桌面模式整页 fit 到屏幕（1280→360 CSS 宽，
     * 缩放 0.28），面板/按钮要按 1280/980 反向放大，才能和手机模式观感一致。
     */
    private fun injectDevTools(wv: WebView, enabled: Boolean, desktopMode: Boolean = false) {
        if (enabled) {
            val src = erudaJs ?: runCatching {
                context.assets.open("devtools/eruda.min.js").bufferedReader().readText()
            }.getOrNull()?.also { erudaJs = it } ?: return
            val z = if (desktopMode) 1280f / 980f else 1f
            wv.evaluateJavascript(
                // src 前后换行必不可少：eruda.min.js 以 //# sourceMappingURL 行注释结尾
                "(function(){if(window.__nvEruda)return;\n" + src + "\n" +
                    "eruda.init();window.__nvEruda=1;" +
                    "try{var z=$z;" +
                    "var root=document.getElementById('eruda');" +
                    // eruda 3 是 Shadow DOM：外部样式进不去，样式都要注入 shadowRoot。
                    // zoom 只能挂面板不能挂 root：root 上的 zoom 会连带缩放入口按钮的
                    // relative 偏移，把它推出视口（916*1.3=1191 > 视口宽 980）
                    "if(root&&root.shadowRoot){" +
                    "var dev=root.shadowRoot.querySelector('.eruda-dev-tools');" +
                    "if(dev)dev.style.zoom=(1.3*z);" +
                    "var st=document.createElement('style');" +
                    "st.textContent='.eruda-entry-btn{transform:scale('+(1.7*z)+');transform-origin:50% 50%;}';" +
                    "root.shadowRoot.appendChild(st);}}catch(e){}" +
                    "})();",
                null,
            )
        } else {
            wv.evaluateJavascript(
                "(function(){try{if(window.__nvEruda){window.eruda.destroy();window.__nvEruda=0}}catch(e){}})();",
                null,
            )
        }
    }

    /** 该标签主文档 host（主线程写、请求线程读） */
    fun pageHostOf(tabId: String): String = pageHosts[tabId] ?: ""

    /** JS 桥 nonce：首次访问时生成 */
    fun nonceFor(tabId: String): String = nonces.getOrPut(tabId) { UUID.randomUUID().toString() }

    /** 主文档开始导航：轮换 nonce，旧文档（含其 iframe）的 hook 立即失效 */
    fun rotateNonce(tabId: String): String =
        UUID.randomUUID().toString().also {
            nonces[tabId] = it
            injectedAdCss.remove(tabId)
        }

    internal fun refreshCurrentHost(tabId: String, url: String?) {
        if (url.isNullOrEmpty()) return
        val h = if (UrlUtils.isHome(url)) "" else UrlUtils.hostOf(url)
        if (pageHosts[tabId] != h) {
            if (h.isEmpty()) pageHosts.remove(tabId) else pageHosts[tabId] = h
        }
        if (tabId != _currentId.value) return
        // AutoProxy 语义（autoDefault=direct）按前台主文档 host 动态开关代理
        container.proxy.onHostChanged(h)
    }

    /** 广告拦截生效状态的指纹（开关 + 白名单） */
    private fun BrowserSettings.adBlockKey(): String =
        (if (adBlockEnabled) "on|" else "off|") + adBlockAllowlist.sorted().joinToString(",") +
            "|" + adBlockCustom.entries.sortedBy { it.key }
            .joinToString(";") { it.key + "=" + it.value.joinToString(" ") }

    val current: TabState? get() = _tabs.value.firstOrNull { it.id == _currentId.value }
    val currentWebView: WebView? get() = _currentId.value?.let { webViews[it] }

    init {
        restore()
        scope.launch { container.settings.settings.collect { applySettings(it) } }
    }

    // ---------- 标签生命周期 ----------

    fun newTab(url: String = container.settings.current.homepage): String {
        val id = UUID.randomUUID().toString()
        val state = TabState(
            id = id,
            url = url,
            title = if (UrlUtils.isHome(url)) context.getString(R.string.new_tab_title) else "",
            desktopMode = container.settings.current.desktopModeDefault,
        )
        _tabs.value = _tabs.value + state
        _currentId.value = id
        if (!UrlUtils.isHome(url)) webViewFor(id)
        syncWebView()
        persist()
        return id
    }

    fun switchTo(id: String) {
        if (_tabs.value.none { it.id == id } || id == _currentId.value) return
        _currentId.value = id
        syncWebView()
        persist()
    }

    fun closeTab(id: String) {
        val idx = _tabs.value.indexOfFirst { it.id == id }
        if (idx < 0) return
        val wasCurrent = id == _currentId.value
        _tabs.value = _tabs.value.filterNot { it.id == id }
        webViews.remove(id)?.let(::destroyWebView)
        nonces.remove(id)
        pageHosts.remove(id)
        recentHistory.remove(id)
        httpsUpgrades.remove(id)
        homeInHistory.remove(id)
        popupOpeners.remove(id)
        pendingVideos.remove(id)
        when {
            _tabs.value.isEmpty() -> newTab()
            wasCurrent -> {
                val next = _tabs.value[minOf(idx, _tabs.value.size - 1)]
                _currentId.value = next.id
                syncWebView()
            }
        }
        refreshNav()
        persist()
    }

    /** 关闭全部标签，保留一个起始页 */
    fun closeAll() {
        webViews.values.forEach(::destroyWebView)
        webViews.clear()
        nonces.clear()
        pageHosts.clear()
        recentHistory.clear()
        httpsUpgrades.clear()
        homeInHistory.clear()
        popupOpeners.clear()
        pendingVideos.clear()
        resumedWv = null
        _tabs.value = emptyList()
        newTab()
    }

    fun destroyAll() {
        webViews.values.forEach(::destroyWebView)
        webViews.clear()
        nonces.clear()
        pageHosts.clear()
        recentHistory.clear()
        httpsUpgrades.clear()
        homeInHistory.clear()
        popupOpeners.clear()
        pendingVideos.clear()
        resumedWv = null
    }

    /**
     * 低内存回收：销毁后台标签的 WebView（切回时按 URL 懒重建），
     * 前台标签保持不动。RUNNING_CRITICAL 时连前台也重建。
     *
     * 注意阈值常量大小与严重程度不一致：UI_HIDDEN(20) > RUNNING_CRITICAL(15)，
     * 不能用 >= 比较，否则「切到后台」会把前台 WebView 也销毁（页面重载、文件选择结果丢失）。
     */
    @Suppress("DEPRECATION") // RUNNING_CRITICAL 仍是 API 24 起可用的阈值常量
    fun trimMemory(level: Int) {
        val current = _currentId.value
        val aggressive = level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE
        webViews.keys.toList().forEach { id ->
            if (id == current && (fileChooserOpen || !aggressive)) return@forEach
            if (id == current) {
                updateState(id) { it.copy(loading = true) }
            }
            webViews.remove(id)?.let(::destroyWebView)
            if (id == current) resumedWv = null
        }
        if (aggressive && !fileChooserOpen) syncWebView()
    }

    /** 按需创建 WebView（重启恢复的标签首次切换到时才真正创建并加载） */
    fun webViewFor(tabId: String): WebView? {
        webViews[tabId]?.let { return it }
        val state = _tabs.value.firstOrNull { it.id == tabId } ?: return null
        val wv = createWebView(state)
        if (!UrlUtils.isHome(state.url) && state.url.isNotBlank()) {
            wv.loadUrl(upgradeToHttps(state.id, state.url))
        }
        return wv
    }

    private fun createWebView(state: TabState): WebView {
        val wv = WebView(context)
        wv.tag = state.id
        // 顶部下拉交给 PullToRefreshFrameLayout 拦截，关掉 overscroll 避免接管前闪光
        wv.overScrollMode = View.OVER_SCROLL_NEVER
        WebViewFactory.configure(
            context, wv,
            container.settings.current, state.desktopMode,
            effectiveDark(container.settings.current),
        )
        wv.webViewClient = BrowserWebViewClient(this, state.id)
        wv.webChromeClient = BrowserChromeClient(this, state.id)
        wv.addJavascriptInterface(NativeBridge(state.id, this), "PuffBridge")
        wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            Downloader.start(
                context, url, userAgent, contentDisposition, mimeType,
                proxyActive = container.proxy.blocksSystemDownload,
            )
        }
        webViews[state.id] = wv
        return wv
    }

    private fun destroyWebView(wv: WebView) {
        (wv.parent as? ViewGroup)?.removeView(wv)
        runCatching {
            wv.removeAllViews()
            wv.destroy()
        }
    }

    // ---------- 视图同步 ----------

    /** 把当前标签的 WebView attach 到容器，其余 detach（BrowserScreen 的 AndroidView 调用） */
    fun syncWebView() {
        val c = webContainer ?: return
        val id = _currentId.value ?: return
        // 起始页不挂 WebView：空白 WebView 会抢占触摸/焦点，Compose 起始页无法交互
        if (UrlUtils.isHome(current?.url)) {
            for (i in c.childCount - 1 downTo 0) {
                val child = c.getChildAt(i)
                c.removeView(child)
                (child as? WebView)?.onPause()
            }
            if (resumedWv != null) {
                resumedWv?.onPause()
                resumedWv = null
            }
            refreshNav()
            return
        }
        val wv = webViewFor(id) ?: return
        for (i in c.childCount - 1 downTo 0) {
            val child = c.getChildAt(i)
            if (child !== wv) {
                c.removeView(child)
                (child as? WebView)?.onPause()
            }
        }
        // 注意：横竖屏切换会重建容器（AndroidView factory），WebView 可能还挂在旧容器上，
        // 必须比较 parent 是否为当前容器，否则页面白屏
        val parent = wv.parent
        if (parent !== c) {
            (parent as? android.view.ViewGroup)?.removeView(wv)
            c.addView(wv, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
        }
        // 重组时 AndroidView.update 会反复调到这里，避免重复 onResume
        if (resumedWv !== wv) {
            resumedWv?.onPause()
            wv.onResume()
            resumedWv = wv
        }
        refreshNav()
    }

    fun refreshNav() {
        val wv = currentWebView
        val id = _currentId.value
        // 起始页不是 WebView 历史项：从起始页搜索后，后退回起始页；弹窗标签无历史时后退关闭本标签
        val canBack = wv?.canGoBack() == true ||
            (id != null && (homeInHistory[id] == true || popupOpeners.containsKey(id)))
        nav.value = canBack to (wv?.canGoForward() == true)
        current?.let { refreshCurrentHost(it.id, it.url) }
    }

    // ---------- 导航 ----------

    /** 「仅 HTTPS」：主文档 http 地址升级为 https 并记录回退地址（地址栏输入/链接点击共用） */
    fun upgradeToHttps(tabId: String, url: String): String {
        if (!container.settings.current.httpsOnly) return url
        if (!url.startsWith("http://", ignoreCase = true)) return url
        if (UrlUtils.isHome(url)) return url
        val https = "https://" + url.substring("http://".length)
        httpsUpgrades[tabId] = https to url
        return https
    }

    /** 升级后的 https 主文档载入失败：取回原始 http 地址（一次性） */
    fun httpsFallback(tabId: String, failedUrl: String): String? {
        val (https, http) = httpsUpgrades[tabId] ?: return null
        if (failedUrl != https && failedUrl.trimEnd('/') != https.trimEnd('/')) return null
        httpsUpgrades.remove(tabId)
        return http
    }

    /** 页面载入完成/离开：升级已不再进行，清掉记录避免误回退 */
    fun clearHttpsUpgrade(tabId: String) {
        httpsUpgrades.remove(tabId)
    }

    fun loadInCurrent(url: String) {
        if (url.isEmpty()) return
        if (UrlUtils.isHome(url)) {
            showHome()
            return
        }
        val id = _currentId.value
        if (id == null) {
            newTab(url)
            return
        }
        // 从起始页发起的首次导航：起始页不在 WebView 历史里，记下来让「后退」能回去
        if (UrlUtils.isHome(urlOf(id))) homeInHistory[id] = true
        val target = upgradeToHttps(id, url)
        updateState(id) { it.copy(url = target, title = "", loading = true, progress = 0, error = null) }
        val wv = webViews[id]
        if (wv != null) wv.loadUrl(target) else webViewFor(id) // 新建的会按 state.url 加载
        syncWebView()
        refreshNav()
        persist()
    }

    /** 回到主页：内置起始页则重置当前标签；自定义 URL 则加载 */
    fun goHome() {
        val home = container.settings.current.homepage
        if (UrlUtils.isHome(home)) showHome() else loadInCurrent(home)
    }

    private fun showHome() {
        val id = _currentId.value ?: run { newTab(); return }
        homeInHistory.remove(id)
        val wv = webViews[id]
        wv?.stopLoading()
        wv?.loadUrl("about:blank")
        wv?.clearHistory()
        updateState(id) {
            it.copy(url = UrlUtils.HOME, title = context.getString(R.string.new_tab_title), loading = false, progress = 100, error = null)
        }
        syncWebView()
        refreshNav()
        persist()
    }

    fun goBack() {
        val id = _currentId.value ?: return
        val wv = webViews[id]
        when {
            wv?.canGoBack() == true -> wv.goBack()
            // 弹窗标签没有自己的历史：后退 = 关掉它，回到打开它的那个标签
            popupOpeners.containsKey(id) -> closeTab(id)
            homeInHistory[id] == true -> showHome()
        }
    }
    fun goForward() { currentWebView?.let { if (it.canGoForward()) it.goForward() } }
    fun reloadCurrent() { currentWebView?.reload() }

    fun setDesktopMode(tabId: String, enabled: Boolean) {
        val tab = _tabs.value.firstOrNull { it.id == tabId } ?: return
        if (tab.desktopMode == enabled) return
        updateState(tabId) { it.copy(desktopMode = enabled) }
        val wv = webViews[tabId] ?: return
        WebViewFactory.applyUserAgent(context, wv, container.settings.current, enabled)
        if (!UrlUtils.isHome(tab.url)) wv.reload()
        persist()
    }

    // ---------- 供 client / bridge 调用 ----------

    fun updateState(tabId: String, transform: (TabState) -> TabState) {
        _tabs.value = _tabs.value.map { if (it.id == tabId) transform(it) else it }
    }

    fun urlOf(tabId: String): String? =
        _tabs.value.firstOrNull { it.id == tabId }?.url

    fun postCredentials(host: String, user: String, pass: String) {
        handler.post { onCredentials(host, user, pass) }
    }

    /** JS 桥下载：走系统 DownloadManager（Cookie/UA 在 Downloader 内处理） */
    fun postDownload(url: String) {
        handler.post {
            val wv = currentWebView ?: return@post
            Downloader.start(
                context, url, wv.settings.userAgentString, null, null,
                proxyActive = container.proxy.blocksSystemDownload,
            )
        }
    }

    /**
     * 播放/剧集点击意图（JS 桥）：直接媒体地址立即回调；剧集页交给上层解析；
     * 页内播放按钮先挂起，等该标签的下一个媒体请求（[onMediaRequest]）。
     */
    fun postVideoIntent(tabId: String, href: String, label: String, episodesJson: String) {
        handler.post {
            if (!container.settings.current.standalonePlayer) return@post
            if (tabId != _currentId.value) return@post
            val pageUrl = urlOf(tabId) ?: return@post
            val episodes = parseEpisodes(episodesJson)
            val title = label.ifBlank { current?.title.orEmpty() }
            when {
                href.isEmpty() -> {
                    AppLog.d("Player", "pending media for tab $tabId")
                    pendingVideos[tabId] = PendingVideo(title, episodes, System.currentTimeMillis() + 20_000)
                }
                MediaUtils.isMediaUrl(href) -> onVideoRequest?.invoke(pageUrl, href, title, episodes)
                else -> onVideoRequest?.invoke(href, null, title, episodes)
            }
        }
    }

    /** 媒体请求（WebViewClient 后台线程）：命中待播意图 → 打开独立播放器 */
    internal fun onMediaRequest(tabId: String, url: String) {
        if (!container.settings.current.standalonePlayer) return
        val pending = pendingVideos[tabId] ?: return
        if (System.currentTimeMillis() > pending.until) {
            pendingVideos.remove(tabId)
            return
        }
        pendingVideos.remove(tabId)
        AppLog.i("Player", "media request ${url.take(160)}")
        handler.post {
            if (tabId != _currentId.value) return@post
            onVideoRequest?.invoke(urlOf(tabId) ?: "", url, pending.title, pending.episodes)
        }
    }

    /** 打开独立播放器前暂停页面里的视频，避免和播放器同时出声 */
    fun pausePageVideos(tabId: String) {
        webViews[tabId]?.evaluateJavascript(
            "(function(){try{var vs=document.querySelectorAll('video');" +
                "for(var i=0;i<vs.length;i++){try{vs[i].pause();}catch(e){}}}catch(e){}})();",
            null,
        )
    }

    private fun parseEpisodes(json: String): List<Pair<String, String>> = runCatching {
        val arr = JSONArray(json)
        buildList {
            for (i in 0 until minOf(arr.length(), 300)) {
                val o = arr.optJSONObject(i) ?: continue
                val label = o.optString("l").trim().take(60)
                val url = o.optString("u").trim()
                if (label.isEmpty()) continue
                if (!url.startsWith("http://") && !url.startsWith("https://")) continue
                add(label to url.take(4096))
            }
        }.distinctBy { it.second }
    }.getOrDefault(emptyList())

    /** 用户在登录表单内真实聚焦：回填本机保存的凭据（仅 https 且未关闭「记录密码」） */
    fun requestAutofill(tabId: String) {
        handler.post {
            val s = container.settings.current
            if (!s.savePasswords) return@post
            val url = urlOf(tabId) ?: return@post
            if (!url.startsWith("https://")) return@post
            val host = UrlUtils.hostOf(url)
            if (host.isEmpty()) return@post
            val cred = container.passwords.get(host) ?: return@post
            webViews[tabId]?.evaluateJavascript(JsScripts.autofill(cred.username, cred.password), null)
        }
    }

    fun injectForPage(tabId: String, wv: WebView, url: String) {
        val s = container.settings.current
        wv.evaluateJavascript(JsScripts.fontCss(s.fontFamily), null)
        wv.evaluateJavascript(JsScripts.zoomCss(s.pageZoomPercent), null)
        // 广告元素隐藏（请求拦截在 WebViewClient.shouldInterceptRequest）
        injectAdHide(wv, url)
        val desktop = tabOf(wv)?.desktopMode == true
        // 桌面模式先改 viewport（fit 整页），再注 eruda（z 补偿依赖桌面模式标记）
        if (desktop) wv.evaluateJavascript(JsScripts.DESKTOP_VIEWPORT, null)
        if (s.devTools) injectDevTools(wv, true, desktop)
        injectCaptureHook(wv)
        wv.evaluateJavascript(JsScripts.downloadIntercept(nonceFor(tabId)), null)
        wv.evaluateJavascript(JsScripts.videoIntent(nonceFor(tabId)), null)
        // 自动填充改为手势触发：注入监听器，用户聚焦密码框时才向原生要凭据
        if (s.savePasswords && url.startsWith("https://")) {
            val host = UrlUtils.hostOf(url)
            if (host.isNotEmpty() && container.passwords.get(host) != null) {
                wv.evaluateJavascript(JsScripts.autofillTrigger(nonceFor(tabId)), null)
            }
        }
    }

    /** 捕获 hook 尽早注入（onPageStarted/doUpdateVisitedHistory）：有些站点 onload 挂起导致 onPageFinished 迟迟不来 */
    fun injectCaptureHook(wv: WebView) {
        if (!container.settings.current.savePasswords) return
        val id = wv.tag as? String ?: return
        wv.evaluateJavascript(JsScripts.captureHook(nonceFor(id)), null)
    }

    /** 广告元素隐藏 CSS：替换 id=nv-adhide 的样式元素，空 CSS 即移除（关白名单场景） */
    private fun injectAdHide(wv: WebView, url: String) {
        val s = container.settings.current
        val host = UrlUtils.hostOf(url)
        val css = if (s.adBlockEnabled && host.isNotEmpty() &&
            s.adBlockAllowlist.none { host == it || host.endsWith(".$it") }
        ) {
            container.adBlockEngine.hideCss(host) + customHideCss(s, host)
        } else ""
        val id = wv.tag as? String
        if (id != null) {
            if (css == injectedAdCss[id]) return
            if (css.isEmpty()) injectedAdCss.remove(id) else injectedAdCss[id] = css
        }
        wv.evaluateJavascript(JsScripts.styleCss("nv-adhide", css), null)
    }

    /** 用户手动屏蔽的选择器（每 20 条一条规则，坏选择器只影响所在块） */
    private fun customHideCss(s: BrowserSettings, host: String): String {
        val sels = s.adBlockCustom[host] ?: return ""
        if (sels.isEmpty()) return ""
        return sels.chunked(20).joinToString("") { chunk ->
            chunk.joinToString(",") + "{display:none!important;visibility:hidden!important;}"
        }
    }

    /** 元素屏蔽：进入页面取词模式（点选元素后由 PuffBridge 回传选择器） */
    fun startAdElementPicker() {
        val wv = currentWebView ?: return
        val id = wv.tag as? String ?: return
        val url = urlOf(id) ?: return
        if (UrlUtils.isHome(url)) return
        wv.evaluateJavascript(
            JsScripts.adElementPicker(
                nonceFor(id),
                context.getString(R.string.ad_picker_tip),
                context.getString(R.string.cancel),
            ),
            null,
        )
    }

    /** 页面取词回传：按当前 host 保存选择器并立即重注入 */
    fun pickAdElement(tabId: String, selector: String) {
        val sel = selector.trim()
        val url = urlOf(tabId) ?: return
        val host = UrlUtils.hostOf(url)
        if (host.isEmpty() || !isValidCustomSelector(sel)) return
        val s = container.settings.current
        val list = (s.adBlockCustom[host].orEmpty() + sel).distinct().takeLast(MAX_CUSTOM_PER_HOST)
        container.settings.update {
            it.copy(adBlockCustom = it.adBlockCustom + (host to list))
        }
        webViews[tabId]?.let { injectAdHide(it, url) }
        handler.post {
            android.widget.Toast.makeText(
                context, context.getString(R.string.ad_hide_done), android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun isValidCustomSelector(sel: String): Boolean {
        if (sel.isEmpty() || sel.length > 200) return false
        if (sel.any { it == '{' || it == '}' || it == ';' || it == '@' || it == '\n' || it == '\r' }) return false
        if (sel.contains(":has(") || sel.contains(":is(") || sel.contains(":where(")) return false
        return true
    }

    /** 记录浏览历史（同 URL 更新时间，标题取当前标签标题）；同 URL 1.5s 内双回调只记一次 */
    fun recordHistory(tabId: String, url: String) {
        if (UrlUtils.isHome(url)) return
        val now = System.currentTimeMillis()
        val last = recentHistory[tabId]
        if (last != null && last.first == url && now - last.second < 1500) return
        recentHistory[tabId] = url to now
        val title = _tabs.value.firstOrNull { it.id == tabId }?.title.orEmpty()
        container.history.add(url, title)
    }

    /**
     * target=_blank / window.open：建新标签并把 WebView 交给 transport。
     * 非用户手势的弹窗（广告脚本自动 window.open）直接拒绝；标签数上限内才放行。
     */
    fun handleCreateWindow(sourceTabId: String, resultMsg: android.os.Message, userGesture: Boolean): Boolean {
        if (!userGesture) return false
        if (_tabs.value.size >= MAX_TABS) {
            handler.post {
                android.widget.Toast.makeText(
                    context, context.getString(R.string.tabs_limit_reached, MAX_TABS),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            return false
        }
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        val srcTab = _tabs.value.firstOrNull { it.id == sourceTabId }
        val state = TabState(
            id = UUID.randomUUID().toString(),
            url = "",
            title = "",
            desktopMode = srcTab?.desktopMode ?: container.settings.current.desktopModeDefault,
        )
        val wv = createWebView(state)
        popupOpeners[state.id] = sourceTabId
        // 页内「播放」按钮常以 window.open 弹出播放器页：把待嗅探意图转到新标签，
        // 否则媒体请求发生在 popup 标签上，按来源标签查不到
        pendingVideos.remove(sourceTabId)?.let { p ->
            if (System.currentTimeMillis() <= p.until) pendingVideos[state.id] = p
        }
        _tabs.value = _tabs.value + state
        _currentId.value = state.id
        transport.webView = wv
        resultMsg.sendToTarget()
        syncWebView()
        persist()
        return true
    }

    /** window.close() 对应的标签关闭 */
    fun closeWindow(wv: WebView) {
        (wv.tag as? String)?.let { closeTab(it) }
    }

    fun onRenderGone(tabId: String) {
        val wv = webViews.remove(tabId) ?: return
        (wv.parent as? ViewGroup)?.removeView(wv)
        runCatching { wv.destroy() }
        if (tabId == _currentId.value) syncWebView()
    }

    // ---------- 设置联动 ----------

    private fun applySettings(s: BrowserSettings) {
        val dark = effectiveDark(s)
        // key 取「选中预设解析出的 UA 字符串」：编辑选中预设的内容会触发刷新，改名不会
        val uaKey = "${s.uaPresetId}|${s.resolveUa().ua}"
        val first = lastAppliedUa == null
        val uaChanged = !first && uaKey != lastAppliedUa
        val darkChanged = lastAppliedDark != null && dark != lastAppliedDark
        val zoomChanged = lastAppliedZoom != null && s.pageZoomPercent != lastAppliedZoom
        val fontChanged = lastAppliedFont != null && s.fontFamily != lastAppliedFont
        val adChanged = lastAppliedAd != null && s.adBlockKey() != lastAppliedAd
        val devChanged = lastAppliedDev != null && s.devTools != lastAppliedDev
        val remoteChanged = s.remoteDebug != lastAppliedRemote // 首次也同步（null != 值）
        lastAppliedUa = uaKey
        lastAppliedDark = dark
        lastAppliedZoom = s.pageZoomPercent
        lastAppliedFont = s.fontFamily
        lastAppliedAd = s.adBlockKey()
        lastAppliedDev = s.devTools
        lastAppliedRemote = s.remoteDebug
        if (remoteChanged) WebView.setWebContentsDebuggingEnabled(s.remoteDebug)
        if (webViews.isEmpty()) return
        webViews.values.forEach { wv ->
            WebViewFactory.applyLiveSettings(wv, s)
            // 字体覆盖只在变化时重注入（重组/其它设置变化不重复执行 JS）
            if (fontChanged) wv.evaluateJavascript(JsScripts.fontCss(s.fontFamily), null)
            if (zoomChanged) {
                // CSS zoom 即时生效，无需刷新
                wv.evaluateJavascript(JsScripts.zoomCss(s.pageZoomPercent), null)
            }
            if (adChanged) {
                // 拦截对后续请求立即生效；隐藏 CSS 重注入（关→开或白名单变化时移除/添加）
                val tab = tabOf(wv)
                if (tab != null && !UrlUtils.isHome(tab.url)) injectAdHide(wv, tab.url)
            }
            val tab = tabOf(wv)
            if (devChanged) injectDevTools(wv, s.devTools, tab?.desktopMode == true)
            if (uaChanged) {
                WebViewFactory.applyUserAgent(context, wv, s, tab?.desktopMode == true)
                if (tab != null && !UrlUtils.isHome(tab.url)) wv.reload()
            }
            if (darkChanged) {
                WebViewFactory.applyDarkening(wv, dark)
                if (tab != null && !UrlUtils.isHome(tab.url)) wv.reload()
            }
        }
    }

    private fun tabOf(wv: WebView): TabState? =
        (wv.tag as? String)?.let { id -> _tabs.value.firstOrNull { it.id == id } }

    private fun effectiveDark(s: BrowserSettings): Boolean = when (s.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.FOLLOW_SYSTEM -> isSystemDark()
    }

    private fun isSystemDark(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** 缩放滑块拖动中的实时预览：只改页面样式，松手才落盘 */
    fun previewZoom(percent: Int) {
        webViews.values.forEach { wv ->
            wv.evaluateJavascript(JsScripts.zoomCss(percent), null)
        }
    }

    companion object {
        /** 标签上限：广告弹窗无法无限刷标签 */
        const val MAX_TABS = 30

        /** 单站点手动屏蔽选择器上限（防止误点撑爆注入 CSS） */
        const val MAX_CUSTOM_PER_HOST = 100
    }

    // ---------- 持久化 ----------

    internal fun persist() {
        val list = _tabs.value
        val idx = list.indexOfFirst { it.id == _currentId.value }.coerceAtLeast(0)
        container.tabSessions.save(
            list.map { com.felix021.puff.data.TabSessionStore.SavedTab(it.url, it.title, it.desktopMode) },
            idx,
        )
    }

    private fun restore() {
        val session = container.tabSessions.restore()
        if (session == null || session.tabs.isEmpty()) {
            newTab()
            return
        }
        _tabs.value = session.tabs.map {
            TabState(
                id = UUID.randomUUID().toString(),
                url = it.url,
                title = if (UrlUtils.isHome(it.url)) context.getString(R.string.new_tab_title) else it.title,
                desktopMode = it.desktopMode,
            )
        }
        _currentId.value = _tabs.value[session.selectedIndex.coerceIn(0, _tabs.value.size - 1)].id
        persist()
    }
}
