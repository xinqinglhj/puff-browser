package com.felix021.puff.util

import android.Manifest
import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.felix021.puff.R

/**
 * 系统下载：走 DownloadManager，通知栏显示进度。
 *
 * 注意：DownloadManager 是独立进程，不经 WebView 的代理覆盖——代理/SS 模式下
 * 下载会直连（可能失败/泄露真实 IP），UI 侧会给出提示。
 */
object Downloader {

    private const val REQ_STORAGE = 7002
    private var pendingStorage: ((Boolean) -> Unit)? = null
    private var declinedStorage = false

    fun start(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        proxyActive: Boolean = false,
    ) {
        if (proxyActive) {
            Toast.makeText(context, R.string.download_proxy_warning, Toast.LENGTH_LONG).show()
        }
        val activity = context as? Activity
        val hasStorage = Build.VERSION.SDK_INT >= 29 ||
            (activity != null && ContextCompat.checkSelfPermission(
                activity, Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED)
        if (hasStorage) {
            begin(context, url, userAgent, contentDisposition, mimeType, publicDir = true)
            return
        }
        // API 24–28 首次写公共下载目录要存储权限；拒绝后落到应用专属目录（仍可用）
        if (activity == null || declinedStorage) {
            begin(context, url, userAgent, contentDisposition, mimeType, publicDir = false)
            return
        }
        pendingStorage = { granted ->
            begin(context, url, userAgent, contentDisposition, mimeType, publicDir = granted)
        }
        activity.requestPermissions(
            arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE),
            REQ_STORAGE,
        )
    }

    /** MainActivity.onRequestPermissionsResult 转发进来 */
    fun handleResult(requestCode: Int, granted: Boolean) {
        if (requestCode != REQ_STORAGE) return
        if (!granted) declinedStorage = true
        pendingStorage?.invoke(granted)
        pendingStorage = null
    }

    private fun begin(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        publicDir: Boolean,
    ) {
        NotifPermission.ensure(context as? Activity) {
            enqueue(context, url, userAgent, contentDisposition, mimeType, publicDir)
        }
    }

    private fun enqueue(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        publicDir: Boolean,
    ) {
        try {
            val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(Uri.parse(url))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setTitle(fileName)
            // Q+ 才支持显式写公共下载目录；API<29 的 DownloadProvider 会以
            // "Path appears to be invalid" 拒绝显式路径（下载永远 0%），交给系统默认目标
            if (!publicDir) {
                request.setDestinationInExternalFilesDir(
                    context, android.os.Environment.DIRECTORY_DOWNLOADS, fileName,
                )
            } else if (Build.VERSION.SDK_INT >= 29) {
                try {
                    request.setDestinationInExternalPublicDir(
                        android.os.Environment.DIRECTORY_DOWNLOADS, fileName,
                    )
                } catch (e: Exception) {
                    android.util.Log.w("PuffDL", "显式下载目录失败，用默认", e)
                }
            }
            userAgent?.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("User-Agent", it) }
            // 带上当前会话 Cookie，覆盖登录态下载场景
            runCatching {
                CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(context, context.getString(R.string.download_started), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            android.util.Log.w("PuffDL", "下载失败", e)
            Toast.makeText(context, context.getString(R.string.download_failed, e.message), Toast.LENGTH_SHORT).show()
        }
    }
}
