package dev.frigateviewer.player

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import dev.frigateviewer.data.BlockKey
import dev.frigateviewer.data.HourKey
import dev.frigateviewer.data.Repository
import dev.frigateviewer.data.nowSeconds
import dev.frigateviewer.graph
import kotlinx.coroutines.delay

val PLAYBACK_SPEEDS = listOf(1f, 2f, 4f, 8f, 16f)

/** Shared clock for every camera on the timeline. */
class TimelineModel(app: Application) : AndroidViewModel(app) {
    private val repository = app.graph.repository

    var time by mutableDoubleStateOf(nowSeconds() - 60)
        private set
    var playing by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var scrubbing by mutableStateOf(false)

    /** Selected cameras. Empty means all of them. */
    var cameras by mutableStateOf(emptySet<String>())
        private set

    /** The selection in the form Frigate's API expects. */
    val cameraKey get() = if (cameras.isEmpty()) "all" else cameras.sorted().joinToString(",")

    fun showAll() {
        cameras = emptySet()
    }

    fun showOnly(id: String) {
        cameras = setOf(id)
    }

    /** Adds or removes a camera. Selecting every camera, or none, is the same as "all cameras". */
    fun toggle(id: String, available: Collection<String>) {
        val next = if (id in cameras) cameras - id else cameras + id
        cameras = if (next.containsAll(available)) emptySet() else next
    }

    /** Visible time per scrubber height, in seconds. */
    var span by mutableDoubleStateOf(3600.0)

    /** Selected export range, or null when not exporting. */
    var selection by mutableStateOf<ClosedFloatingPointRange<Double>?>(null)

    fun seek(to: Double) {
        time = to.coerceIn(0.0, nowSeconds())
    }

    fun open(cameraId: String, at: Double) {
        showOnly(cameraId)
        selection = null
        seek(at)
        playing = true
    }

    fun select(range: ClosedFloatingPointRange<Double>) {
        val end = range.endInclusive.coerceAtMost(nowSeconds())
        selection = range.start.coerceAtMost(end - 1)..end
    }

    /** Drives the tiles until cancelled. */
    suspend fun run(tiles: () -> List<TilePlayback>) {
        var last = SystemClock.elapsedRealtime()
        var waitingSince = 0L
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val active = tiles()
            if (playing && !scrubbing) {
                val waiting = active.any { it.busy }
                if (!waiting) waitingSince = 0 else if (waitingSince == 0L) waitingSince = now
                // One stuck camera must not hold up the others for ever.
                if (!waiting || now - waitingSince > MAX_WAIT_MS) {
                    advance((now - last) / 1000.0 * speed, active)
                }
            }
            last = now
            val transport = Transport(
                time, playing, speed, scrubbing, active.count { it.hasRecording }.coerceAtLeast(1),
                shown = active.size,
                audio = active.size == 1 && speed <= 2f,
            )
            active.forEach { it.sync(transport) }
            delay(if (scrubbing) 16 else 50)
        }
    }

    private fun advance(seconds: Double, tiles: List<TilePlayback>) {
        val liveEdge = nowSeconds() - LIVE_EDGE
        if (time >= liveEdge) {
            playing = false
            return
        }
        val inGap = tiles.isNotEmpty() && tiles.none { it.hasRecording }
        time = if (inGap) minOf(nextRecording(tiles), liveEdge) else time + seconds
    }

    /** Start of the next footage from any visible camera, at most one step ahead if it is not known yet. */
    private fun nextRecording(tiles: List<TilePlayback>): Double {
        val hour = Repository.hourOf(time)
        val known = tiles.mapNotNull { tile ->
            repository.segments.peek(HourKey(tile.camera, hour))?.nextStart(time)
        }.minOrNull()
        if (known != null) return known
        val nextHour = (hour + 1) * Repository.HOUR.toDouble()
        val key = BlockKey(cameraKey, Repository.blockOf(time))
        val gapEnd = repository.timeline.request(key)?.gaps?.firstOrNull { time >= it.start && time < it.end }?.end
        return maxOf(nextHour, gapEnd ?: 0.0)
    }

    private companion object {
        /** The newest seconds are not written to disk yet. */
        const val LIVE_EDGE = 15.0
        const val MAX_WAIT_MS = 8_000L
    }
}
