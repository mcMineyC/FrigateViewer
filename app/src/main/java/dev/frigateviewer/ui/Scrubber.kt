package dev.frigateviewer.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import dev.frigateviewer.data.BlockKey
import dev.frigateviewer.data.Repository
import dev.frigateviewer.data.TimelineBlock
import dev.frigateviewer.data.nowSeconds
import dev.frigateviewer.graph
import dev.frigateviewer.player.TimelineModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor

private const val MIN_SPAN = 300.0
private const val MAX_SPAN = 86_400.0
private val steps = listOf(30, 60, 300, 600, 900, 1800, 3600, 7200, 10800, 21600)

/**
 * Vertical time bar. The playhead stays in the middle and time moves under it, newest at the top.
 * Drag to scrub, pinch to change the visible range, tap to jump, drag a handle to change the selection.
 */
@Composable
fun Scrubber(model: TimelineModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val repository = context.graph.repository
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    val colors = MaterialTheme.colorScheme
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant)
    val key = model.cameraKey
    val currentKey by rememberUpdatedState(key)
    val fling = remember { arrayOfNulls<Job>(1) }

    LaunchedEffect(Unit) {
        while (true) {
            val half = model.span / 2
            val first = Repository.blockOf(model.time - half)
            val last = Repository.blockOf(minOf(model.time + half, nowSeconds()))
            for (block in first..last) repository.timeline.request(BlockKey(currentKey, block))
            delay(250)
        }
    }
    // One light tick per labelled line while dragging.
    LaunchedEffect(Unit) {
        snapshotFlow { floor(model.time / stepFor(model.span)).toLong() }.distinctUntilChanged().drop(1).collect {
            if (model.scrubbing) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
        }
    }

    Canvas(
        modifier.clipToBounds()
            .semantics {
                contentDescription = "Timeline"
                stateDescription = "${formatDay(model.time)} ${formatTime(context, model.time, true)}"
                customActions = listOf(
                    CustomAccessibilityAction("Back 10 seconds") { model.seek(model.time - 10); true },
                    CustomAccessibilityAction("Forward 10 seconds") { model.seek(model.time + 10); true },
                    CustomAccessibilityAction("Back 10 minutes") { model.seek(model.time - 600); true },
                    CustomAccessibilityAction("Forward 10 minutes") { model.seek(model.time + 600); true },
                )
            }
            .pointerInput(Unit) {
                val decay = splineBasedDecay<Float>(this)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val perPx = { model.span / size.height }
                    val center = size.height / 2f
                    val timeAt = { y: Float -> model.time + (center - y) * perPx() }
                    fling[0]?.cancel()
                    model.scrubbing = false

                    val reach = 28.dp.toPx()
                    val grabbed = model.selection?.let { range ->
                        fun distance(t: Double) = abs(center - ((t - model.time) / perPx()).toFloat() - down.position.y)
                        val start = distance(range.start)
                        val end = distance(range.endInclusive)
                        if (minOf(start, end) > reach) null else end <= start
                    }

                    val velocity = VelocityTracker()
                    var moved = false
                    var zoomed = false
                    var travelled = 0f
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) break
                        if (pressed.size > 1) zoomed = true
                        velocity.addPosition(event.changes[0].uptimeMillis, event.changes[0].position)
                        val pan = event.calculatePan().y
                        travelled += pan
                        if (!moved && (abs(travelled) > viewConfiguration.touchSlop || zoomed)) {
                            moved = true
                            if (grabbed == null) model.scrubbing = true
                        }
                        if (moved) {
                            if (grabbed != null && !zoomed) {
                                val range = model.selection
                                if (range != null) {
                                    val t = timeAt(event.changes[0].position.y)
                                    if (grabbed) model.select(range.start..maxOf(t, range.start + 1))
                                    else model.select(minOf(t, range.endInclusive - 1)..range.endInclusive)
                                }
                            } else {
                                val zoom = event.calculateZoom()
                                if (zoom != 1f) {
                                    val anchor = event.calculateCentroid().y
                                    val before = timeAt(anchor)
                                    model.span = (model.span / zoom).coerceIn(MIN_SPAN, MAX_SPAN)
                                    model.seek(model.time + before - timeAt(anchor))
                                }
                                model.seek(model.time + pan * perPx())
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }

                    if (!moved) model.seek(timeAt(down.position.y))
                    else if (grabbed == null) {
                        val speed = velocity.calculateVelocity().y
                        if (zoomed || abs(speed) < 200) model.scrubbing = false
                        else fling[0] = scope.launch {
                            var last = 0f
                            try {
                                AnimationState(0f, speed).animateDecay(decay) {
                                    model.seek(model.time + (value - last) * perPx())
                                    last = value
                                }
                            } finally {
                                model.scrubbing = false
                            }
                        }
                    }
                }
            },
    ) {
        val perPx = model.span / size.height
        val center = size.height / 2
        fun y(t: Double) = center - ((t - model.time) / perPx).toFloat()
        val top = model.time + center * perPx
        val bottom = model.time - center * perPx
        val now = nowSeconds()
        val laneStart = 44.dp.toPx()
        val laneWidth = size.width - laneStart - 8.dp.toPx()

        // The future is left empty.
        val nowY = y(now).coerceAtLeast(0f)
        drawRect(colors.surfaceContainerHigh, Offset(laneStart, nowY), Size(laneWidth, size.height - nowY))

        val blocks = (Repository.blockOf(bottom)..Repository.blockOf(minOf(top, now)))
            .mapNotNull { repository.timeline.peek(BlockKey(key, it)) }
        blocks.forEach { drawBlock(it, ::y, laneStart, laneWidth, perPx, colors.primary, colors.outlineVariant, colors.surface) }
        blocks.forEach { block ->
            block.reviews.forEach { r ->
                val from = y(r.end ?: now)
                val height = (y(r.start) - from).coerceAtLeast(3.dp.toPx())
                if (from < size.height && from + height > 0) drawRoundRect(
                    if (r.isAlert) colors.error else colors.tertiary,
                    Offset(laneStart, from), Size(6.dp.toPx(), height), CornerRadius(3.dp.toPx()),
                )
            }
        }

        val step = stepFor(model.span)
        val zone = TimeZone.getDefault().getOffset((model.time * 1000).toLong()) / 1000
        var tick = floor((bottom + zone) / step).toLong() * step
        while (tick - zone <= top) {
            val t = (tick - zone).toDouble()
            val ty = y(t)
            val text = measurer.measure(formatTime(context, t).removeSuffix(" AM").removeSuffix(" PM"), labelStyle)
            drawText(text, topLeft = Offset(2.dp.toPx(), ty - text.size.height / 2))
            drawLine(colors.outlineVariant, Offset(laneStart, ty), Offset(laneStart + laneWidth, ty), 1.dp.toPx())
            tick += step
        }

        model.selection?.let { range ->
            val from = y(range.endInclusive)
            val to = y(range.start)
            drawRect(colors.primary.copy(alpha = 0.25f), Offset(laneStart, from), Size(laneWidth, to - from))
            for (edge in listOf(from, to)) drawRoundRect(
                colors.primary, Offset(laneStart, edge - 4.dp.toPx()), Size(laneWidth, 8.dp.toPx()), CornerRadius(4.dp.toPx()),
            )
        }

        drawLine(colors.onSurface, Offset(laneStart - 6.dp.toPx(), center), Offset(size.width, center), 3.dp.toPx())
        drawCircle(colors.onSurface, 6.dp.toPx(), Offset(laneStart - 6.dp.toPx(), center))
    }
}

private fun stepFor(span: Double) = steps.firstOrNull { span / it <= 9 } ?: steps.last()

private fun DrawScope.drawBlock(
    block: TimelineBlock, y: (Double) -> Float, left: Float, width: Float, perPx: Double,
    motionColor: Color, hatch: Color, empty: Color,
) {
    val middle = left + 6.dp.toPx() + (width - 6.dp.toPx()) / 2
    val barHeight = (30 / perPx).toFloat()
    // Several buckets can share a pixel when zoomed out. Drawing the strongest one is enough.
    var lastY = Float.NaN
    var strongest = 0f
    fun flush() {
        if (lastY.isNaN() || strongest <= 0f) return
        val w = (width - 14.dp.toPx()) * (0.1f + 0.9f * (strongest / 100f).coerceIn(0f, 1f))
        drawRect(motionColor.copy(alpha = 0.75f), Offset(middle - w / 2, lastY), Size(w, maxOf(barHeight - 1, 1.5f)))
    }
    for (bucket in block.motion) {
        val top = y(bucket.start) - barHeight
        if (top > size.height || top + barHeight < 0) continue
        if (lastY.isNaN() || abs(top - lastY) >= 2f) {
            flush()
            lastY = top
            strongest = 0f
        }
        strongest = maxOf(strongest, bucket.motion)
    }
    flush()

    val spacing = 8.dp.toPx()
    for (gap in block.gaps) {
        val top = y(gap.end).coerceAtLeast(0f)
        val bottom = y(gap.start).coerceAtMost(size.height)
        if (bottom <= top) continue
        drawRect(empty, Offset(left, top), Size(width, bottom - top))
        if (bottom - top < 4) continue
        clipRect(left, top, left + width, bottom) {
            // Anchored to time, so the pattern moves with the bar instead of shimmering.
            val phase = y(gap.start) % spacing
            var line = floor(top / spacing) * spacing + phase - width
            while (line < bottom + width) {
                drawLine(hatch, Offset(left, line + width), Offset(left + width, line), 1.dp.toPx())
                line += spacing
            }
        }
    }
}
