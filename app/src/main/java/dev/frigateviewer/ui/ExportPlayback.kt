package dev.frigateviewer.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import kotlinx.coroutines.delay

@Composable
fun ExportVideo(player: ExoPlayer) {
    var ratio by remember(player) { mutableFloatStateOf(16f / 9) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0) ratio = size.width * size.pixelWidthHeightRatio / size.height
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    PlayerSurface(player, Modifier.aspectRatio(ratio), SURFACE_TYPE_TEXTURE_VIEW)
}

@Composable
fun ExportSeekBar(player: ExoPlayer, onClose: () -> Unit) {
    var position by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(true) }
    LaunchedEffect(player) {
        while (true) {
            if (!dragging && player.duration > 0) position = player.currentPosition.toFloat() / player.duration
            playing = player.isPlaying
            delay(200)
        }
    }
    Row(Modifier.safeDrawingPadding().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton({
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (playing) player.pause() else player.play()
        }) { Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Play") }
        Slider(position, {
            dragging = true
            position = it
        }, Modifier.weight(1f).padding(horizontal = 12.dp), onValueChangeFinished = {
            if (player.duration > 0) player.seekTo((position * player.duration).toLong())
            dragging = false
        })
        FilledTonalIconButton(onClose) { Icon(Icons.Rounded.Close, "Close") }
    }
}
