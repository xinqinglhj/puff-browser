package com.felix021.puff.browser

import android.content.Context
import android.os.Build
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.felix021.puff.data.BrowserSettings
import com.felix021.puff.data.UaPresets
import com.felix021.puff.data.resolveUa

/** 所有 WebView 的 WebSettings 集中配置 */
object WebViewFactory {

    /** 桌面模式 UA（macOS Chrome） */
    const val DESKTOP_UA = UaPresets.DESKTOP_MAC_UA

    fun configure(context: Context, wv: WebView, s: BrowserSettings, desktopMode: Boolean, dark: Boolean) {
        val ws = wv.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.setSupportZoom(true)
        ws.builtInZoomControls = true
        ws.displayZoomControls = false
        ws.allowFileAccess = false
        ws.allowContentAccess = false
        // 只允许用户手势触发 window.open（广告脚本静默弹窗在 onCreateWindow 里再兜一层）
        ws.javaScriptCanOpenWindowsAutomatically = false
        // 支持 window.open / target=_blank 经 onCreateWindow 开新标签
        ws.setSupportMultipleWindows(true)
        if (Build.VERSION.SDK_INT >= 26) ws.safeBrowsingEnabled = true

        // 桌面/移动模式：UA 是唯一实质开关，两种模式下 viewport 都交给页面
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        applyUserAgent(context, wv, s, desktopMode)
        applyPrivacy(wv, s)

        applyDarkening(wv, dark)
    }

    /** 无导航副作用的配置项（可对已加载页面随时应用） */
    fun applyLiveSettings(wv: WebView, s: BrowserSettings) {
        applyPrivacy(wv, s)
        // 整体缩放走 CSS zoom 注入（见 TabManager.applySettings），无原生 API
    }

    /** 隐私相关：混合内容 / 第三方 Cookie（可随时改，无需重载） */
    private fun applyPrivacy(wv: WebView, s: BrowserSettings) {
        // 默认 NEVER_ALLOW：HTTPS 页面不加载 HTTP 子资源（防降级注入）；
        // 站点确实依赖混合内容时在「设置 → 网站」显式放开
        wv.settings.mixedContentMode = if (s.allowMixedContent) {
            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        } else {
            WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        android.webkit.CookieManager.getInstance()
            .setAcceptThirdPartyCookies(wv, s.allowThirdPartyCookies)
    }

    /**
     * UA 决策：预设（非默认）优先，不被桌面模式覆盖；
     * 仅预设为默认时，桌面模式开关切换 移动 ↔ macOS 桌面 UA。
     */
    fun applyUserAgent(context: Context, wv: WebView, s: BrowserSettings, desktopMode: Boolean) {
        val preset = s.resolveUa()
        wv.settings.userAgentString = when {
            !preset.ua.isNullOrBlank() -> preset.ua
            desktopMode -> DESKTOP_UA
            else -> WebSettings.getDefaultUserAgent(context).replace("; wv", ";") // 去 WebView 标记
        }
    }

    /** 网页暗色：优先算法暗色（targetSdk>=33 + Activity night + WebView 支持），回退 legacy forceDark */
    fun applyDarkening(wv: WebView, dark: Boolean) {
        val ws = wv.settings
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(ws, dark)
        } else if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            @Suppress("DEPRECATION")
            WebSettingsCompat.setForceDark(ws, if (dark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF)
        } else if (Build.VERSION.SDK_INT >= 29) {
            @Suppress("DEPRECATION")
            ws.forceDark = if (dark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
        // API<29 且 WebView 旧：无原生方案，保持亮色
    }
}
