package com.sandrox.trattile

import android.graphics.Matrix
import android.view.InputDevice
import android.view.MotionEvent
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.ImmutableStrokeInputBatch
import androidx.ink.strokes.InProgressStroke
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.StrokeInput
import kotlin.math.PI

// Some drivers use a combined touch/stylus device range but individual event sources.
// Only widen the match for a range explicitly advertising a pen, never a finger-only axis.
internal fun penAxisSource(event: Int, range: Int): Boolean {
    if (event == range) return true
    val pen = InputDevice.SOURCE_STYLUS
    val touch = InputDevice.SOURCE_TOUCHSCREEN
    val combined = pen or touch
    return (range == combined && (event == pen || event == touch)) || (range == pen && event == combined)
}

/** One captured pointer and transform. Feed batched historical samples before the current sample. */
internal class InkContact(
    start: MotionEvent, val tool: InkTool, inverse: Matrix, val guided: GuideContact?,
    reports: (Int) -> Boolean = { axis ->
        start.device?.motionRanges?.any { it.axis == axis && penAxisSource(start.source, it.source) } == true
    }
) {
    val pointer = start.getPointerId(start.actionIndex)
    val stroke = InProgressStroke().apply { start(tool.brush()) }
    val partial = if (tool is InkTool.Eraser && tool.mode == EraserMode.PARTIAL) android.graphics.Path() else null
    val endX get() = lastX
    val endY get() = lastY
    private val fromView = Matrix(inverse)
    private val began = start.eventTime
    private val point = FloatArray(2)
    private val batch = MutableStrokeInputBatch()
    val type = when (start.getToolType(start.actionIndex)) {
        MotionEvent.TOOL_TYPE_MOUSE -> InputToolType.MOUSE
        MotionEvent.TOOL_TYPE_STYLUS, MotionEvent.TOOL_TYPE_ERASER -> InputToolType.STYLUS
        else -> InputToolType.TOUCH
    }
    val stylus = type == InputToolType.STYLUS
    private val raw = StrokeInput()
    // The eraser has fixed diameter and guides use constructed geometry.
    private val pen = (tool as? InkTool.Pen)?.takeIf { stylus && guided == null }
    val pressure = pen != null && reports(MotionEvent.AXIS_PRESSURE)
    private val tilt = pen != null && reports(MotionEvent.AXIS_TILT)
    private val orientation = pen != null && reports(MotionEvent.AXIS_ORIENTATION)
    val pressureTip = if (pressure && pen?.kind == InkBrush.PEN) PressureTip.RESPONSIVE else null
    val tip = if (tool is InkTool.Pen && (tool.kind.shaped || pressureTip != null)) {
        TipPath(tool.kind, tool.width, pressureTip)
    } else null
    private var lastEventTime = -1L
    private var lastTime = -1L
    private var lastX = Float.NaN
    private var lastY = Float.NaN

    fun append(event: MotionEvent, index: Int, finish: Boolean): Boolean {
        batch.clear()
        try {
            for (i in 0..event.historySize) {
                val current = i == event.historySize
                val eventTime = (if (current) event.eventTime else event.getHistoricalEventTime(i)) - began
                if (eventTime < 0 || eventTime < lastEventTime) continue
                fun axis(id: Int) = if (current) event.getAxisValue(id, index)
                    else event.getHistoricalAxisValue(id, index, i)
                point[0] = axis(MotionEvent.AXIS_X)
                point[1] = axis(MotionEvent.AXIS_Y)
                fromView.mapPoints(point)
                val x = point[0]
                val y = point[1]
                if (x !in -65536f..65536f || y !in -65536f..65536f || eventTime > 86400000L) return false
                if (eventTime == lastEventTime && x == lastX && y == lastY) continue
                // Ink can collapse different locations sampled in one millisecond into a dot.
                // Give the model a monotonic clock while checking order against the device clock.
                val time = maxOf(eventTime, lastTime + 1)
                if (time > 86400000L) return false
                partial?.let {
                    if (lastTime < 0) it.moveTo(x, y) else it.lineTo(x, y)
                }
                if (guided != null) guided.sample(x, y) else batch.add(
                    type, x, y, time,
                    pressure = if (pressure) axis(MotionEvent.AXIS_PRESSURE).coerceIn(0f, 1f) else StrokeInput.NO_PRESSURE,
                    tiltRadians = if (tilt) axis(MotionEvent.AXIS_TILT).coerceIn(0f, (PI / 2).toFloat()) else StrokeInput.NO_TILT,
                    orientationRadians = if (orientation) {
                        ((axis(MotionEvent.AXIS_ORIENTATION) + PI / 2).mod(2 * PI)).toFloat()
                    } else StrokeInput.NO_ORIENTATION
                )
                if (guided == null) tip?.let {
                    batch.populate(batch.size - 1, raw)
                    it.add(x, y, raw.pressure, raw.tiltRadians, raw.orientationRadians)
                }
                lastX = x
                lastY = y
                lastEventTime = eventTime
                lastTime = time
            }
            if (lastTime < 0) return false
            if (guided != null) return true
            if (!batch.isEmpty()) stroke.enqueueInputs(batch, ImmutableStrokeInputBatch.EMPTY)
            if (finish) stroke.finishInput()
            stroke.updateShape()
            return true
        } catch (_: IllegalArgumentException) {
            return false
        }
    }
}
