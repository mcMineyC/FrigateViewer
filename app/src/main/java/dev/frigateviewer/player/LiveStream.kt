package dev.frigateviewer.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import dev.frigateviewer.data.FrigateApi
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient

/** Plays one go2rtc stream with low latency and reconnects when it breaks. */
@OptIn(UnstableApi::class)
class LiveStream(context: Context, private val api: FrigateApi, sockets: OkHttpClient, audio: Boolean) {
    val player = Players.create(context, live = true, audio = audio)
    val observer = DecoderObserver()

    /** True while real video is on screen. */
    var playing by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private var failed = false

    // Each connection starts a new MP4, so ExoPlayer must not resume an old one on its own.
    private val sources = ProgressiveMediaSource.Factory(
        Go2RtcDataSource.Factory(sockets),
        ExtractorsFactory { arrayOf(FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED)) },
    ).setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy(0) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo) = androidx.media3.common.C.TIME_UNSET
    })

    init {
        player.addAnalyticsListener(observer)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                playing = true
                error = null
            }

            override fun onPlayerError(e: PlaybackException) {
                failed = true
                playing = false
                error = e.cause?.message ?: e.errorCodeName
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) failed = true
            }
        })
    }

    /** Runs until cancelled. */
    suspend fun run(stream: String) {
        val url = api.url("live/mse/api/ws", "src" to stream).toString()
        var attempt = 0
        while (true) {
            failed = false
            player.setMediaSource(sources.createMediaSource(MediaItem.fromUri(url)))
            player.prepare()
            player.play()
            var healthyMs = 0L
            while (!failed) {
                delay(TICK_MS)
                if (player.isPlaying) healthyMs += TICK_MS
                if (healthyMs > 10_000) attempt = 0
                catchUp()
            }
            playing = false
            player.stop()
            delay(minOf(1000L shl attempt.coerceAtMost(4), 15_000L))
            attempt++
        }
    }

    /** Live video cannot seek, so delay picked up along the way is removed by playing slightly faster. */
    private fun catchUp() {
        val behind = player.totalBufferedDuration
        val current = player.playbackParameters.speed
        val speed = when {
            behind > 4_000 -> 2f
            behind > 1_500 -> 1.15f
            behind < 700 -> 1f
            else -> current
        }
        if (speed != current) player.setPlaybackSpeed(speed)
    }

    fun release() {
        player.removeAnalyticsListener(observer)
        player.release()
    }

    private companion object {
        const val TICK_MS = 500L
    }
}
