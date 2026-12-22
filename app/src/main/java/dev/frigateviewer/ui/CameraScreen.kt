package dev.frigateviewer.ui

import android.app.PictureInPictureParams
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.edit
import androidx.core.util.Consumer
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.frigateviewer.data.Camera
import dev.frigateviewer.data.DownloadWorker
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.data.nowSeconds
import dev.frigateviewer.data.number
import dev.frigateviewer.data.obj
import dev.frigateviewer.data.string
import dev.frigateviewer.graph
import dev.frigateviewer.player.LiveStream
import dev.frigateviewer.player.Players

@Composable
fun CameraScreen(info: ServerInfo, camera: Camera, onBack: () -> Unit, onTimeline: (Double) -> Unit) {
    val context = LocalContext.current
    val graph = context.graph
    val activity = LocalActivity.current as? ComponentActivity
    val states by graph.live.cameras.collectAsStateWithLifecycle()
    var audio by rememberSaveable { mutableStateOf(false) }
    // Starts in the best quality the hardware can decode. The button still allows more.
    val tooLargeKey = "main_too_large_${camera.id}"
    var high by rememberSaveable { mutableStateOf(!graph.prefs.plain.getBoolean(tooLargeKey, false)) }
    var chosen by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var stream by remember { mutableStateOf<LiveStream?>(null) }
    val format = stream?.observer?.format
    LaunchedEffect(format) {
        if (high && format != null && camera.lowStream != camera.highStream) {
            val tooLarge = !Players.hardwareFits(format)
            graph.prefs.plain.edit { putBoolean(tooLargeKey, tooLarge) }
            if (tooLarge && !chosen) high = false
        }
    }
    var pip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity) {
        val listener = Consumer<PictureInPictureModeChangedInfo> { pip = it.isInPictureInPictureMode }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }

    // The background is always black here, so the system icons must be light in every theme.
    val window = activity?.window
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val before = bars?.isAppearanceLightStatusBars
        bars?.isAppearanceLightStatusBars = false
        onDispose { if (before != null) bars.isAppearanceLightStatusBars = before }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Zoomable(Modifier.fillMaxSize(), enabled = !pip) {
            LiveVideo(
                camera, if (high) camera.highStream else camera.lowStream, Modifier.fillMaxSize(),
                audio = audio, badgeAlignment = Alignment.BottomStart,
            ) { stream = it }
        }
        if (pip) return@Box

        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().safeDrawingPadding().padding(12.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(
                camera.title, Modifier.weight(1f), Color.White,
                style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1,
            )
            StateIcons(states[camera.id])
        }
        HorizontalFloatingToolbar(
            expanded = true, modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(16.dp),
        ) {
            IconButton({ audio = !audio }) {
                Icon(
                    if (audio) Icons.AutoMirrored.Rounded.VolumeUp else Icons.AutoMirrored.Rounded.VolumeOff,
                    if (audio) "Mute" else "Unmute",
                )
            }
            if (camera.lowStream != camera.highStream) IconButton({ high = !high; chosen = true }) {
                Icon(if (high) Icons.Rounded.Hd else Icons.Rounded.Sd, if (high) "Use low quality" else "Use high quality")
            }
            IconButton({
                val url = graph.api.url("api/${camera.id}/latest.jpg", "quality" to 95, "t" to System.currentTimeMillis())
                DownloadWorker.start(context, url.toString(), "${camera.id}_${System.currentTimeMillis()}.jpg")
                context.toast("Saving snapshot")
            }) { Icon(Icons.Rounded.PhotoCamera, "Save snapshot") }
            IconButton({ onTimeline(nowSeconds() - 60) }) { Icon(Icons.Rounded.History, "Open timeline") }
            IconButton({
                val ratio = Rational((camera.aspect * 1000).toInt().coerceIn(420, 2380), 1000)
                runCatching {
                    activity?.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(ratio).build())
                }
            }) { Icon(Icons.Rounded.PictureInPictureAlt, "Picture in picture") }
            IconButton({ details = true }) { Icon(Icons.Rounded.Info, "Camera details") }
        }
    }
    if (details) ModalBottomSheet({ details = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) { Details(info, camera, stream) }
}

@Composable
private fun Details(info: ServerInfo, camera: Camera, stream: LiveStream?) {
    val context = LocalContext.current
    val graph = context.graph
    val states by graph.live.cameras.collectAsStateWithLifecycle()
    val stats by graph.repository.stats.collectAsStateWithLifecycle()
    val state = states[camera.id]
    val host by produceState<Result<String?>?>(null, camera.id) {
        value = runCatching { graph.repository.cameraHost(camera) }
    }
    val portKey = "web_port_${camera.id}"
    var port by remember { mutableStateOf(graph.prefs.plain.getString(portKey, "") ?: "") }

    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
        Arrangement.spacedBy(16.dp),
    ) {
        Text(camera.title, style = MaterialTheme.typography.headlineSmallEmphasized)

        if (info.isAdmin) {
            FeatureSwitch("Detection", state?.detecting) { graph.live.toggle(camera.id, "detect", it) }
            FeatureSwitch("Recording", state?.recording) { graph.live.toggle(camera.id, "recordings", it) }
        } else {
            Fact("Detection", state?.detecting.onOff())
            Fact("Recording", state?.recording.onOff())
        }
        state?.objects?.values?.takeIf { it.isNotEmpty() }?.let { found -> Fact("Tracking", found.joinToString { it.asLabel() }) }

        val cam = stats.obj("cameras").obj(camera.id)
        Fact("Connection", cam.string("connection_quality")?.asLabel())
        stream?.observer?.format?.let { f ->
            Fact("Stream", "${f.width} × ${f.height}, ${f.sampleMimeType?.substringAfter('/')?.uppercase()}")
        }
        stream?.observer?.decoder?.let { Fact("Decoder", if (it.hardware) "Hardware" else "Software") }

        val address = host?.getOrNull()
        Fact(
            "Address",
            when {
                host == null -> "Looking up…"
                address != null -> address
                else -> "Not found"
            },
        )
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            OutlinedTextField(
                port, { text ->
                    port = text.filter(Char::isDigit).take(5)
                    graph.prefs.plain.edit { putString(portKey, port) }
                },
                Modifier.width(112.dp), label = { Text("Port") }, placeholder = { Text("80") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Button({
                val scheme = if (port == "443" || port == "8443") "https" else "http"
                context.openWeb("$scheme://$address" + if (port.isEmpty()) "" else ":$port")
            }, Modifier.weight(1f), enabled = address != null) {
                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null)
                Text("Open camera page", Modifier.padding(start = 8.dp))
            }
        }
    }
}

private fun Boolean?.onOff() = when (this) {
    true -> "On"
    false -> "Off"
    null -> null
}

@Composable
private fun FeatureSwitch(label: String, on: Boolean?, onChange: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(on == true, onChange, enabled = on != null)
    }

@Composable
fun Fact(label: String, value: String?) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
    Text(label, Modifier.weight(0.4f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Text(value ?: "Unknown", Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMediumEmphasized)
}

/** Pinch to zoom, drag to move, double tap to reset or zoom in. */
@Composable
fun Zoomable(modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    fun move(to: Offset) {
        val x = size.width * (scale - 1) / 2
        val y = size.height * (scale - 1) / 2
        offset = Offset(to.x.coerceIn(-x, x), to.y.coerceIn(-y, y))
    }

    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 8f)
        move(offset + pan)
    }
    Box(
        modifier.clipToBounds().onSizeChanged { size = it }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale > 1f) 1f else 2.5f
                    move(Offset.Zero)
                })
            }
            .transformable(transform, canPan = { scale > 1f }, enabled = enabled),
    ) {
        Box(Modifier.fillMaxSize().graphicsLayer {
            val zoom = if (enabled) scale else 1f
            scaleX = zoom
            scaleY = zoom
            if (enabled) {
                translationX = offset.x
                translationY = offset.y
            }
        }) { content() }
    }
}
