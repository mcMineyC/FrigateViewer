package dev.frigateviewer.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.FilledIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import coil3.compose.AsyncImage
import dev.frigateviewer.data.BlockKey
import dev.frigateviewer.data.Camera
import dev.frigateviewer.data.Repository
import dev.frigateviewer.data.DownloadWorker
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.data.currentEvent
import dev.frigateviewer.data.formatDuration
import dev.frigateviewer.data.nowSeconds
import dev.frigateviewer.graph
import dev.frigateviewer.player.PLAYBACK_SPEEDS
import dev.frigateviewer.player.TilePlayback
import dev.frigateviewer.player.TimelineModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@Composable
fun TimelineScreen(info: ServerInfo, model: TimelineModel, modifier: Modifier = Modifier, onExports: () -> Unit) {
    val tiles = remember { mutableStateMapOf<String, TilePlayback>() }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) { model.run { tiles.values.toList() } }
    }
    val view = LocalView.current
    DisposableEffect(model.playing) {
        view.keepScreenOn = model.playing
        onDispose { view.keepScreenOn = false }
    }
    var exporting by remember { mutableStateOf(false) }
    val shown = info.cameras.filter { model.cameras.isEmpty() || it.id in model.cameras }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        val bar = if (wide) 116.dp else 104.dp
        Column(Modifier.fillMaxSize()) {
            Header(info, model)
            Row(Modifier.weight(1f)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Tiles(shown, model, tiles, Modifier.weight(1f).padding(start = 8.dp))
                    if (wide) Controls(info, model) { exporting = true }
                }
                Scrubber(model, Modifier.width(bar).fillMaxHeight())
            }
            if (!wide) Controls(info, model) { exporting = true }
        }
    }
    if (exporting) ExportSheet(info, model, onDismiss = { exporting = false }) {
        exporting = false
        model.selection = null
        onExports()
    }
}

@Composable
private fun Header(info: ServerInfo, model: TimelineModel) {
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                Text(formatTime(context, model.time, true), Modifier.alignByBaseline(), maxLines = 1, style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    formatDay(model.time), Modifier.alignByBaseline(), maxLines = 1, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton({ picking = true }) { Icon(Icons.Rounded.CalendarMonth, "Choose a day") }
            IconButton({ model.seek(nowSeconds() - 30) }) { Icon(Icons.Rounded.Update, "Go to now") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            FilterChip(model.cameras.isEmpty(), model::showAll, { Text("All cameras") })
            val ids = info.cameras.map { it.id }
            info.cameras.forEach { camera ->
                val selected = camera.id in model.cameras
                FilterChip(
                    selected, { model.toggle(camera.id, ids) }, { Text(camera.title) },
                    leadingIcon = if (selected) {
                        { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                    } else null,
                )
            }
        }
    }
    if (picking) {
        val zone = ZoneId.systemDefault()
        val current = Instant.ofEpochMilli((model.time * 1000).toLong()).atZone(zone)
        // The picker works in UTC days, the timeline in local time. The time of day is kept.
        val state = rememberDatePickerState(current.toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog({ picking = false }, confirmButton = {
            TextButton({
                state.selectedDateMillis?.let {
                    val day = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()
                    model.seek(day.atTime(current.toLocalTime()).atZone(zone).toEpochSecond().toDouble())
                }
                picking = false
            }) { Text("OK") }
        }) { DatePicker(state) }
    }
}

@Composable
private fun Tiles(
    cameras: List<Camera>, model: TimelineModel, tiles: MutableMap<String, TilePlayback>, modifier: Modifier,
) = BoxWithConstraints(modifier) {
    val single = cameras.singleOrNull()
    if (single != null) {
        val video = maxWidth / single.aspect
        val roomForEvents = maxHeight - video > 160.dp
        Column {
            key(single.id) {
                Zoomable((if (roomForEvents) Modifier.fillMaxWidth().height(video) else Modifier.fillMaxSize()).clip(MaterialTheme.shapes.large)) {
                    PlaybackTile(single, model, tiles, Modifier.fillMaxSize(), Alignment.Center)
                }
            }
            if (roomForEvents) NearbyEvents(single, model)
        }
        return@BoxWithConstraints
    }
    val gap = 6.dp
    val aspect = cameras.minOf { it.aspect }
    val (columns, height) = (1..cameras.size).map { columns ->
        val rows = (cameras.size + columns - 1) / columns
        columns to minOf((maxWidth - gap * (columns - 1)) / columns / aspect, (maxHeight - gap * (rows - 1)) / rows)
    }.maxBy { it.second }
    val fits = height >= 90.dp
    LazyVerticalGrid(
        if (fits) GridCells.Fixed(columns) else GridCells.Adaptive(140.dp), Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
    ) {
        items(cameras, key = { it.id }) { camera ->
            PlaybackTile(
                camera, model, tiles,
                (if (fits) Modifier.height(height) else Modifier.aspectRatio(camera.aspect))
                    .clip(MaterialTheme.shapes.large)
                    .clickable(onClickLabel = "Show only ${camera.title}") { model.showOnly(camera.id) },
                Alignment.Center,
            )
        }
    }
}

/** Events in the visible part of the scrubber. Tapping one plays it. */
@Composable
private fun NearbyEvents(camera: Camera, model: TimelineModel) {
    val context = LocalContext.current
    val timeline = context.graph.repository.timeline
    val events by remember(camera.id) {
        derivedStateOf {
            val from = model.time - model.span / 2
            val to = model.time + model.span / 2
            (Repository.blockOf(from)..Repository.blockOf(to))
                .flatMap { timeline.peek(BlockKey(camera.id, it))?.reviews.orEmpty() }
                .filter { it.start in from..to }.distinctBy { it.id }.sortedByDescending { it.start }
        }
    }
    var clicked by remember(camera.id) { mutableStateOf<String?>(null) }
    val current by remember(camera.id) { derivedStateOf { currentEvent(events, model.time, clicked)?.id } }
    val list = rememberLazyListState()
    LaunchedEffect(current) {
        val index = events.indexOfFirst { it.id == current }
        // Only scroll when the event is not fully visible, and never while a finger is on the list.
        val visible = list.layoutInfo.run {
            visibleItemsInfo.any { it.index == index && it.offset >= 0 && it.offset + it.size <= viewportEndOffset }
        }
        if (index >= 0 && !visible && !list.isScrollInProgress) list.animateScrollToItem(index)
    }
    LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(vertical = 8.dp)) {
        items(events, key = { it.id }) { event ->
            val active = event.id == current
            val background by animateColorAsState(
                if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                MaterialTheme.motionScheme.defaultEffectsSpec(), label = "current event",
            )
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(background)
                    .semantics { selected = active }
                    .clickable {
                        clicked = event.id
                        model.open(camera.id, event.start - 2)
                    }.padding(8.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                AsyncImage(
                    context.graph.api.mediaUrl(event.thumbPath), null,
                    Modifier.width(72.dp).aspectRatio(16f / 9).clip(MaterialTheme.shapes.small), contentScale = ContentScale.Crop,
                )
                Column {
                    Text(
                        event.data.objects.map { it.removeSuffix("-verified").asLabel() }.distinct().joinToString().ifEmpty { "Motion" },
                        style = MaterialTheme.typography.bodyMediumEmphasized,
                    )
                    Text(
                        formatTime(context, event.start, true), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaybackTile(
    camera: Camera, model: TimelineModel, tiles: MutableMap<String, TilePlayback>, modifier: Modifier, alignment: Alignment,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playback by remember { mutableStateOf<TilePlayback?>(null) }
    LifecycleStartEffect(camera.id) {
        val created = TilePlayback(context, camera.id, context.graph, scope)
        playback = created
        tiles[camera.id] = created
        onStopOrDispose {
            playback = null
            tiles.remove(camera.id, created)
            created.release()
        }
    }
    Box(modifier.background(Color.Black), alignment) {
        val tile = playback ?: return@Box
        Box(Modifier.aspectRatio(camera.aspect)) {
            PlayerSurface(tile.recording.player, Modifier.fillMaxSize(), SURFACE_TYPE_TEXTURE_VIEW)
            // Hidden rather than removed, because creating the surface again would delay the first frame.
            PlayerSurface(
                tile.preview.player,
                Modifier.fillMaxSize().alpha(if (tile.showPreview && tile.stillUrl == null && tile.preview.source != null) 1f else 0f),
                SURFACE_TYPE_TEXTURE_VIEW,
            )
            val still = tile.stillUrl
            if (tile.showPreview && still != null) Still(still)
        }
        val waiting = tile.blank ||
            tile.showPreview && !model.scrubbing && tile.hasRecording && !tile.reducedQuality && !tile.recording.failed
        if (waiting) LoadingIndicator(Modifier.align(Alignment.Center))
        // With one camera on screen, the selected chip already names it.
        if (model.cameras.size != 1) VideoBadge(camera.title, Modifier.align(Alignment.BottomStart).padding(8.dp))
        val status = when {
            model.scrubbing -> null
            !tile.hasRecording -> Icons.Rounded.VideocamOff to "No recording"
            tile.recording.failed -> Icons.Rounded.ErrorOutline to "Playback failed, retrying"
            tile.reducedQuality -> Icons.Rounded.Sd to "Preview quality"
            else -> null
        }
        if (status != null) VideoIcon(status.first, status.second, Modifier.align(Alignment.TopStart).padding(8.dp))
    }
}

@Composable
private fun Still(url: String) {
    var shown by remember { mutableStateOf<androidx.compose.ui.graphics.painter.Painter?>(null) }
    AsyncImage(
        url, null, Modifier.fillMaxSize(), placeholder = shown, error = shown,
        onSuccess = { shown = it.painter }, contentScale = ContentScale.FillBounds,
    )
}

@Composable
private fun Controls(info: ServerInfo, model: TimelineModel, onExport: () -> Unit) {
    val selection = model.selection
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
        if (selection != null) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                OutlinedButton({
                    model.select(model.time..maxOf(selection.endInclusive, model.time + 10))
                }, Modifier.weight(1f)) { Text("Start here", maxLines = 1) }
                OutlinedButton({
                    model.select(minOf(selection.start, model.time - 10)..model.time)
                }, Modifier.weight(1f)) { Text("End here", maxLines = 1) }
                IconButton({ model.selection = null }) { Icon(Icons.Rounded.Close, "Cancel export") }
            }
            Button(onExport, Modifier.fillMaxWidth()) {
                Text("Export ${formatDuration((selection.endInclusive - selection.start).toLong())}")
            }
            return@Column
        }
        ConnectedChoice(PLAYBACK_SPEEDS, model.speed, { "${it.toInt()}×" }, Modifier.fillMaxWidth()) { model.speed = it }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            IconButton({ model.seek(model.time - 10) }) { Icon(Icons.Rounded.Replay10, "Back 10 seconds") }
            FilledIconToggleButton(
                checked = model.playing, onCheckedChange = { model.playing = it },
                modifier = Modifier.width(96.dp).height(56.dp), shapes = IconButtonDefaults.toggleableShapes(),
            ) {
                Icon(
                    if (model.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (model.playing) "Pause" else "Play",
                )
            }
            IconButton({ model.seek(model.time + 10) }) { Icon(Icons.Rounded.Forward10, "Forward 10 seconds") }
            IconButton({
                model.playing = false
                model.span = minOf(model.span, 1800.0)
                model.select(model.time - 30..model.time + 30)
            }) { Icon(Icons.Rounded.ContentCut, "Export a clip") }
        }
    }
}

@Composable
private fun ExportSheet(info: ServerInfo, model: TimelineModel, onDismiss: () -> Unit, onStarted: () -> Unit) {
    val context = LocalContext.current
    val api = context.graph.api
    val scope = rememberCoroutineScope()
    val range = model.selection ?: return onDismiss()
    val chosen = remember { mutableStateListOf<String>().apply { addAll(model.cameras.ifEmpty { info.cameras.map { it.id } }) } }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val start = range.start.toLong()
    val end = range.endInclusive.toLong().coerceAtLeast(start + 1)

    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Text("Export clip", style = MaterialTheme.typography.headlineSmallEmphasized)
            Text(
                "${formatDay(range.start)}, ${formatTime(context, range.start, true)} to " +
                    "${formatTime(context, range.endInclusive, true)} (${formatDuration(end - start)})",
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                listOf(1, 5, 15).forEach { minutes ->
                    OutlinedButton(
                        { model.select(range.endInclusive - minutes * 60..range.endInclusive) }, Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) { Text("Last $minutes min", maxLines = 1) }
                }
            }
            info.cameras.forEach { camera ->
                fun toggle() {
                    if (!chosen.remove(camera.id)) chosen.add(camera.id)
                }
                Row(Modifier.fillMaxWidth().clickable(onClick = ::toggle), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(camera.id in chosen, { toggle() })
                    Text(camera.title)
                }
            }
            OutlinedTextField(
                name, { name = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button({
                scope.launch {
                    busy = true
                    error = null
                    val failures = mutableListOf<String>()
                    for (camera in chosen.toList()) {
                        try {
                            val label = name.ifBlank { null }?.let { if (chosen.size > 1) "$it (${info.title(camera)})" else it }
                            val result = api.startExport(camera, start, end, label)
                            if (!result.success) failures += "${info.title(camera)}: ${result.message}"
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failures += "${info.title(camera)}: ${e.message}"
                        }
                    }
                    busy = false
                    if (failures.isEmpty()) onStarted() else error = failures.joinToString("\n")
                }
            }, Modifier.fillMaxWidth(), enabled = !busy && chosen.isNotEmpty()) { Text("Export to server") }
            OutlinedButton({
                chosen.forEach { camera ->
                    val url = api.url("api/$camera/start/$start/end/$end/clip.mp4").toString()
                    val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", java.util.Locale.ROOT).format(start * 1000)
                    DownloadWorker.start(context, url, "${name.ifBlank { "Frigate" }}_${camera}_$stamp.mp4")
                }
                onStarted()
            }, Modifier.fillMaxWidth(), enabled = !busy && chosen.isNotEmpty()) { Text("Save to phone") }
        }
    }
}
