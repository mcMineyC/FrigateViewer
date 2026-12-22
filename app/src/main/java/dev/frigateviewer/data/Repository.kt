package dev.frigateviewer.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import java.util.Locale
import kotlin.math.floor

data class ServerInfo(val profile: Profile, val config: FrigateConfig, val cameras: List<Camera>) {
    val isAdmin get() = profile.role == "admin"
    fun title(camera: String) = cameras.find { it.id == camera }?.title ?: camera
}

data class HourKey(val camera: String, val hour: Long)

/** [cameras] is "all" or a single camera id. */
data class BlockKey(val cameras: String, val block: Long)

class TimelineBlock(val motion: List<MotionBucket>, val gaps: List<TimeRange>, val reviews: List<Review>)

/** Low-quality footage for one hour: finished clips, plus still frames for the part not yet finished. */
class PreviewSet(val clips: List<PreviewClip>, frames: List<String>) {
    private val frames = frames.mapNotNull { name ->
        name.substringAfterLast('-').removeSuffix(".webp").toDoubleOrNull()?.let { it to name }
    }.sortedBy { it.first }

    fun clipAt(time: Double) = clips.firstOrNull { time >= it.start && time < it.end }

    fun frameAt(time: Double): String? {
        val i = frames.binarySearchBy(time) { it.first }
        return frames.getOrNull(if (i >= 0) i else (-i - 2).coerceAtLeast(0))?.second
    }
}

data class StatsSample(val time: Long, val cpu: Float?, val memory: Float?, val gpu: Float?)

class Repository(private val api: FrigateApi, scope: CoroutineScope) {
    private val _info = MutableStateFlow<ServerInfo?>(null)
    val info: StateFlow<ServerInfo?> = _info

    private val _stats = MutableStateFlow<JsonObject?>(null)
    val stats: StateFlow<JsonObject?> = _stats

    private val _history = MutableStateFlow<List<StatsSample>>(emptyList())
    val history: StateFlow<List<StatsSample>> = _history

    val segments = AsyncCache<HourKey, SegmentIndex>(scope, lifetimeMs = { hourLifetime(it.hour) }) { key ->
        val start = key.hour * HOUR
        val list = api.segments(key.camera, start.toDouble(), start + HOUR.toDouble())
        // A segment that spans two hours belongs to the hour it starts in.
        SegmentIndex(key.camera, list.filter { it.start >= start && it.start < start + HOUR })
    }

    val previews = AsyncCache<HourKey, PreviewSet>(scope, lifetimeMs = { hourLifetime(it.hour) }) { key ->
        val start = key.hour * HOUR.toDouble()
        val end = start + HOUR
        val clips = api.previews(key.camera, start, end)
        val covered = clips.maxOfOrNull { it.end } ?: 0.0
        val frames = if (covered < minOf(end, nowSeconds()) - 60) api.previewFrames(key.camera, start, end) else emptyList()
        PreviewSet(clips, frames)
    }

    val timeline = AsyncCache<BlockKey, TimelineBlock>(
        scope,
        lifetimeMs = { if ((it.block + 1) * BLOCK > nowSeconds()) 30_000 else AsyncCache.FOREVER },
    ) { key ->
        val start = key.block * BLOCK.toDouble()
        val end = minOf(start + BLOCK, nowSeconds())
        if (end <= start) return@AsyncCache TimelineBlock(emptyList(), emptyList(), emptyList())
        coroutineScope {
            val motion = async { api.motion(start, end, key.cameras) }
            val gaps = async { api.gaps(start, end, key.cameras) }
            val reviews = async { api.reviews(after = start, before = end, cameras = key.cameras) }
            TimelineBlock(motion.await(), gaps.await(), reviews.await())
        }
    }

    suspend fun refreshInfo() = coroutineScope {
        val profile = async { api.profile() }
        val config = async { api.config() }
        val allowed = profile.await().allowedCameras.toSet()
        val cfg = config.await()
        val cameras = cfg.cameras.entries
            .filter { (id, c) -> c.enabled && (allowed.isEmpty() || id in allowed) }
            .sortedWith(compareBy({ it.value.ui.order }, { it.key }))
            .map { Streams.camera(it.key, cfg) }
        _info.value = ServerInfo(profile.await(), cfg, cameras)
    }

    /** Polls until cancelled. */
    suspend fun pollStats() {
        while (true) {
            runCatching { api.stats() }.onSuccess { s ->
                _stats.value = s
                val system = s.obj("cpu_usages").obj("frigate.full_system")
                val gpu = s.obj("gpu_usages")?.values?.firstNotNullOfOrNull { (it as? JsonObject).number("gpu") }
                _history.update {
                    (it + StatsSample(System.currentTimeMillis(), system.number("cpu"), system.number("mem"), gpu)).takeLast(120)
                }
            }
            delay(10_000)
        }
    }

    /** Resolves the physical address of a camera, falling back to what go2rtc is connected to. */
    suspend fun cameraHost(camera: Camera): String? {
        val config = _info.value?.config ?: return null
        Streams.cameraHost(camera.id, config)?.let { return it }
        return coroutineScope {
            listOfNotNull(camera.highStream, camera.lowStream).distinct()
                .map { async { runCatching { api.go2rtcStream(it) }.getOrNull() } }.awaitAll()
                .firstNotNullOfOrNull { s -> s?.producers?.firstNotNullOfOrNull { Streams.host(it.url) } }
        }
    }

    fun clear() {
        _info.value = null
        _stats.value = null
        _history.value = emptyList()
        segments.clear()
        previews.clear()
        timeline.clear()
    }

    companion object {
        const val HOUR = 3600L
        const val BLOCK = 6 * HOUR

        fun hourOf(time: Double) = floor(time / HOUR).toLong()
        fun blockOf(time: Double) = floor(time / BLOCK).toLong()

        /** The current hour keeps growing, and its preview clip appears shortly after the hour ends. */
        private fun hourLifetime(hour: Long) =
            if ((hour + 1) * HOUR + 120 > nowSeconds()) 15_000L else AsyncCache.FOREVER
    }
}

fun nowSeconds() = System.currentTimeMillis() / 1000.0

fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = seconds % 3600 / 60
    val s = seconds % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}
