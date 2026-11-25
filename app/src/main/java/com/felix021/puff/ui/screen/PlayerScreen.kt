package com.felix021.puff.ui.screen

import android.net.Uri
import android.view.WindowManager
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.felix021.puff.R
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.ui.PlayerState

/** 全屏独立播放器：视频 + 剧集选择 + 下载（覆盖在浏览页之上，返回键先关播放器） */
@Composable
fun PlayerOverlay(controller: BrowserController) {
    val player = controller.player.value ?: return
    BackHandler { controller.closePlayer() }
    val activity = controller.activity
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    Surface(Modifier.fillMaxSize(), color = Color.Black) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { controller.closePlayer() }) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.close), tint = Color.White)
                }
                Text(
                    player.title.ifBlank { stringResource(R.string.downloads_title) },
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
                )
                if (!player.local) {
                    TextButton(onClick = { controller.downloadPlayerVideo() }) {
                        Icon(Icons.Filled.Download, null, tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.download), Modifier.padding(start = 4.dp))
                    }
                }
            }
            Box(
                Modifier.weight(1f).fillMaxWidth().background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    player.resolving -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Color.White)
                        Text(
                            stringResource(R.string.player_resolving),
                            color = Color.White,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                    player.error != null -> Text(
                        player.error,
                        color = Color(0xFFFFB4AB),
                        modifier = Modifier.padding(24.dp),
                    )
                    else -> PlayerVideo(player, controller::reportPlayerError)
                }
            }
            if (player.episodes.isNotEmpty()) {
                Text(
                    stringResource(R.string.player_episodes),
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp),
                )
                EpisodeRow(player, controller::selectPlayerEpisode)
            }
        }
    }
}

@Composable
private fun EpisodeRow(player: PlayerState, onSelect: (Int) -> Unit) {
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        itemsIndexed(player.episodes) { index, ep ->
            FilterChip(
                selected = index == player.currentIndex,
                onClick = { onSelect(index) },
                label = {
                    Text(
                        ep.first,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun PlayerVideo(player: PlayerState, onError: () -> Unit) {
    val currentOnError by rememberUpdatedState(onError)
    AndroidView(
        factory = { ctx ->
            VideoView(ctx).apply {
                setBackgroundColor(android.graphics.Color.BLACK)
                val mc = MediaController(ctx)
                mc.setAnchorView(this)
                setMediaController(mc)
                setOnPreparedListener { it.isLooping = false; start() }
                setOnErrorListener { _, _, _ -> currentOnError(); true }
            }
        },
        update = { vv ->
            if (vv.tag != player.mediaUrl) {
                vv.tag = player.mediaUrl
                runCatching { vv.setVideoURI(Uri.parse(player.mediaUrl)) }
                    .onFailure { currentOnError() }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}
