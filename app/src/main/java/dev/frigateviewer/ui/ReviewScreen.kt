package dev.frigateviewer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material3.Badge
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import dev.frigateviewer.data.MotionBucket
import dev.frigateviewer.data.Review
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.data.nowSeconds
import dev.frigateviewer.graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class Kind(val label: String, val severity: String?) {
    Alerts("Alerts", "alert"), Detections("Detections", "detection"), Motion("Motion", null)
}

private const val PAGE = 60

/** Joins neighbouring motion samples into single entries, newest first. */
internal fun motionRuns(buckets: List<MotionBucket>, scale: Int): List<Review> =
    buckets.filter { it.motion > 0 }.groupBy { it.camera }.flatMap { (camera, samples) ->
        val runs = mutableListOf<Review>()
        for (s in samples.sortedBy { it.start }) {
            val last = runs.lastOrNull()
            if (last != null && s.start <= last.end!! + scale) runs[runs.lastIndex] = last.copy(end = s.start + scale)
            else runs += Review("motion-$camera-${s.start}", camera, s.start, s.start + scale, "motion", reviewed = true)
        }
        runs
    }.sortedByDescending { it.start }

@Composable
fun ReviewScreen(info: ServerInfo, modifier: Modifier = Modifier, onOpen: (String, Double) -> Unit) {
    val context = LocalContext.current
    val api = context.graph.api
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(Kind.Alerts) }
    var camera by rememberSaveable { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<Review>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var refreshing by remember { mutableStateOf(false) }
    var complete by remember { mutableStateOf(false) }
    val list = rememberLazyListState()

    suspend fun page(before: Double?): List<Review> {
        val cameras = camera ?: "all"
        return if (kind == Kind.Motion) {
            val now = nowSeconds()
            motionRuns(api.motion(now - 86_400, now, cameras, 30), 30)
        } else {
            // Frigate only looks at the last day unless a start time is given.
            api.reviews(after = 0.0, before = before, cameras = cameras, severity = kind.severity, limit = PAGE)
        }
    }

    suspend fun load(before: Double?) {
        try {
            val next = page(before)
            items = if (before == null) next else (items.orEmpty() + next).distinctBy { it.id }
            complete = kind == Kind.Motion || next.size < PAGE
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "Could not load"
        }
    }

    LaunchedEffect(kind, camera) {
        items = null
        list.scrollToItem(0)
    }
    LaunchedEffect(kind, camera, refresh) {
        load(null)
        refreshing = false
        snapshotFlow { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= (items?.size ?: 0) - 10 }
            .collect { nearEnd -> if (nearEnd && !complete) items?.lastOrNull()?.let { load(it.start) } }
    }

    Column(modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            ConnectedChoice(Kind.entries, kind, { it.label }, Modifier.weight(1f)) { kind = it }
            val unseen = items.orEmpty().filter { !it.reviewed }.map { it.id }
            IconButton({
                scope.launch {
                    runCatching { api.markReviewed(unseen) }
                        .onSuccess { items = items?.map { if (it.id in unseen) it.copy(reviewed = true) else it } }
                        .onFailure { context.toast(it.message ?: "Could not mark as reviewed") }
                }
            }, enabled = unseen.isNotEmpty()) { Icon(Icons.Rounded.DoneAll, "Mark all shown as reviewed") }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(camera == null, { camera = null }, { Text("All cameras") })
            info.cameras.forEach { FilterChip(camera == it.id, { camera = it.id }, { Text(it.title) }) }
        }
        val current = items
        when {
            current == null && error != null -> Message("Could not load events", error, action = "Try again") { refresh++ }
            current == null -> Loading()
            else -> PullToRefreshBox(refreshing, { refreshing = true; refresh++ }, Modifier.fillMaxSize()) {
                LazyColumn(
                    Modifier.fillMaxSize(), list, PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    if (current.isEmpty()) item {
                        Message("No ${kind.label.lowercase()}", icon = Icons.Rounded.EventAvailable)
                    }
                    itemsIndexed(current, key = { _, it -> it.id }) { i, item ->
                        val day = formatDay(item.start)
                        if (i == 0 || formatDay(current[i - 1].start) != day) Text(
                            day, Modifier.padding(top = 12.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        ReviewRow(info, item, i, current.size) { onOpen(item.camera, item.start - 2) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReviewRow(info: ServerInfo, item: Review, index: Int, count: Int, onClick: () -> Unit) {
    val context = LocalContext.current
    val api = context.graph.api
    val what = (item.data.objects + item.data.audio).map { it.removeSuffix("-verified").asLabel() }.distinct()
    // Motion has no thumbnail of its own, so a frame of its recording is used. Recording may cover only
    // part of the sampled period, so a few moments are tried.
    val pictures = remember(item.id) {
        if (item.severity != "motion") listOf(api.mediaUrl(item.thumbPath))
        else {
            val length = (item.end ?: item.start) - item.start
            listOf(0.5, 0.25, 0.75, 0.1, 0.9).map {
                api.url("api/${item.camera}/recordings/${item.start + length * it}/snapshot.jpg", "height" to 180).toString()
            }
        }
    }
    var picture by remember(item.id) { mutableIntStateOf(0) }
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        leadingContent = {
            AsyncImage(
                pictures[picture], null,
                Modifier.width(112.dp).aspectRatio(16f / 9).clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentScale = ContentScale.Crop, onError = { if (picture < pictures.lastIndex) picture++ },
            )
        },
        supportingContent = {
            val time = formatTime(context, item.start)
            Text(if (what.isEmpty()) time else "${info.title(item.camera)} · $time")
        },
        trailingContent = { if (!item.reviewed) Badge() },
    ) {
        Text(what.joinToString().ifEmpty { info.title(item.camera) })
    }
}
