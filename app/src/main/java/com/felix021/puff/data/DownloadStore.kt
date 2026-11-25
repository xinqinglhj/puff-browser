package com.felix021.puff.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 应用自己完成的下载（HLS 分片合并），系统 DownloadManager 的条目另行查询 */
data class LocalDownload(
    val id: String,
    val title: String,
    val url: String,
    val path: String,
    /** [STATE_RUNNING] / [STATE_DONE] / [STATE_FAILED] */
    val state: Int,
    val doneSegments: Int,
    val totalSegments: Int,
    val createdAt: Long,
    val error: String? = null,
)

class DownloadStore(context: Context) {
    private val prefs = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val _items = MutableStateFlow(read())
    val items: StateFlow<List<LocalDownload>> = _items

    fun upsert(item: LocalDownload, persist: Boolean = true) {
        val next = _items.value.toMutableList()
        val idx = next.indexOfFirst { it.id == item.id }
        if (idx >= 0) next[idx] = item else next.add(0, item)
        _items.value = next
        if (persist) write(next)
    }

    fun remove(id: String) {
        _items.value.firstOrNull { it.id == id }?.let { item ->
            if (item.path.isNotBlank()) runCatching { java.io.File(item.path).delete() }
        }
        val next = _items.value.filterNot { it.id == id }
        _items.value = next
        write(next)
    }

    private fun read(): List<LocalDownload> {
        val json = prefs.getString(KEY_ITEMS, "") ?: return emptyList()
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                LocalDownload(
                    id = o.getString("id"),
                    title = o.optString("title"),
                    url = o.optString("url"),
                    path = o.optString("path"),
                    state = o.optInt("state", STATE_FAILED),
                    doneSegments = o.optInt("done"),
                    totalSegments = o.optInt("total"),
                    createdAt = o.optLong("createdAt"),
                    error = o.optString("error").takeIf { it.isNotEmpty() },
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun write(items: List<LocalDownload>) {
        prefs.edit().putString(KEY_ITEMS, JSONArray().also { arr ->
            items.forEach { d ->
                arr.put(JSONObject().apply {
                    put("id", d.id)
                    put("title", d.title)
                    put("url", d.url)
                    put("path", d.path)
                    put("state", d.state)
                    put("done", d.doneSegments)
                    put("total", d.totalSegments)
                    put("createdAt", d.createdAt)
                    put("error", d.error ?: "")
                })
            }
        }.toString()).commit()
    }

    companion object {
        const val STATE_RUNNING = 1
        const val STATE_DONE = 2
        const val STATE_FAILED = 3
        private const val KEY_ITEMS = "items"
    }
}
