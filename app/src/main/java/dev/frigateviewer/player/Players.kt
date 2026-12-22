package dev.frigateviewer.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil

/** What is decoding a video right now, for the extended camera info and the software badge. */
data class DecoderInfo(val name: String, val hardware: Boolean)

@OptIn(UnstableApi::class)
object Players {
    /** Hardware decoders first. Software decoders are only reached when hardware is missing or fails. */
    private val hardwareFirst = MediaCodecSelector { mime, secure, tunneling ->
        MediaCodecUtil.getDecoderInfos(mime, secure, tunneling).sortedByDescending { it.hardwareAccelerated }
    }

    fun create(context: Context, live: Boolean, audio: Boolean): ExoPlayer {
        val renderers = DefaultRenderersFactory(context)
            .setMediaCodecSelector(hardwareFirst)
            .setEnableDecoderFallback(true)
        val load = DefaultLoadControl.Builder().apply {
            if (live) setBufferDurationsMs(10_000, 30_000, 150, 300)
            else setBufferDurationsMs(10_000, 20_000, 250, 500)
        }.build()
        return ExoPlayer.Builder(context, renderers).setLoadControl(load).build().apply {
            setAudioEnabled(audio)
        }
    }

    private fun hardwareFor(format: Format) =
        runCatching { MediaCodecUtil.getDecoderInfos(format.sampleMimeType!!, false, false) }
            .getOrDefault(emptyList()).filter { it.hardwareAccelerated }

    private val Format?.known get() = this != null && width > 0 && height > 0 && sampleMimeType != null

    /** Whether any hardware decoder accepts pictures of this size. True while the format is unknown. */
    fun hardwareFits(format: Format?): Boolean =
        !format.known || hardwareFor(format!!).any { it.isVideoSizeAndRateSupported(format.width, format.height, -1.0) }

    /**
     * Whether full quality is worth trying at [speed]. [streams] players decode at once, out of [shown] on screen.
     * One software decoder at normal speed is acceptable, several at once are not.
     */
    fun canDecode(format: Format?, speed: Float, streams: Int, shown: Int): Boolean {
        if (!format.known) return speed <= 4f
        if (!hardwareFits(format)) return speed <= 1f && shown == 1
        if (speed <= 1f) return true
        val rate = (if (format!!.frameRate > 0) format.frameRate else 30f) * speed * streams
        return hardwareFor(format).any { it.isVideoSizeAndRateSupported(format.width, format.height, rate.toDouble()) }
    }
}

@OptIn(UnstableApi::class)
fun ExoPlayer.setAudioEnabled(enabled: Boolean) {
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !enabled).build()
}

/** Exposes the active video decoder of a player as Compose state. */
@OptIn(UnstableApi::class)
class DecoderObserver : AnalyticsListener {
    var decoder by mutableStateOf<DecoderInfo?>(null)
        private set
    var format by mutableStateOf<Format?>(null)
        private set
    private val main = Handler(Looper.getMainLooper())

    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime, decoderName: String,
        initializedTimestampMs: Long, initializationDurationMs: Long,
    ) {
        main.post { decoder = DecoderInfo(decoderName, isHardware(decoderName)) }
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime, format: Format,
        decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
    ) {
        this.format = format
    }

    private fun isHardware(name: String) = codecs[name] ?: false

    private companion object {
        val codecs: Map<String, Boolean> by lazy {
            android.media.MediaCodecList(android.media.MediaCodecList.ALL_CODECS).codecInfos
                .filter { !it.isEncoder }.associate { it.name to it.isHardwareAccelerated }
        }
    }
}
