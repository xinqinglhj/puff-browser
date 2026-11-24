package com.felix021.puff.data

import android.content.Context
import com.felix021.puff.browser.AdBlockEngine
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 规则元信息（设置页展示） */
data class AdBlockStatus(
    val ruleCount: Int = 0,
    /** 最近一次成功更新的时间戳（ms），0 = 从未更新（预置） */
    val updatedAt: Long = 0,
    val updating: Boolean = false,
    val lastError: String? = null,
)

/**
 * 广告规则仓库：assets 预置 → filesDir 覆盖更新。
 * 下载源为 EasyList 官方 CDN，两份合并解析后原子替换引擎数据。
 */
class AdBlockRepository(
    context: Context,
    private val engine: AdBlockEngine,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    private val _status = MutableStateFlow(AdBlockStatus())
    val status: StateFlow<AdBlockStatus> = _status

    companion object {
        private const val DIR = "adblock"
        private const val CACHE_VERSION = 3
        /** 内置补充规则：EasyList 未收录的轮换广告域名/站点补丁，在线更新后依然生效 */
        private const val EXTRA = "puff_extra.txt"
        private val SOURCES = listOf(
            "easylist" to "https://easylist-downloads.adblockplus.org/easylist.txt",
            "easylistchina" to "https://easylist-downloads.adblockplus.org/easylistchina.txt",
        )
    }

    private fun extraRules(): String = runCatching {
        appContext.assets.open("$DIR/$EXTRA").bufferedReader().use { it.readText() }
    }.getOrDefault("")

    /** 启动时加载：优先读解析缓存；无缓存再从 filesDir / assets 解析 */
    fun load() {
        scope.launch {
            val dir = File(appContext.filesDir, DIR)
            val fromFiles = SOURCES.all { File(dir, it.first + ".txt").exists() }
            val ts = if (fromFiles) updatedAt() else 0L
            val extra = extraRules()
            val baseStamp = if (fromFiles) {
                "files:$ts"
            } else {
                // assets 随 APK 更新，用安装时间做版本号
                val updateTime = runCatching {
                    appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime
                }.getOrDefault(0L)
                "assets:$updateTime"
            }
            // 补充规则改动也要让缓存失效
            val stamp = "$baseStamp:${extra.hashCode().toString(16)}"
            val cached = readCache(dir, stamp)
            if (cached != null) {
                engine.replace(cached)
                _status.value = AdBlockStatus(ruleCount = cached.ruleCount, updatedAt = ts)
                android.util.Log.i("PuffAD", "rules loaded (cache) count=${cached.ruleCount}")
                return@launch
            }
            val base = if (fromFiles) {
                SOURCES.map { File(dir, it.first + ".txt").readText() }
            } else {
                SOURCES.mapNotNull { (name, _) ->
                    runCatching {
                        appContext.assets.open("$DIR/$name.txt").bufferedReader().readText()
                    }.getOrNull()
                }
            }
            val data = AdBlockEngine.parse(base + extra)
            engine.replace(data)
            _status.value = AdBlockStatus(ruleCount = data.ruleCount, updatedAt = ts)
            writeCache(dir, stamp, data)
            android.util.Log.i(
                "PuffAD",
                "rules loaded (${if (fromFiles) "files" else "assets"}) count=${data.ruleCount}",
            )
        }
    }

    // ---------- 解析结果缓存（首次解析 3MB 文本较慢，之后直接读二进制） ----------

    private fun cacheFile(dir: File) = File(dir, "parsed.bin")

    private fun readCache(dir: File, stamp: String): AdBlockEngine.Data? = runCatching {
        val f = cacheFile(dir)
        if (!f.exists()) return null
        java.io.DataInputStream(f.inputStream().buffered()).use { input ->
            if (input.readInt() != CACHE_VERSION) return null
            if (input.readStr() != stamp) return null
            val blocked = HashSet<String>(65536)
            repeat(input.readInt()) { blocked.add(input.readStr()) }
            val allowed = HashSet<String>(2048)
            repeat(input.readInt()) { allowed.add(input.readStr()) }
            val blockedPaths = input.readStrListMap(4096)
            val allowedPaths = input.readStrListMap(512)
            val css = input.readStrListMap(8192)
            val cssExc = input.readStrListMap(1024)
            val cssDomainExc = input.readStrListMap(1024)
            val generic = ArrayList<String>(16384)
            repeat(input.readInt()) { generic.add(input.readStr()) }
            AdBlockEngine.Data(
                blocked, allowed, blockedPaths, allowedPaths,
                css, cssExc, cssDomainExc, generic, input.readInt(),
            )
        }
    }.getOrNull()

    private fun writeCache(dir: File, stamp: String, d: AdBlockEngine.Data) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "parsed.bin.tmp")
            java.io.DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(CACHE_VERSION)
                out.writeStr(stamp)
                out.writeInt(d.blockedDomains.size)
                d.blockedDomains.forEach { out.writeStr(it) }
                out.writeInt(d.allowedDomains.size)
                d.allowedDomains.forEach { out.writeStr(it) }
                out.writeStrListMap(d.blockedPaths)
                out.writeStrListMap(d.allowedPaths)
                out.writeStrListMap(d.cssByDomain)
                out.writeStrListMap(d.cssExceptions)
                out.writeStrListMap(d.cssDomainExceptions)
                out.writeInt(d.genericCss.size)
                d.genericCss.forEach { out.writeStr(it) }
                out.writeInt(d.ruleCount)
            }
            tmp.renameTo(cacheFile(dir))
        }.onFailure { android.util.Log.w("PuffAD", "cache write failed", it) }
    }

    private fun java.io.DataInputStream.readStr(): String {
        val len = readInt()
        val b = ByteArray(len)
        readFully(b)
        return String(b, Charsets.UTF_8)
    }

    private fun java.io.DataInputStream.readStrListMap(cap: Int): Map<String, List<String>> {
        val map = HashMap<String, List<String>>(cap)
        repeat(readInt()) {
            val key = readStr()
            val n = readInt()
            val list = ArrayList<String>(n)
            repeat(n) { list.add(readStr()) }
            map[key] = list
        }
        return map
    }

    private fun java.io.DataOutputStream.writeStrListMap(map: Map<String, List<String>>) {
        writeInt(map.size)
        map.forEach { (key, list) ->
            writeStr(key)
            writeInt(list.size)
            list.forEach { writeStr(it) }
        }
    }

    private fun java.io.DataOutputStream.writeStr(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeInt(b.size)
        write(b)
    }

    private fun updatedAt(): Long =
        appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getLong("adblock_updated_at", 0)

    private fun loadIntoEngine(texts: List<String>, ts: Long, extra: String) {
        val data = AdBlockEngine.parse(texts)
        engine.replace(data)
        _status.value = AdBlockStatus(ruleCount = data.ruleCount, updatedAt = ts)
        writeCache(File(appContext.filesDir, DIR), "files:$ts:${extra.hashCode().toString(16)}", data)
    }

    /** 在线更新规则（手动触发） */
    fun update() {
        if (_status.value.updating) return
        _status.value = _status.value.copy(updating = true, lastError = null)
        scope.launch {
            try {
                val dir = File(appContext.filesDir, DIR).apply { mkdirs() }
                val texts = SOURCES.map { (name, url) ->
                    val text = download(url)
                    File(dir, "$name.txt").writeText(text)
                    text
                }
                val now = System.currentTimeMillis()
                appContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .edit().putLong("adblock_updated_at", now).commit()
                val extra = extraRules()
                loadIntoEngine(texts + extra, now, extra)
                _status.value = _status.value.copy(updating = false)
            } catch (e: Exception) {
                _status.value = _status.value.copy(updating = false, lastError = e.message)
            }
        }
    }

    private fun download(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }
}
