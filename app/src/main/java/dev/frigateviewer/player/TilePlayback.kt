package dev.frigateviewer.player

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import dev.frigateviewer.Graph
import dev.frigateviewer.data.HourKey
import dev.frigateviewer.data.Repository
import dev.frigateviewer.data.SegmentIndex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlin.math.abs

/** Playback request shared by all tiles. */
data class Transport(
    val time: Double,
    val playing: Boolean,
    val speed: Float,
    val scrubbing: Boolean,
    /** Tiles that have footage at this moment. */
    val tiles: Int,
    val shown: Int,
    val audio: Boolean,
)

/**
 * One camera on the timeline. Shows full recordings, or Frigate's small preview footage while
 * scrubbing and at speeds the hardware decoder cannot manage.
 */
@OptIn(UnstableApi::class)
class TilePlayback(context: Context, val camera: String, private val graph: Graph, private val scope: CoroutineScope) {

    /** Keeps one ExoPlayer at the position the shared clock asks for. */
    inner class Track(live: Boolean = false) {
        val player: ExoPlayer = Players.create(app, live, audio = false)
        val observer = DecoderObserver()
        var source: String? = null
            private set

        /** False from a seek until the frame at the new position is on screen. */
        var fresh by mutableStateOf(false)
            private set
        var failed by mutableStateOf(false)
            private set
        private var seekStarted = 0L

        init {
            player.addAnalyticsListener(observer)
            player.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    fresh = true
                    seekStarted = 0
                }

                override fun onPlayerError(error: PlaybackException) {
                    failed = true
                    fresh = false
                    source = null
                }
            })
        }

        fun open(key: String, positionMs: Long, load: (ExoPlayer) -> Unit) {
            if (source == key) return
            // After an error, wait a little before trying the same thing again.
            if (failed && SystemClock.elapsedRealtime() - lastOpen < 5_000) return
            lastOpen = SystemClock.elapsedRealtime()
            source = key
            failed = false
            fresh = false
            seekStarted = lastOpen
            load(player)
            player.seekTo(positionMs)
            player.prepare()
        }

        private var lastOpen = 0L

        fun follow(positionMs: Long, playing: Boolean, speed: Float, scrubbing: Boolean) {
            if (player.isScrubbingModeEnabled != scrubbing) player.setScrubbingModeEnabled(scrubbing)
            val drift = player.currentPosition - positionMs
            val waiting = seekStarted != 0L && SystemClock.elapsedRealtime() - seekStarted < SEEK_PATIENCE_MS
            val allowed = when {
                scrubbing -> 40L
                playing -> maxOf(1_500L, (1_000 * speed).toLong())
                else -> 100L
            }
            when {
                // Only one seek at a time. The next tick uses the newest position, so stale ones are dropped.
                waiting -> Unit
                abs(drift) > allowed -> {
                    seekStarted = SystemClock.elapsedRealtime()
                    if (!scrubbing) fresh = false
                    player.seekTo(positionMs)
                }
            }
            val trim = if (playing && abs(drift) > 300 && abs(drift) <= allowed) (if (drift > 0) 0.92f else 1.08f) else 1f
            val target = if (scrubbing) 1f else speed * trim
            if (player.playbackParameters.speed != target) player.setPlaybackSpeed(target)
            if (player.playWhenReady != (playing && !scrubbing)) player.playWhenReady = playing && !scrubbing
        }

        val loading get() = source != null && (player.playbackState == Player.STATE_BUFFERING || !fresh)

        fun pause() {
            if (player.playWhenReady) player.playWhenReady = false
        }

        fun close() {
            player.stop()
            player.clearMediaItems()
            source = null
            fresh = false
        }

        fun release() {
            player.removeAnalyticsListener(observer)
            player.release()
        }
    }

    private val app = context.applicationContext
    private val network = OkHttpDataSource.Factory(graph.client)
    private val cached: DataSource.Factory = CacheDataSource.Factory()
        .setCache(graph.previewCache).setUpstreamDataSourceFactory(network)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    private val hls = HlsMediaSource.Factory(network)
    private val progressive = ProgressiveMediaSource.Factory(cached)

    val recording = Track()
    val preview = Track()

    /** Preview footage is on top of the recording. */
    var showPreview by mutableStateOf(true)
        private set

    /** Still image for the current hour, which has no finished preview clip yet. */
    var stillUrl by mutableStateOf<String?>(null)
        private set
    var hasRecording by mutableStateOf(true)
        private set

    /** Preview footage is used because full quality is too demanding for this phone right now. */
    var reducedQuality by mutableStateOf(false)
        private set

    /** Nothing is on screen for this moment yet. */
    var blank by mutableStateOf(true)
        private set

    /** The shared clock waits while this is true. */
    var busy = false
        private set

    /** The playlist that is open. The current hour's index keeps growing, but reloading for that is not needed. */
    private var opened: Pair<Long, SegmentIndex>? = null

    private val prefetching = HashMap<String, Job>()

    fun sync(t: Transport) {
        update(t)
        blank = showPreview && !preview.fresh && stillUrl == null
    }

    private fun update(t: Transport) {
        val hour = Repository.hourOf(t.time)
        val latest = graph.repository.segments.request(HourKey(camera, hour))
        val index = opened?.takeIf { it.first == hour && it.second.positionAt(t.time) != null }?.second ?: latest
        val position = index?.positionAt(t.time)
        hasRecording = index == null || position != null

        (recording.player.videoFormat ?: recording.observer.format)?.let { formats[camera] = it }
        val demanding = !Players.canDecode(formats[camera], if (t.playing) t.speed else 1f, t.tiles, t.shown)
        reducedQuality = demanding && !t.scrubbing
        val usePreview = t.scrubbing || reducedQuality

        if (usePreview) {
            recording.pause()
            val shown = syncPreview(t, hour)
            busy = !t.scrubbing && hasRecording && !shown
            showPreview = true
            return
        }

        preview.pause()
        when {
            index == null -> {
                recording.pause()
                busy = true
            }

            position == null -> {
                recording.pause()
                busy = false
                // Paused in a gap: the preview may still know what the camera saw.
                if (!t.playing) syncPreview(t, hour)
                showPreview = true
            }

            else -> {
                val path = index.path!!
                opened = hour to index
                recording.player.let { if (t.audio == it.audioOff) it.setAudioEnabled(t.audio) }
                recording.open(path, position) {
                    it.setMediaSource(hls.createMediaSource(MediaItem.fromUri(graph.api.url(path).toString())))
                }
                recording.follow(position, t.playing, t.speed, scrubbing = false)
                busy = recording.loading && !recording.failed
                // The last preview picture stays until the sharp one is ready, so there is no black flash.
                showPreview = !recording.fresh
            }
        }
    }

    /** Returns whether there is something to show. */
    private fun syncPreview(t: Transport, hour: Long): Boolean {
        val set = graph.repository.previews.request(HourKey(camera, hour)) ?: return false
        val clip = set.clipAt(t.time)
        if (clip != null) {
            stillUrl = null
            val position = ((t.time - clip.start) * 1000).toLong()
            val url = graph.api.mediaUrl(clip.src)
            preview.open(url, position) { it.setMediaSource(progressive.createMediaSource(MediaItem.fromUri(url))) }
            preview.follow(position, t.playing, t.speed, t.scrubbing)
            prefetch(url)
            if (t.scrubbing) prefetchNeighbours(hour)
            return preview.fresh || preview.failed
        }
        preview.pause()
        val frame = set.frameAt(t.time) ?: return true
        stillUrl = graph.api.url("api/preview/$frame/thumbnail.webp").toString()
        return true
    }

    private fun prefetchNeighbours(hour: Long) {
        for (other in listOf(hour - 1, hour + 1)) {
            graph.repository.previews.request(HourKey(camera, other))?.clips?.lastOrNull()
                ?.let { prefetch(graph.api.mediaUrl(it.src)) }
        }
    }

    /** Downloads the whole clip, normally a few megabytes, so later seeks need no network. */
    private fun prefetch(url: String) {
        if (url in prefetching) return
        prefetching[url] = scope.launch(Dispatchers.IO) {
            runCatching {
                runInterruptible {
                    CacheWriter(cached.createDataSource() as CacheDataSource, DataSpec(android.net.Uri.parse(url)), null, null).cache()
                }
            }
        }
    }

    fun release() {
        prefetching.values.forEach { it.cancel() }
        recording.release()
        preview.release()
    }

    private val ExoPlayer.audioOff
        get() = androidx.media3.common.C.TRACK_TYPE_AUDIO in trackSelectionParameters.disabledTrackTypes

    private companion object {
        /** Remembered between tiles, so a format the hardware cannot handle is only tried once. */
        val formats = HashMap<String, androidx.media3.common.Format>()
        const val SEEK_PATIENCE_MS = 1_200L
    }
}
