package com.felix021.puff.util

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * 应用内运行日志：按天落盘到 filesDir/logs，同时镜像到 logcat（tag=Puff）。
 * 日志页读取最近的条目；启动时按保留天数清理旧文件。
 */
object AppLog {
    private const val MAX_LINE = 1200
    private const val MAX_READ_LINES = 3000
    private const val TAG = "Puff"

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PuffLog").apply { isDaemon = true }
    }
    private val format = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    }
    private val fileStamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    }
    private val revisionCounter = AtomicInteger(0)

    @Volatile
    private var dir: File? = null

    private val _revision = MutableStateFlow(0)

    /** 每次写入递增，日志页据此刷新 */
    val revision: StateFlow<Int> = _revision

    fun init(context: Context) {
        if (dir != null) return
        dir = File(context.applicationContext.filesDir, "logs").apply {
            runCatching { mkdirs() }
        }
    }

    fun d(tag: String, message: String) = write('D', Log.DEBUG, tag, message)

    fun i(tag: String, message: String) = write('I', Log.INFO, tag, message)

    fun w(tag: String, message: String) = write('W', Log.WARN, tag, message)

    fun e(tag: String, message: String, tr: Throwable? = null) =
        write(
            'E', Log.ERROR, tag,
            if (tr == null) message else message + "\n" + Log.getStackTraceString(tr),
        )

    /** 未捕获异常：同步落盘，避免进程被杀时日志还在队列里 */
    fun crash(tr: Throwable) {
        val text = Log.getStackTraceString(tr)
        Log.e("$TAG/Crash", text)
        val d = dir ?: return
        runCatching { fileFor(d).appendText("${stamp()} E/Crash: $text\n") }
    }

    /** 启动时清理保留天数之外的日志文件 */
    fun cleanup(retentionDays: Int) {
        val d = dir ?: return
        val cutoff = System.currentTimeMillis() - retentionDays.coerceAtLeast(1) * 86_400_000L
        executor.execute {
            d.listFiles()?.forEach { f ->
                if (f.isFile && f.lastModified() < cutoff) runCatching { f.delete() }
            }
        }
    }

    fun clear() {
        val d = dir ?: return
        executor.execute {
            d.listFiles()?.forEach { runCatching { it.delete() } }
            _revision.value = revisionCounter.incrementAndGet()
        }
    }

    /** 读取日志，最新的在前；最多返回 [maxLines] 行 */
    fun read(maxLines: Int = MAX_READ_LINES): List<String> {
        val d = dir ?: return emptyList()
        val files = d.listFiles()
            ?.filter { it.isFile && it.name.startsWith("puff-") && it.name.endsWith(".log") }
            ?.sortedBy { it.name }
            .orEmpty()
        if (files.isEmpty()) return emptyList()
        val out = ArrayList<String>(minOf(maxLines, 256))
        for (i in files.indices.reversed()) {
            val lines = runCatching { files[i].readLines() }.getOrDefault(emptyList())
            for (j in lines.indices.reversed()) {
                out.add(lines[j])
                if (out.size >= maxLines) return out
            }
        }
        return out
    }

    private fun write(level: Char, priority: Int, tag: String, message: String) {
        val text = message.take(MAX_LINE)
        Log.println(priority, TAG, "$tag: $text")
        val d = dir ?: return
        val line = "${stamp()} $level/$tag: $text\n"
        executor.execute {
            runCatching { fileFor(d).appendText(line) }
            // 落盘后再通知：日志页读文件，先通知会读到缺最新一条的旧内容
            _revision.value = revisionCounter.incrementAndGet()
        }
    }

    private fun fileFor(d: File) = File(d, "puff-${fileStamp.get()!!.format(Date())}.log")

    private fun stamp(): String = format.get()!!.format(Date())
}
