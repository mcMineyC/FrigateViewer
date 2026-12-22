package dev.frigateviewer.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MovieCreation
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.work.WorkInfo
import androidx.work.WorkManager
import coil3.compose.AsyncImage
import dev.frigateviewer.data.DownloadWorker
import dev.frigateviewer.data.Export
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.graph
import dev.frigateviewer.player.Players
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun ExportsScreen(info: ServerInfo, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val api = context.graph.api
    val scope = rememberCoroutineScope()
    var exports by remember { mutableStateOf<List<Export>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<Export?>(null) }
    var deleting by remember { mutableStateOf<Export?>(null) }
    var renaming by remember { mutableStateOf<Export?>(null) }
    val downloads by remember { WorkManager.getInstance(context).getWorkInfosByTagFlow(DownloadWorker.TAG) }
        .collectAsStateWithLifecycle(emptyList())

    fun change(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                context.toast(e.message ?: "That did not work")
            }
            refresh++
        }
    }

    LaunchedEffect(refresh) {
        while (true) {
            try {
                exports = api.exports().sortedByDescending { it.date }
                error = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Unknown error"
            }
            delay(if (exports.orEmpty().any { it.inProgress }) 2_000 else 10_000)
        }
    }

    val current = exports
    when {
        current == null && error != null -> Message("Could not load exports", error, action = "Try again", modifier = modifier) { refresh++ }
        current == null -> Loading(modifier)
        else -> LazyVerticalGrid(
            GridCells.Adaptive(260.dp), modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(downloads, key = { it.id }, span = { GridItemSpan(maxLineSpan) }) { DownloadRow(it) }
            if (current.isEmpty() && downloads.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Message("No exports", icon = Icons.Rounded.MovieCreation)
            }
            items(current, key = { it.id }) { export ->
                Card({ playing = export }, enabled = !export.inProgress) {
                    if (export.inProgress) Box(Modifier.fillMaxWidth().aspectRatio(16f / 9), androidx.compose.ui.Alignment.Center) {
                        LinearWavyProgressIndicator()
                    } else AsyncImage(
                        api.mediaUrl(export.thumbPath), null, Modifier.fillMaxWidth().aspectRatio(16f / 9),
                        contentScale = ContentScale.Crop,
                    )
                    Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp)) {
                        Text(
                            export.name.asLabel(), style = MaterialTheme.typography.titleMediumEmphasized,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Text("${info.title(export.camera)} · ${formatDay(export.date)}", style = MaterialTheme.typography.bodySmall)
                    }
                    Row(Modifier.padding(4.dp)) {
                        IconButton({
                            DownloadWorker.start(context, api.mediaUrl(export.videoPath), "${export.name}.mp4")
                        }, enabled = !export.inProgress) { Icon(Icons.Rounded.Download, "Save to phone") }
                        if (info.isAdmin) {
                            IconButton({ renaming = export }, enabled = !export.inProgress) { Icon(Icons.Rounded.Edit, "Rename") }
                            IconButton({ deleting = export }, enabled = !export.inProgress) { Icon(Icons.Rounded.Delete, "Delete") }
                        }
                    }
                }
            }
        }
    }

    playing?.let { ExportPlayer(api.mediaUrl(it.videoPath)) { playing = null } }
    deleting?.let { export ->
        AlertDialog(
            { deleting = null },
            title = { Text("Delete export?") },
            text = { Text("\"${export.name.asLabel()}\" will be permanently deleted from the server.") },
            confirmButton = { TextButton({ deleting = null; change { api.deleteExport(export.id) } }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } },
        )
    }
    renaming?.let { export ->
        var name by remember(export.id) { mutableStateOf(export.name) }
        AlertDialog(
            { renaming = null },
            title = { Text("Rename export") },
            text = { OutlinedTextField(name, { name = it.take(256) }, singleLine = true) },
            confirmButton = {
                TextButton({ renaming = null; change { api.renameExport(export.id, name.trim()) } }, enabled = name.isNotBlank()) {
                    Text("Rename")
                }
            },
            dismissButton = { TextButton({ renaming = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun DownloadRow(work: WorkInfo) {
    val context = LocalContext.current
    val uri = work.outputData.getString("uri")
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 14.dp), Arrangement.spacedBy(6.dp)) {
                Text(
                    when (work.state) {
                        WorkInfo.State.SUCCEEDED -> "Saved ${work.outputData.getString("name")}"
                        WorkInfo.State.FAILED -> "Download failed: ${work.outputData.getString("error")}"
                        WorkInfo.State.CANCELLED -> "Download cancelled"
                        else -> "Saving to phone"
                    },
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (!work.state.isFinished) {
                    val percent = work.progress.getInt("percent", 0)
                    if (percent > 0) LinearWavyProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
                    else LinearWavyProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (uri != null) IconButton({
                val send = Intent(Intent.ACTION_SEND)
                    .setType(context.contentResolver.getType(uri.toUri()) ?: "video/mp4")
                    .putExtra(Intent.EXTRA_STREAM, uri.toUri()).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, null))
            }) { Icon(Icons.Rounded.Share, "Share") }
        }
    }
}

@Composable
private fun ExportPlayer(url: String, onClose: () -> Unit) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    LifecycleStartEffect(url) {
        val created = Players.create(context, live = false, audio = true).apply {
            setMediaSource(
                ProgressiveMediaSource.Factory(OkHttpDataSource.Factory(context.graph.client)).createMediaSource(MediaItem.fromUri(url))
            )
            prepare()
            play()
        }
        player = created
        onStopOrDispose {
            player = null
            created.release()
        }
    }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black)) {
            Box(Modifier.weight(1f).fillMaxWidth(), androidx.compose.ui.Alignment.Center) {
                player?.let { ExportVideo(it) }
            }
            player?.let { ExportSeekBar(it, onClose) }
        }
    }
}
