package com.felix021.puff.ui.screen

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import android.webkit.CookieManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.felix021.puff.R
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.ui.PlayerState
import kotlinx.coroutines.delay
import java.util.Locale

/** 全屏独立播放器：视频 + 剧集选择 + 下载（覆盖在浏览页之上，返回键先关播放器） */
@Composable
fun PlayerOverlay(controller: BrowserController) {
    val player = controller.player.value ?: return
    BackHandler { controller.closePlayer() }
    val activity = controller.activity
    // 播放器按视频宽高比自动切横竖屏；退出时恢复系统自动旋转
    DisposableEffect(Unit) {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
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
                if (!player.local && !player.resolving && player.mediaUrl.isNotEmpty()) {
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
                    player.error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            player.error,
                            color = Color(0xFFFFB4AB),
                            modifier = Modifier.padding(24.dp),
                        )
                        TextButton(onClick = { controller.retryPlayer() }) {
                            Text(stringResource(R.string.player_retry))
                        }
                    }
                    else -> PlayerVideo(
                        player,
                        controller::reportPlayerError,
                    ) { ratio ->
                        val target = if (ratio > 1.05f) {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                        } else {
                            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                        }
                        if (activity.requestedOrientation != target) {
                            activity.requestedOrientation = target
                        }
                    }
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

/**
 * 播放画面：MediaPlayer + TextureView（不再用 SurfaceView）。
 * 模拟器/部分机型上 VideoView 的独立 surface 合成异常会整块黑（连顶部标题一起黑），
 * 而 TextureView 在应用窗口内绘制，不受影响；同时恢复画面后旋转/缩放也更稳。
 */
@Composable
private fun PlayerVideo(player: PlayerState, onError: () -> Unit, onAspect: (Float) -> Unit) {
    val context = LocalContext.current
    val currentOnError by rememberUpdatedState(onError)
    val currentOnAspect by rememberUpdatedState(onAspect)
    var prepared by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var ratio by remember { mutableFloatStateOf(16f / 9f) }
    var showControls by remember { mutableStateOf(true) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }

    val engine = remember {
        VideoEngine(
            context = context,
            onError = { currentOnError() },
            onPrepared = { total, r ->
                prepared = true
                buffering = false
                duration = total
                ratio = r
                currentOnAspect(r)
            },
            onPlaying = { p ->
                playing = p
                if (p) buffering = false
            },
            onSize = { r ->
                ratio = r
                currentOnAspect(r)
            },
            onBuffering = { b -> buffering = b },
        )
    }

    LaunchedEffect(player.mediaUrl) {
        prepared = false
        playing = false
        buffering = true
        position = 0
        duration = 0
        ratio = 16f / 9f
        dragging = false
        engine.load(
            player.mediaUrl,
            player.userAgent,
            if (!player.local) player.pageUrl.takeIf { it.startsWith("http") } else null,
        )
    }
    DisposableEffect(Unit) { onDispose { engine.release() } }

    // 播放进度：每 0.5s 拉一次（拖动进度条时不覆盖用户位置）
    LaunchedEffect(Unit) {
        while (true) {
            if (prepared && !dragging) position = engine.positionMs()
            delay(500)
        }
    }
    // 播放中 3.5s 后自动隐藏控制条，点画面再唤出
    LaunchedEffect(showControls, playing) {
        if (showControls && playing) {
            delay(3500)
            showControls = false
        }
    }

    // 横屏时容器高度可能小于按宽度算出的 16:9 高度，画面外框会溢出并盖住顶部栏；
    // 只给宽高比、让 aspectRatio 在容器内取最大可用尺寸（先宽后高自动回退），并裁剪兜底
    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds()) {
        Box(
            Modifier
                .aspectRatio(ratio)
                .align(Alignment.Center),
        ) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) =
                                engine.attach(st)
                            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
                            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                                engine.detach()
                                return true
                            }
                            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                        }
                    }
                },
                update = { tv ->
                    tv.surfaceTexture?.let { engine.attach(it) }
                    tv.keepScreenOn = true
                },
                modifier = Modifier.fillMaxSize(),
            )
            // 点画面：显示/收起控制条（不自动暂停，避免误触打断播放）
            Box(
                Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { showControls = !showControls },
            )
        }

        if (!prepared || buffering) {
            CircularProgressIndicator(
                Modifier.align(Alignment.Center),
                color = Color.White,
            )
        }

        if (showControls) {
            Row(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xB3000000))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { engine.toggle(); showControls = true }) {
                    Icon(
                        if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(
                            if (playing) R.string.player_pause else R.string.player_play,
                        ),
                        tint = Color.White,
                    )
                }
                Text(
                    fmtTime(if (dragging) dragValue.toLong() else position),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
                Slider(
                    value = (if (dragging) dragValue else position.coerceIn(0, duration.coerceAtLeast(0)))
                        .toFloat(),
                    onValueChange = { v ->
                        dragging = true
                        dragValue = v
                    },
                    onValueChangeFinished = {
                        engine.seekTo(dragValue.toLong())
                        position = dragValue.toLong()
                        dragging = false
                        showControls = true
                    },
                    valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(
                    fmtTime(duration),
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

private fun fmtTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/**
 * MediaPlayer 生命周期封装：Surface 可能先于/晚于媒体地址到达，两边都到齐才 prepare。
 * 同一实例服务多次切集（load 会释放旧片），离开播放器时 release 避免后台声音。
 */
private class VideoEngine(
    private val context: Context,
    private val onError: () -> Unit,
    private val onPrepared: (durationMs: Long, ratio: Float) -> Unit,
    private val onPlaying: (Boolean) -> Unit,
    private val onSize: (ratio: Float) -> Unit,
    private val onBuffering: (Boolean) -> Unit,
) {
    private var mp: MediaPlayer? = null
    private var surface: Surface? = null
    private var released = false
    private var url: String? = null
    private var userAgent: String? = null
    private var referer: String? = null

    fun attach(st: SurfaceTexture) {
        if (released) return
        if (surface?.isValid == true) return
        surface?.release()
        surface = Surface(st)
        url?.let { prepare(it) }
    }

    fun detach() {
        runCatching { mp?.release() }
        mp = null
        surface?.release()
        surface = null
    }

    fun load(mediaUrl: String, ua: String?, refererUrl: String?) {
        url = mediaUrl
        userAgent = ua
        referer = refererUrl
        if (surface != null) prepare(mediaUrl)
    }

    private fun prepare(mediaUrl: String) {
        runCatching { mp?.release() }
        mp = null
        val p = MediaPlayer()
        try {
            p.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            p.setSurface(surface)
            // 多数影视 CDN 校验来源页/UA/Cookie，缺 Referer 会 403 或直接停播
            val headers = HashMap<String, String>()
            userAgent?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
            referer?.takeIf { it.startsWith("http") }?.let { headers["Referer"] = it }
            runCatching { CookieManager.getInstance().getCookie(mediaUrl) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
            p.setDataSource(context, Uri.parse(mediaUrl), headers)
            p.setOnPreparedListener { m ->
                if (released) return@setOnPreparedListener
                val w = m.videoWidth
                val h = m.videoHeight
                onPrepared(m.duration.toLong(), if (w > 0 && h > 0) w.toFloat() / h else 16f / 9f)
                m.start()
                onPlaying(true)
            }
            p.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) onSize(w.toFloat() / h)
            }
            p.setOnCompletionListener { onPlaying(false) }
            p.setOnInfoListener { _, what, _ ->
                when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> onBuffering(true)
                    MediaPlayer.MEDIA_INFO_BUFFERING_END -> onBuffering(false)
                }
                false
            }
            p.setOnErrorListener { _, _, _ ->
                onBuffering(false)
                onError()
                true
            }
            p.prepareAsync()
            mp = p
        } catch (t: Throwable) {
            runCatching { p.release() }
            onBuffering(false)
            onError()
        }
    }

    fun toggle() {
        val m = mp ?: return
        runCatching {
            if (m.isPlaying) {
                m.pause()
                onPlaying(false)
            } else {
                m.start()
                onPlaying(true)
            }
        }
    }

    fun seekTo(ms: Long) {
        runCatching { mp?.seekTo(ms.coerceAtLeast(0).toInt()) }
    }

    fun positionMs(): Long = runCatching { mp?.currentPosition?.toLong() ?: 0L }.getOrDefault(0L)

    fun release() {
        released = true
        runCatching { mp?.release() }
        mp = null
        surface?.release()
        surface = null
        url = null
    }
}
