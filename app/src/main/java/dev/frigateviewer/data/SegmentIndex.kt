package dev.frigateviewer.data

/**
 * Maps wall-clock time to a position in Frigate's HLS playlist. The playlist joins recordings end to
 * end, so time without recordings does not exist in it.
 */
class SegmentIndex(val camera: String, segments: List<Segment>) {
    // Frigate leaves segments shorter than 100 ms out of the playlist.
    val segments = segments.filter { it.duration >= 0.1 }.sortedBy { it.start }
    private val offsets = this.segments.runningFold(0.0) { sum, s -> sum + s.duration }

    val isEmpty get() = segments.isEmpty()

    /** Inset so that Frigate's inclusive query does not also return the neighbouring segments. */
    val path: String?
        get() = if (isEmpty) null
        else "vod/$camera/start/${segments.first().start + INSET}/end/${segments.last().end - INSET}/master.m3u8"

    /** The very last frames cannot be reached by seeking, so positions stop just before the end. */
    private val lastPosition = ((offsets.last() - END_MARGIN) * 1000).toLong().coerceAtLeast(0)

    /** Position in milliseconds, or null when nothing was recorded at [time]. */
    fun positionAt(time: Double): Long? {
        val i = indexAtOrBefore(time)
        if (i < 0) return null
        val s = segments[i]
        // Adjacent segments are often a few milliseconds apart. That is not a gap.
        if (time > s.end + TOLERANCE) return null
        return ((offsets[i] + (time - s.start).coerceIn(0.0, s.duration)) * 1000).toLong().coerceAtMost(lastPosition)
    }

    fun nextStart(time: Double): Double? = segments.firstOrNull { it.start > time }?.start

    private fun indexAtOrBefore(time: Double): Int {
        val i = segments.binarySearchBy(time) { it.start }
        return if (i >= 0) i else -i - 2
    }

    companion object {
        const val INSET = 0.01
        const val TOLERANCE = 0.5
        const val END_MARGIN = 0.3
    }
}
