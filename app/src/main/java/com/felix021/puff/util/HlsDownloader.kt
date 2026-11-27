package com.felix021.puff.util

import android.content.Context
import android.os.Environment
import com.felix021.puff.data.DownloadStore
import com.felix021.puff.data.LocalDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 视频下载（应用内完成，进度进 [DownloadStore]）：
 * - [start]：HLS（m3u8）抓主播放列表选最高码率，按顺序下载分片并合并为单个文件，
 *   支持 AES-128 加密分片；fMP4 分片合并为 .mp4，TS 分片合并为 .ts。
 * - [startDirect]：mp4 等直链流式落盘（不依赖系统 DownloadManager）。
 */
object HlsDownloader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = HashMap<String, Job>()

    fun start(
        context: Context,
        url: String,
        title: String,
        referer: String,
        userAgent: String?,
        store: DownloadStore,
    ): String {
        val id = UUID.randomUUID().toString()
        val record = LocalDownload(
            id = id,
            title = title.ifBlank { "video" },
            url = url,
            path = "",
            state = DownloadStore.STATE_RUNNING,
            doneSegments = 0,
            totalSegments = 0,
            createdAt = System.currentTimeMillis(),
        )
        store.upsert(record)
        AppLog.i("Download", "hls start ${url.take(160)}")
        jobs[id] = scope.launch {
            try {
                val file = download(context, record, referer, userAgent, store)
                store.upsert(record.copy(path = file.absolutePath, state = DownloadStore.STATE_DONE))
            } catch (e: Exception) {
                AppLog.e("Download", "hls failed ${url.take(160)}", e)
                store.upsert(
                    record.copy(
                        state = DownloadStore.STATE_FAILED,
                        error = e.message?.take(200),
                    ),
                )
            } finally {
                jobs.remove(id)
            }
        }
        return id
    }

    fun cancel(id: String) {
        jobs.remove(id)?.cancel()
    }

    /** 直链下载：进度用 done/total 记字节（KB），完成后的文件与 HLS 下载同样可在下载中心播放/删除 */
    fun startDirect(
        context: Context,
        url: String,
        title: String,
        referer: String,
        userAgent: String?,
        store: DownloadStore,
    ): String {
        val id = UUID.randomUUID().toString()
        val record = LocalDownload(
            id = id,
            title = title.ifBlank { "video" },
            url = url,
            path = "",
            state = DownloadStore.STATE_RUNNING,
            doneSegments = 0,
            totalSegments = 0,
            createdAt = System.currentTimeMillis(),
        )
        store.upsert(record)
        AppLog.i("Download", "direct start ${url.take(160)}")
        jobs[id] = scope.launch {
            try {
                val file = downloadDirect(context, record, referer, userAgent, store)
                store.upsert(record.copy(path = file.absolutePath, state = DownloadStore.STATE_DONE))
            } catch (e: Exception) {
                AppLog.e("Download", "direct failed ${url.take(160)}", e)
                store.upsert(
                    record.copy(
                        state = DownloadStore.STATE_FAILED,
                        error = e.message?.take(200),
                    ),
                )
            } finally {
                jobs.remove(id)
            }
        }
        return id
    }

    private suspend fun downloadDirect(
        context: Context,
        record: LocalDownload,
        referer: String,
        userAgent: String?,
        store: DownloadStore,
    ): File = withContext(Dispatchers.IO) {
        val headers = buildMap {
            if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
            if (referer.isNotBlank()) put("Referer", referer)
            val cookie = android.webkit.CookieManager.getInstance().getCookie(record.url)
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
        }
        val conn = open(record.url, headers)
        val totalKb = (conn.contentLengthLong / 1024).toInt().coerceAtLeast(0)
        val out = File(mediaDir(context), fileName(record, extFor(record.url, conn.contentType)))
        try {
            conn.inputStream.use { ins ->
                out.outputStream().buffered().use { os ->
                    val buf = ByteArray(64 * 1024)
                    var doneKb = 0
                    var lastPct = -1
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = ins.read(buf)
                        if (n <= 0) break
                        os.write(buf, 0, n)
                        doneKb += n / 1024
                        if (totalKb > 0) {
                            val pct = doneKb * 100 / totalKb
                            if (pct != lastPct) {
                                lastPct = pct
                                store.upsert(
                                    record.copy(doneSegments = doneKb, totalSegments = totalKb),
                                    persist = false,
                                )
                            }
                        }
                    }
                    store.upsert(
                        record.copy(doneSegments = doneKb, totalSegments = totalKb.coerceAtLeast(doneKb)),
                    )
                }
            }
            out
        } catch (e: Exception) {
            runCatching { out.delete() }
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun mediaDir(context: Context): File =
        (context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir)
            .resolve("puff").apply { mkdirs() }

    private fun fileName(record: LocalDownload, ext: String): String {
        val safe = record.title.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').take(60)
            .ifEmpty { "video" }
        return "$safe-${record.id.take(8)}.$ext"
    }

    private fun extFor(url: String, mime: String?): String {
        val fromUrl = url.substringBefore('?').substringBefore('#')
            .substringAfterLast('.', "").lowercase()
        if (fromUrl in setOf("mp4", "webm", "mkv", "mov", "m4a", "mp3", "ts", "flv", "3gp")) return fromUrl
        val m = mime.orEmpty().lowercase()
        return when {
            "webm" in m -> "webm"
            "matroska" in m -> "mkv"
            "mpeg" in m -> "mp3"
            "quicktime" in m -> "mov"
            else -> "mp4"
        }
    }

    private suspend fun download(
        context: Context,
        record: LocalDownload,
        referer: String,
        userAgent: String?,
        store: DownloadStore,
    ): File = withContext(Dispatchers.IO) {
        val headers = buildMap {
            if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
            if (referer.isNotBlank()) put("Referer", referer)
            val cookie = android.webkit.CookieManager.getInstance().getCookie(record.url)
            if (!cookie.isNullOrBlank()) put("Cookie", cookie)
        }
        var playlistUrl = record.url
        var text = httpText(playlistUrl, headers)
        pickVariant(text, playlistUrl)?.let { variant ->
            playlistUrl = variant
            text = httpText(variant, headers)
        }
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val segments = lines.filterNot { it.startsWith("#") }
        if (segments.isEmpty()) throw IllegalStateException("empty playlist")
        val total = segments.size
        val ext = if (segments.any { it.substringBefore('?').lowercase().endsWith(".m4s") }) "mp4" else "ts"
        val out = File(mediaDir(context), fileName(record, ext))
        val keys = HashMap<String, ByteArray>()
        var keyUri: String? = null
        var keyIv: ByteArray? = null
        var mapUri: String? = null
        var seq = 0L
        var done = 0
        try {
            out.outputStream().buffered().use { os ->
                for (line in lines) {
                    currentCoroutineContext().ensureActive()
                    when {
                        line.startsWith("#EXT-X-MAP:") -> {
                            mapUri = attr(line, "URI")?.let { resolve(playlistUrl, it) }
                            continue
                        }
                        line.startsWith("#EXT-X-KEY:") -> {
                            val method = attr(line, "METHOD")
                            if (method.equals("AES-128", ignoreCase = true)) {
                                keyUri = attr(line, "URI")?.let { resolve(playlistUrl, it) }
                                keyIv = attr(line, "IV")?.let(::parseIv)
                            } else {
                                keyUri = null
                                keyIv = null
                            }
                            continue
                        }
                        line.startsWith("#") -> continue
                    }
                    val segUrl = resolve(playlistUrl, line)
                    mapUri?.let { init ->
                        os.write(httpBytes(init, headers))
                        mapUri = null
                    }
                    var bytes = httpBytes(segUrl, headers)
                    keyUri?.let { ku ->
                        val key = keys.getOrPut(ku) { httpBytes(ku, headers) }
                        bytes = decrypt(bytes, key, keyIv ?: seqIv(seq))
                    }
                    os.write(bytes)
                    seq++
                    done++
                    store.upsert(
                        record.copy(doneSegments = done, totalSegments = total),
                        persist = done % 10 == 0 || done == total,
                    )
                }
            }
            store.upsert(record.copy(doneSegments = done, totalSegments = total))
            out
        } catch (e: Exception) {
            runCatching { out.delete() }
            throw e
        }
    }

    private fun httpText(url: String, headers: Map<String, String>): String =
        open(url, headers).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }

    private fun httpBytes(url: String, headers: Map<String, String>): ByteArray =
        open(url, headers).inputStream.use { it.readBytes() }

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        val code = c.responseCode
        if (code !in 200..299) {
            c.disconnect()
            throw IllegalStateException("HTTP $code")
        }
        return c
    }

    private data class Variant(val uri: String, val bandwidth: Long)

    private fun pickVariant(playlist: String, base: String): String? {
        var best: Variant? = null
        val lines = playlist.lines().map { it.trim() }
        for (i in lines.indices) {
            if (!lines[i].startsWith("#EXT-X-STREAM-INF")) continue
            val bw = Regex("BANDWIDTH=(\\d+)").find(lines[i])?.groupValues?.get(1)?.toLongOrNull() ?: 0
            var j = i + 1
            while (j < lines.size && (lines[j].isBlank() || lines[j].startsWith("#"))) j++
            if (j >= lines.size) continue
            val uri = resolve(base, lines[j])
            if (best == null || bw > best!!.bandwidth) best = Variant(uri, bw)
        }
        return best?.uri
    }

    private fun attr(line: String, name: String): String? {
        val re = Regex("(?:^|,)\\s*$name=(\"([^\"]*)\"|[^,]*)", RegexOption.IGNORE_CASE)
        val m = re.find(line) ?: return null
        return (m.groupValues[2].takeIf { it.isNotEmpty() } ?: m.groupValues[1]).trim().ifEmpty { null }
    }

    private fun resolve(base: String, ref: String): String =
        runCatching { URI(base).resolve(ref).toString() }.getOrDefault(ref)

    private fun parseIv(hex: String): ByteArray {
        val clean = hex.removePrefix("0x").removePrefix("0X")
        val padded = clean.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i -> padded.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    /** HLS 默认 IV：媒体序列号（大端 16 字节） */
    private fun seqIv(seq: Long): ByteArray = ByteArray(16) { i ->
        ((seq ushr (8 * (15 - i))) and 0xFF).toByte()
    }

    private fun decrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }
}
