package com.felix021.puff

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.felix021.puff.ui.AppRoot
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.util.NotifPermission

class MainActivity : AppCompatActivity() {

    lateinit var controller: BrowserController
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 允许内容延伸到打孔屏 cutout 区（否则横屏全屏时系统会加白边/黑边 letterbox），
        // 安全区避让由 Compose displayCutout insets 处理
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        controller = BrowserController(this)
        applyDebugIntent(intent)
        setContent { AppRoot(controller) }
    }

    /** 通知权限的系统授权结果转发给 gate（首次下载时按需申请） */
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when {
            requestCode == 7001 -> NotifPermission.handleResult(requestCode, granted)
            requestCode == 7002 -> com.felix021.puff.util.Downloader.handleResult(requestCode, granted)
            requestCode >= 7100 -> controller.tabManager.handlePagePermissionResult(requestCode, grantResults)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // 后台标签的 WebView 占内存大头：低内存/退到后台时回收，切回按 URL 懒重建
        if (::controller.isInitialized) controller.tabManager.trimMemory(level)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        applyDebugIntent(intent)
    }

    /**
     * adb 调试入口：am start ... --ez remote_debug/--ez dev_tools true|false，免手动进设置切换。
     * 正式包只接受系统 shell（adb）或本应用自身发起的 intent，避免任意第三方应用静默改设置。
     */
    private fun applyDebugIntent(i: android.content.Intent?) {
        i ?: return
        if (!debugCallerAllowed()) return
        if (i.hasExtra("remote_debug")) {
            val on = i.getBooleanExtra("remote_debug", false)
            if (on != controller.container.settings.current.remoteDebug) {
                controller.container.settings.update { it.copy(remoteDebug = on) }
            }
        }
        if (i.hasExtra("dev_tools")) {
            val on = i.getBooleanExtra("dev_tools", false)
            if (on != controller.container.settings.current.devTools) {
                controller.container.settings.update { it.copy(devTools = on) }
            }
        }
    }

    private fun debugCallerAllowed(): Boolean {
        if (BuildConfig.DEBUG) return true
        val caller = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP_MR1) {
            launchedFromPackage
        } else {
            null
        }
        return caller == null || caller == packageName ||
            caller == "com.android.shell" || caller == "com.google.android.shell"
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 语言切换等配置变化也会重建 Activity（isFinishing=false），旧 WebView 必须释放，
        // 否则持有已销毁 Activity context 泄漏；标签会话由 TabSessionStore 恢复
        if (::controller.isInitialized) {
            controller.destroyPlayer()
            if (isFinishing && controller.container.settings.current.clearOnExit) {
                controller.clearBrowsingDataOnExit()
            }
            controller.tabManager.destroyAll()
        }
    }
}
