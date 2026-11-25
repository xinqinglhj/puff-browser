package com.felix021.puff.ui.screen

import android.app.DownloadManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.felix021.puff.R
import com.felix021.puff.data.DownloadStore
import com.felix021.puff.data.LocalDownload
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.ui.Screen
import com.felix021.puff.util.HlsDownloader
import java.io.File

private data class SystemDownload(
    val id: Long,
    val title: String,
    val status: Int,
    val done: Long,
    val total: Long,
)

/** 下载中心：应用自建 HLS 下载 + 系统 DownloadManager 条目，统一播放/删除 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(controller: BrowserController) {
    val context = LocalContext.current
    val store = controller.container.downloads
    val local by store.items.collectAsState()
    val dm = remember { context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager }
    var system by remember { mutableStateOf(emptyList<SystemDownload>()) }

    fun reloadSystem() {
        system = runCatching { querySystem(dm) }.getOrDefault(emptyList())
    }

    LaunchedEffect(Unit) { reloadSystem() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.downloads_title)) },
                navigationIcon = {
                    IconButton(onClick = { controller.screen.value = Screen.Browser }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                actions = {
                    IconButton(onClick = { reloadSystem() }) {
                        Icon(Icons.Filled.Refresh, contentDescription = stringResource(R.string.retry))
                    }
                },
            )
        },
    ) { pad ->
        if (local.isEmpty() && system.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(pad), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.downloads_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize().padding(pad)) {
            items(local, key = { "l" + it.id }) { item ->
                LocalDownloadRow(
                    item = item,
                    onPlay = {
                        if (item.path.isBlank()) return@LocalDownloadRow
                        val file = File(item.path)
                        if (file.exists()) {
                            controller.playDownloaded(android.net.Uri.fromFile(file), item.title)
                        } else {
                            toast(context, R.string.download_play_local_failed)
                        }
                    },
                    onDelete = {
                        if (item.state == DownloadStore.STATE_RUNNING) HlsDownloader.cancel(item.id)
                        store.remove(item.id)
                    },
                )
            }
            items(system, key = { "s" + it.id }) { item ->
                SystemDownloadRow(
                    item = item,
                    onPlay = {
                        runCatching { dm.getUriForDownloadedFile(item.id) }.getOrNull()?.let { uri ->
                            controller.playDownloaded(uri, item.title)
                        } ?: toast(context, R.string.download_open_failed)
                    },
                    onDelete = {
                        runCatching { dm.remove(item.id) }
                        reloadSystem()
                    },
                )
            }
        }
    }
}

@Composable
private fun LocalDownloadRow(item: LocalDownload, onPlay: () -> Unit, onDelete: () -> Unit) {
    val done = item.state == DownloadStore.STATE_DONE
    DownloadRow(
        title = item.title,
        status = localStatusText(item),
        progress = if (item.state == DownloadStore.STATE_RUNNING && item.totalSegments > 0) {
            item.doneSegments.toFloat() / item.totalSegments
        } else null,
        enabled = done,
        onPlay = onPlay,
        onDelete = onDelete,
    )
}

@Composable
private fun SystemDownloadRow(item: SystemDownload, onPlay: () -> Unit, onDelete: () -> Unit) {
    DownloadRow(
        title = item.title,
        status = systemStatusText(item),
        progress = if (item.status == DownloadManager.STATUS_RUNNING && item.total > 0) {
            item.done.toFloat() / item.total
        } else null,
        enabled = item.status == DownloadManager.STATUS_SUCCESSFUL,
        onPlay = onPlay,
        onDelete = onDelete,
    )
}

@Composable
private fun DownloadRow(
    title: String,
    status: String,
    progress: Float?,
    enabled: Boolean,
    onPlay: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onPlay)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    title.ifBlank { stringResource(R.string.downloads_title) },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (progress != null) {
                    LinearProgressIndicator(
                        progress = { progress.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, end = 12.dp),
                    )
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete))
            }
        }
    }
}

@Composable
private fun localStatusText(item: LocalDownload): String = when (item.state) {
    DownloadStore.STATE_RUNNING -> stringResource(
        R.string.download_status_running,
        if (item.totalSegments > 0) item.doneSegments * 100 / item.totalSegments else 0,
    )
    DownloadStore.STATE_DONE -> stringResource(R.string.download_status_done)
    else -> stringResource(R.string.download_status_failed)
}

@Composable
private fun systemStatusText(item: SystemDownload): String = when (item.status) {
    DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING -> stringResource(
        R.string.download_status_running,
        if (item.total > 0) (item.done * 100 / item.total).toInt() else 0,
    )
    DownloadManager.STATUS_SUCCESSFUL -> stringResource(R.string.download_status_done)
    else -> stringResource(R.string.download_status_failed)
}

private fun querySystem(dm: DownloadManager): List<SystemDownload> {
    val out = mutableListOf<SystemDownload>()
    dm.query(DownloadManager.Query()).use { c ->
        while (c.moveToNext()) {
            out.add(
                SystemDownload(
                    id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)),
                    title = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)).orEmpty(),
                    status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                    done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                    total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)),
                ),
            )
        }
    }
    return out.sortedByDescending { it.id }
}

private fun toast(context: Context, res: Int) {
    android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show()
}
