package dev.frigateviewer.ui

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.size.Size
import dev.frigateviewer.data.Camera
import dev.frigateviewer.data.CameraState
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.data.number
import dev.frigateviewer.data.obj
import dev.frigateviewer.graph
import dev.frigateviewer.player.LiveStream
import dev.frigateviewer.player.setAudioEnabled
import kotlinx.coroutines.delay

private val MIN_TILE_HEIGHT = 120.dp
const val SHOW_AUXILIARY_INFO = "show_auxiliary_info"

@Composable
fun LiveScreen(info: ServerInfo, modifier: Modifier = Modifier, onOpen: (String) -> Unit) {
    val graph = LocalContext.current.graph
    val states by graph.live.cameras.collectAsStateWithLifecycle()
    val stats by graph.repository.stats.collectAsStateWithLifecycle()
    val cameras = remember(info) { info.cameras.filter { it.config.ui.dashboard }.ifEmpty { info.cameras } }

    BoxWithConstraints(modifier.fillMaxSize().padding(8.dp)) {
        val gap = 8.dp
        val aspect = cameras.minOf { it.aspect }
        // Choose the number of columns that makes the tiles largest while all of them fit on one page.
        val (columns, height) = remember(maxWidth, maxHeight, cameras.size, aspect) {
            (1..cameras.size).map { columns ->
                val rows = (cameras.size + columns - 1) / columns
                val width = (maxWidth - gap * (columns - 1)) / columns
                columns to minOf(width / aspect, (maxHeight - gap * (rows - 1)) / rows)
            }.maxBy { it.second }
        }
        val fits = height >= MIN_TILE_HEIGHT
        val grid = if (fits) GridCells.Fixed(columns) else GridCells.Adaptive(180.dp)
        LazyVerticalGrid(
            grid, Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
        ) {
            items(cameras, key = { it.id }) { camera ->
                val fps = stats.obj("cameras").obj(camera.id).number("camera_fps")
                LiveTile(
                    camera, states[camera.id], offline = fps != null && fps < 0.1f,
                    if (fits) Modifier.height(height) else Modifier.aspectRatio(camera.aspect),
                ) { onOpen(camera.id) }
            }
        }
    }
}

@Composable
private fun LiveTile(camera: Camera, state: CameraState?, offline: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val active = state?.objects?.isNotEmpty() == true
    val outline by animateColorAsState(
        when {
            active -> MaterialTheme.colorScheme.error
            state?.motion == true -> MaterialTheme.colorScheme.tertiary
            else -> Color.Transparent
        },
        MaterialTheme.motionScheme.defaultEffectsSpec(), label = "activity",
    )
    val shape = MaterialTheme.shapes.largeIncreased
    // The tile takes the shape of the picture, so there are no black bars around it.
    var stream by remember { mutableStateOf<LiveStream?>(null) }
    var aspect by remember(camera) { mutableFloatStateOf(camera.aspect) }
    val format = stream?.observer?.format
    LaunchedEffect(format) {
        if (format != null && format.width > 0 && format.height > 0) aspect = format.width.toFloat() / format.height
    }
    Box(modifier, Alignment.Center) {
        Box(
            Modifier.aspectRatio(aspect).clip(shape).background(Color.Black).border(3.dp, outline, shape)
                .clickable(onClickLabel = "Open ${camera.title}", onClick = onClick),
        ) {
            LiveVideo(camera, camera.lowStream, Modifier.fillMaxSize()) { stream = it }
            Row(Modifier.align(Alignment.BottomStart).padding(10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                VideoBadge(camera.title)
                StateIcons(state)
            }
            if (offline) VideoBadge(
                "Offline", Modifier.align(Alignment.TopEnd).padding(10.dp), MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f),
            ) else if (active && rememberAuxiliary()) VideoBadge(
                state.objects.values.groupingBy { it }.eachCount().entries
                    .joinToString { (label, n) -> if (n > 1) "$n × ${label.asLabel()}" else label.asLabel() },
                Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
    }
}

/**
 * Motion at a glance, plus recording and detection if the user turned on auxiliary info in the settings.
 * Dimmed icons mean the feature is switched off.
 */
@Composable
fun StateIcons(state: CameraState?, modifier: Modifier = Modifier) {
    if (state == null) return
    val auxiliary = rememberAuxiliary()
    Row(modifier, Arrangement.spacedBy(4.dp)) {
        if (auxiliary) StateIcon(Icons.Rounded.FiberManualRecord, "Recording", state.recording == true, Color(0xFFFF5449))
        if (auxiliary) StateIcon(Icons.Rounded.CenterFocusStrong, "Detection", state.detecting == true, Color(0xFF83D5C9))
        if (state.motion) StateIcon(Icons.AutoMirrored.Rounded.DirectionsRun, "Motion", true, Color(0xFFFFD166))
    }
}

@Composable
private fun rememberAuxiliary(): Boolean {
    val prefs = LocalContext.current.graph.prefs.plain
    return remember { prefs.getBoolean(SHOW_AUXILIARY_INFO, false) }
}

@Composable
private fun StateIcon(icon: ImageVector, name: String, on: Boolean, color: Color) = Surface(
    Modifier.semantics { contentDescription = "$name ${if (on) "on" else "off"}" },
    shape = MaterialTheme.shapes.small, color = Color.Black.copy(alpha = 0.6f),
) {
    Icon(icon, null, Modifier.padding(3.dp).size(16.dp), tint = if (on) color else Color.White.copy(alpha = 0.3f))
}

/**
 * Live video that falls back to refreshed pictures until, or whenever, the stream is unavailable.
 * The player only exists while this is on screen, because phones have few hardware decoders.
 */
@Composable
fun LiveVideo(
    camera: Camera, stream: String?, modifier: Modifier = Modifier,
    audio: Boolean = false, badgeAlignment: Alignment = Alignment.TopStart, onStream: (LiveStream?) -> Unit = {},
) {
    val context = LocalContext.current
    val graph = context.graph
    val metered = rememberMetered()
    val allowed = !metered || !graph.prefs.plain.getBoolean("save_mobile_data", true)
    var live by remember { mutableStateOf<LiveStream?>(null) }

    LifecycleStartEffect(stream, allowed) {
        val created = if (stream != null && allowed) LiveStream(context, graph.api, graph.sockets, audio) else null
        live = created
        onStream(created)
        onStopOrDispose {
            live = null
            onStream(null)
            created?.release()
        }
    }
    val current = live
    LaunchedEffect(current) { if (current != null && stream != null) current.run(stream) }
    LaunchedEffect(current, audio) { current?.player?.setAudioEnabled(audio) }

    Box(modifier, Alignment.Center) {
        // Shape comes from the video itself once known. Detection size is only a first guess.
        val format = current?.observer?.format
        val aspect = if (format != null && format.height > 0) format.width.toFloat() / format.height else camera.aspect
        Box(Modifier.aspectRatio(aspect)) {
            if (current != null) PlayerSurface(current.player, Modifier.fillMaxSize(), SURFACE_TYPE_TEXTURE_VIEW)
            if (current?.playing != true) {
                Snapshots(camera, Modifier.fillMaxSize())
                if (current != null && current.error == null) LoadingIndicator(Modifier.align(Alignment.Center))
            }
        }
        if (current == null || current.error != null) {
            VideoIcon(Icons.Rounded.PhotoCamera, "Snapshot", Modifier.align(badgeAlignment).padding(10.dp))
        }
    }
}

@Composable
private fun Snapshots(camera: Camera, modifier: Modifier) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleTicker(1_500) { tick++ }
    val request = remember(tick) {
        ImageRequest.Builder(context)
            .data(context.graph.api.url("api/${camera.id}/latest.webp", "height" to 480, "t" to tick).toString())
            .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED)
            .size(Size.ORIGINAL).build()
    }
    // Keep the previous picture while the next one loads.
    var shown by remember { mutableStateOf<androidx.compose.ui.graphics.painter.Painter?>(null) }
    AsyncImage(
        request, "${camera.title} snapshot", modifier, placeholder = shown, error = shown,
        onSuccess = { shown = it.painter }, contentScale = ContentScale.Fit,
    )
}

@Composable
private fun LifecycleTicker(intervalMs: Long, onTick: () -> Unit) {
    var started by remember { mutableStateOf(false) }
    LifecycleStartEffect(Unit) {
        started = true
        onStopOrDispose { started = false }
    }
    LaunchedEffect(started) {
        while (started) {
            delay(intervalMs)
            onTick()
        }
    }
}

@Composable
private fun rememberMetered(): Boolean {
    val manager = LocalContext.current.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    var metered by remember { mutableStateOf(manager.isActiveNetworkMetered) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                metered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { manager.unregisterNetworkCallback(callback) }
    }
    return metered
}
