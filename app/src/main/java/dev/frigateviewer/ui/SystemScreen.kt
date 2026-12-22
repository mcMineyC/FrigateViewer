package dev.frigateviewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.frigateviewer.data.ServerInfo
import dev.frigateviewer.data.number
import dev.frigateviewer.data.obj
import dev.frigateviewer.data.string
import dev.frigateviewer.graph
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.Locale

@Composable
fun SystemScreen(info: ServerInfo, modifier: Modifier = Modifier) {
    val graph = LocalContext.current.graph
    val stats by graph.repository.stats.collectAsStateWithLifecycle()
    val history by graph.repository.history.collectAsStateWithLifecycle()
    // Storage per camera is only available to administrators.
    val storage by produceState<JsonObject?>(null) {
        if (info.isAdmin) value = runCatching { graph.api.storage() }.getOrNull()
    }
    val s = stats
    if (s == null) {
        Loading(modifier)
        return
    }
    LazyVerticalStaggeredGrid(
        StaggeredGridCells.Adaptive(300.dp), modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalItemSpacing = 12.dp,
    ) {
        item {
            Section("Host") {
                val system = s.obj("cpu_usages").obj("frigate.full_system")
                Meter("CPU", system.number("cpu"), history.map { it.cpu })
                Meter("Memory", system.number("mem"), history.map { it.memory })
            }
        }
        s.obj("gpu_usages")?.forEach { (name, value) ->
            val gpu = value as? JsonObject
            item(key = "gpu-$name") {
                Section("GPU") {
                    Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Meter("Load", gpu.number("gpu"), history.map { it.gpu })
                    gpu.number("mem")?.let { Meter("Memory", it) }
                    gpu.number("compute")?.let { Meter("Compute", it) }
                    gpu.number("enc")?.let { Meter("Encoder", it) }
                    gpu.number("dec")?.let { Meter("Decoder", it) }
                    gpu.number("temp")?.let { Fact("Temperature", "$it °C") }
                }
            }
        }
        s.obj("npu_usages")?.forEach { (name, value) ->
            item(key = "npu-$name") { Section("NPU") { Meter(name, (value as? JsonObject).number("npu")) } }
        }
        item {
            Section("Storage") {
                val disks = s.obj("service").obj("storage").orEmpty()
                val names = mapOf(
                    "/media/frigate/recordings" to "Recordings", "/media/frigate/clips" to "Clips",
                    "/tmp/cache" to "Cache", "/dev/shm" to "Shared memory",
                )
                // Recordings and clips usually share one disk, which only needs to be shown once.
                disks.entries.distinctBy { (_, v) -> (v as? JsonObject).let { it.string("total") to it.string("used") } }.forEach { (path, value) ->
                    val disk = value as? JsonObject
                    val used = disk.number("used")
                    val total = disk.number("total")
                    if (used != null && total != null && total > 0) {
                        Meter(names[path] ?: path, used / total * 100, detail = "${megabytes(used)} of ${megabytes(total)}")
                    }
                }
                storage?.forEach { (camera, value) ->
                    (value as? JsonObject).number("usage")?.let { Fact(info.title(camera), megabytes(it)) }
                }
            }
        }
        item {
            Section("Detectors") {
                s.obj("detectors")?.forEach { (name, value) ->
                    val d = value as? JsonObject
                    Fact(name.uppercase(), listOfNotNull(
                        d.number("inference_speed")?.let { "$it ms" }, d.number("cpu")?.let { "$it % CPU" },
                    ).joinToString(" · "))
                }
            }
        }
        item {
            Section("Cameras") {
                info.cameras.forEach { camera ->
                    val c = s.obj("cameras").obj(camera.id)
                    Fact(camera.title, listOfNotNull(
                        c.number("camera_fps")?.let { "$it fps" }, c.string("connection_quality")?.asLabel(),
                    ).joinToString(" · "))
                }
            }
        }
        item {
            Section("Frigate") {
                val service = s.obj("service")
                val version = service.string("version")?.substringBefore('-')
                val latest = service.string("latest_version")
                val update = latest != null && latest != "unknown" && latest != version
                Fact("Version", if (update) "$version ($latest available)" else version)
                Fact("Uptime", service.number("uptime")?.toLong()?.let { "${it / 86400} d ${it / 3600 % 24} h" })
            }
        }
        item { Account(info) }
    }
}

@Composable
private fun Account(info: ServerInfo) = Section("App") {
    val graph = LocalContext.current.graph
    Fact("Account", info.profile.username)
    Fact("Server", graph.session.server?.run { "$host:$port" })
    SettingSwitch("Show auxiliary info on cameras", SHOW_AUXILIARY_INFO, default = false)
    SettingSwitch("Snapshots only on mobile data", "save_mobile_data", default = true)
    if (graph.trust.pin != null) OutlinedButton({
        graph.scope.launch {
            graph.signOut()
            graph.trust.forget()
        }
    }, Modifier.fillMaxWidth()) { Text("Forget certificate") }
    OutlinedButton({ graph.scope.launch { graph.signOut() } }, Modifier.fillMaxWidth()) { Text("Sign out") }
}

@Composable
private fun SettingSwitch(label: String, key: String, default: Boolean) {
    val prefs = LocalContext.current.graph.prefs.plain
    var on by remember { mutableStateOf(prefs.getBoolean(key, default)) }
    fun change(value: Boolean) {
        on = value
        prefs.edit { putBoolean(key, value) }
    }
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = ::change).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f).padding(end = 16.dp))
        Switch(on, null)
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Card(shape = MaterialTheme.shapes.largeIncreased) {
    Column(Modifier.fillMaxWidth().padding(20.dp), Arrangement.spacedBy(10.dp)) {
        Text(title, style = MaterialTheme.typography.titleLargeEmphasized)
        content()
    }
}

@Composable
private fun Meter(label: String, percent: Float?, history: List<Float?> = emptyList(), detail: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail ?: percent?.let { String.format(Locale.getDefault(), "%.0f %%", it) } ?: "Unknown",
                style = MaterialTheme.typography.bodyMediumEmphasized,
            )
        }
        val points = history.filterNotNull()
        if (points.size > 2) Sparkline(points)
        if (percent != null) LinearProgressIndicator(
            { (percent / 100).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(),
            color = if (percent >= 90) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun Sparkline(points: List<Float>) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(36.dp)) {
        val path = Path()
        points.forEachIndexed { i, value ->
            val at = Offset(size.width * i / (points.size - 1), size.height * (1 - (value / 100).coerceIn(0f, 1f)))
            if (i == 0) path.moveTo(at.x, at.y) else path.lineTo(at.x, at.y)
        }
        drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

private fun megabytes(value: Float) = when {
    value >= 1024 * 1024 -> String.format(Locale.getDefault(), "%.1f TB", value / 1024 / 1024)
    value >= 1024 -> String.format(Locale.getDefault(), "%.1f GB", value / 1024)
    else -> String.format(Locale.getDefault(), "%.0f MB", value)
}
