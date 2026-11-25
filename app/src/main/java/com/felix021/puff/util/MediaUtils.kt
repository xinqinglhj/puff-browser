package com.felix021.puff.util

/** 页面媒体资源判定：独立播放器嗅探与下载分流共用 */
object MediaUtils {

    fun isHls(url: String): Boolean =
        url.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8")

    fun isMediaUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".mp4") || path.endsWith(".m4v") ||
            path.endsWith(".webm") || path.endsWith(".flv")
    }
}
