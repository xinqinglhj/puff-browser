package com.felix021.puff.browser

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.felix021.puff.R
import com.felix021.puff.util.AppLog

class BrowserChromeClient(
    private val tm: TabManager,
    private val tabId: String,
) : WebChromeClient() {

    override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
        val text = "[${message?.sourceId()}:${message?.lineNumber()}] ${message?.message()}"
        when (message?.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> AppLog.e("JS", text)
            ConsoleMessage.MessageLevel.WARNING -> AppLog.w("JS", text)
            else -> Log.i("PuffJS", text)
        }
        return false
    }

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        tm.updateState(tabId) { it.copy(progress = newProgress) }
    }

    override fun onReceivedTitle(view: WebView, title: String?) {
        val t = title.orEmpty()
        tm.updateState(tabId) { s -> s.copy(title = t.ifBlank { s.url }) }
    }

    override fun onJsAlert(view: WebView, url: String, message: String?, result: JsResult): Boolean {
        AlertDialog.Builder(tm.context)
            .setMessage(message.orEmpty())
            .setPositiveButton(tm.context.getString(R.string.ok)) { _, _ -> result.confirm() }
            .setOnCancelListener { result.cancel() }
            .show()
        return true
    }

    override fun onJsConfirm(view: WebView, url: String, message: String?, result: JsResult): Boolean {
        AlertDialog.Builder(tm.context)
            .setMessage(message.orEmpty())
            .setPositiveButton(tm.context.getString(R.string.ok)) { _, _ -> result.confirm() }
            .setNegativeButton(tm.context.getString(R.string.cancel)) { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }
            .show()
        return true
    }

    override fun onJsPrompt(
        view: WebView?,
        url: String?,
        message: String?,
        defaultValue: String?,
        result: JsPromptResult?,
    ): Boolean {
        result ?: return false
        val input = EditText(tm.context).apply { setText(defaultValue.orEmpty()) }
        AlertDialog.Builder(tm.context)
            .setMessage(message.orEmpty())
            .setView(input)
            .setPositiveButton(tm.context.getString(R.string.ok)) { _, _ -> result.confirm(input.text.toString()) }
            .setNegativeButton(tm.context.getString(R.string.cancel)) { _, _ -> result.cancel() }
            .setOnCancelListener { result.cancel() }
            .show()
        return true
    }

    /** window.open / target=_blank：新开标签承载（非用户手势的弹窗在 TabManager 内拒绝） */
    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: android.os.Message?,
    ): Boolean = resultMsg?.let { tm.handleCreateWindow(tabId, it, isUserGesture) } ?: false

    /** window.close()：关闭对应标签 */
    override fun onCloseWindow(window: WebView?) {
        window?.let { tm.closeWindow(it) }
    }

    /** <input type=file>：交给 Activity 的文件选择器 */
    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
    ): Boolean {
        val cb = filePathCallback ?: return false
        val handler = tm.fileChooserHandler
        if (handler == null || fileChooserParams == null) {
            cb.onReceiveValue(null)
            return true
        }
        handler(fileChooserParams, cb)
        return true
    }

    /** HTML5 全屏视频：把 custom view 盖到 Activity 内容层 */
    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        if (view == null || callback == null) {
            callback?.onCustomViewHidden()
            return
        }
        tm.enterFullscreen(view, callback)
    }

    override fun onHideCustomView() {
        tm.exitFullscreen()
    }

    /** WebRTC 相机/麦克风：映射到 Android 运行时权限后再放行 */
    override fun onPermissionRequest(request: PermissionRequest?) {
        request ?: return
        val activity = tm.context as? Activity
        if (activity == null) {
            request.deny()
            return
        }
        val needed = buildSet {
            request.resources.forEach { res ->
                when (res) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE -> add(Manifest.permission.CAMERA)
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE -> add(Manifest.permission.RECORD_AUDIO)
                }
            }
        }
        if (needed.isEmpty()) {
            request.deny()
            return
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(activity, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            request.grant(request.resources)
        } else {
            tm.requestPagePermissions(activity, missing.toTypedArray(), request)
        }
    }

    /** 定位：Android 权限通过后交给 WebView 的 GeolocationPermissions */
    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?,
    ) {
        if (origin == null || callback == null) return
        val activity = tm.context as? Activity
        if (activity == null) {
            callback.invoke(origin, false, false)
            return
        }
        val fine = ContextCompat.checkSelfPermission(
            activity, Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            activity, Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (fine || coarse) {
            callback.invoke(origin, true, false)
        } else {
            tm.requestGeolocation(activity, origin, callback)
        }
    }
}
