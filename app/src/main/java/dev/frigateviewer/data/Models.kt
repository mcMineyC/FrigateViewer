package dev.frigateviewer.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class Profile(
    val username: String = "",
    val role: String = "viewer",
    @SerialName("allowed_cameras") val allowedCameras: List<String> = emptyList(),
)

@Serializable
data class FrigateConfig(
    val cameras: Map<String, CameraConfig> = emptyMap(),
    val go2rtc: Go2RtcConfig = Go2RtcConfig(),
)

@Serializable
data class Go2RtcConfig(val streams: Map<String, JsonElement?> = emptyMap()) {
    /** A stream's sources may be a single string or a list of strings. */
    fun sources(name: String): List<String> = when (val value = streams[name]) {
        is JsonPrimitive -> listOfNotNull(value.contentOrNull)
        is JsonArray -> value.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> emptyList()
    }
}

@Serializable
data class CameraConfig(
    val name: String = "",
    @SerialName("friendly_name") val friendlyName: String? = null,
    val enabled: Boolean = true,
    val detect: DetectConfig = DetectConfig(),
    val record: Toggle = Toggle(),
    val ffmpeg: FfmpegConfig = FfmpegConfig(),
    val live: LiveConfig = LiveConfig(),
    val onvif: OnvifConfig = OnvifConfig(),
    val ui: CameraUi = CameraUi(),
)

@Serializable
data class Toggle(val enabled: Boolean = false)

@Serializable
data class DetectConfig(val enabled: Boolean = false, val width: Int? = null, val height: Int? = null, val fps: Int = 5)

@Serializable
data class FfmpegConfig(val inputs: List<FfmpegInput> = emptyList())

@Serializable
data class FfmpegInput(val path: String = "", val roles: List<String> = emptyList())

@Serializable
data class LiveConfig(val streams: Map<String, String> = emptyMap())

@Serializable
data class OnvifConfig(val host: String = "")

@Serializable
data class CameraUi(val order: Int = 0, val dashboard: Boolean = true)

data class Camera(val id: String, val config: CameraConfig, val lowStream: String?, val highStream: String?) {
    val title = config.friendlyName ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() }
    val aspect: Float = run {
        val w = config.detect.width ?: 0
        val h = config.detect.height ?: 0
        if (w > 0 && h > 0) w.toFloat() / h else 16f / 9
    }
}

@Serializable
data class Review(
    val id: String,
    val camera: String,
    @SerialName("start_time") val start: Double,
    @SerialName("end_time") val end: Double? = null,
    val severity: String = "detection",
    @SerialName("thumb_path") val thumbPath: String = "",
    @SerialName("has_been_reviewed") val reviewed: Boolean = false,
    val data: ReviewData = ReviewData(),
) {
    val isAlert get() = severity == "alert"
}

/** How far from an event the playhead may be for it to still count as the current one, in seconds. */
private const val NEARBY = 120.0

/**
 * The event at the playhead, or the closest one within two minutes. A [clicked] event wins over others
 * that overlap it, from the moment playback jumps to it until it ends.
 */
fun currentEvent(events: List<Review>, time: Double, clicked: String? = null): Review? {
    fun distance(e: Review) = when {
        time < e.start -> e.start - time
        else -> (time - (e.end ?: time)).coerceAtLeast(0.0)
    }
    events.find { it.id == clicked }?.let { if (time >= it.start - 5 && distance(it) <= 5) return it }
    return events.filter { distance(it) <= NEARBY }.minWithOrNull(compareBy({ distance(it) }, { -it.start }))
}

@Serializable
data class ReviewData(
    val objects: List<String> = emptyList(),
    val zones: List<String> = emptyList(),
    val audio: List<String> = emptyList(),
    @SerialName("sub_labels") val subLabels: List<String> = emptyList(),
)

@Serializable
data class MotionBucket(@SerialName("start_time") val start: Double, val motion: Float = 0f, val camera: String = "")

@Serializable
data class TimeRange(@SerialName("start_time") val start: Double, @SerialName("end_time") val end: Double)

@Serializable
data class Segment(
    @SerialName("start_time") val start: Double,
    @SerialName("end_time") val end: Double,
    val duration: Double,
)

@Serializable
data class PreviewClip(val camera: String, val src: String, val start: Double, val end: Double)

@Serializable
data class Export(
    val id: String,
    val camera: String = "",
    val name: String = "",
    val date: Double = 0.0,
    @SerialName("video_path") val videoPath: String = "",
    @SerialName("thumb_path") val thumbPath: String = "",
    @SerialName("in_progress") val inProgress: Boolean = false,
)

@Serializable
data class ExportStarted(val success: Boolean = false, val message: String = "")

@Serializable
data class Go2RtcStream(val producers: List<Go2RtcProducer>? = null)

@Serializable
data class Go2RtcProducer(val url: String = "")
