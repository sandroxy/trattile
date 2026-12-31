package com.sandrox.trattile

import android.graphics.Path
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import kotlin.math.cos
import kotlin.math.sin

/** Draft codes are stable. A new response must never reshape a saved stroke. */
internal enum class PressureTip(val code: Int) {
    LINEAR(6), RESPONSIVE(7);

    fun scale(pressure: Float): Float = when (this) {
        LINEAR -> 0.48f + pressure * 0.84f
        // Give light contact more range without tuning to a device or adapting mid-stroke.
        RESPONSIVE -> 0.36f + 1.2f * pressure / (pressure + 0.25f)
    }
}

/** Sweep an elliptic tip along the samples. Use one winding fill, including at overlaps. */
internal class TipPath(
    private val kind: InkBrush,
    private val width: Float,
    private val pressureTip: PressureTip?,
    private val visit: ((Path) -> Boolean)? = null
) {
    val path = Path()
    private var previous = FloatArray(24)
    private var current = FloatArray(24)
    private var hasPoint = false

    fun add(x: Float, y: Float, pressure: Float, tilt: Float, orientation: Float): Boolean {
        val side = kind == InkBrush.SHADING
        val angle = if (side && orientation >= 0) orientation else -0.56f
        val force = if (pressure >= 0) (pressureTip ?: PressureTip.LINEAR).scale(pressure) else 1f
        val radius = width * force * 0.5f
        val major = if (side) radius * (1f + 2.2f * sin(tilt.coerceAtLeast(0f))) else radius
        val minor = when (kind) {
            InkBrush.PEN -> radius
            InkBrush.SHADING -> radius * 0.65f
            else -> radius * 0.36f
        }
        val c = cos(angle)
        val s = sin(angle)
        for (i in current.indices step 2) {
            val a = i * Math.PI / 12
            val u = major * cos(a).toFloat()
            val v = minor * sin(a).toFloat()
            current[i] = x + c * u - s * v
            current[i + 1] = y + s * u + c * v
            if (i == 0) path.moveTo(current[i], current[i + 1]) else path.lineTo(current[i], current[i + 1])
        }
        if (finishPart()) return true
        if (hasPoint) {
            // Bridge only the outward-facing edges, with the same winding as the tip.
            for (i in current.indices step 2) {
                val j = (i + 2) % current.size
                val dx = previous[j] - previous[i]
                val dy = previous[j + 1] - previous[i + 1]
                if (dx * (current[i + 1] - previous[i + 1]) >= dy * (current[i] - previous[i])) continue
                path.moveTo(previous[j], previous[j + 1])
                path.lineTo(previous[i], previous[i + 1])
                path.lineTo(current[i], current[i + 1])
                // A rotating tip can fold the far half of a bridge backwards. Avoid
                // negative winding that would punch a hole in another overlapping stamp.
                val ax = current[i] - previous[j]
                val ay = current[i + 1] - previous[j + 1]
                if (ax * (current[j + 1] - previous[j + 1]) > ay * (current[j] - previous[j])) {
                    path.lineTo(current[j], current[j + 1])
                }
                if (finishPart()) return true
            }
        }
        hasPoint = true
        val swap = current
        current = previous
        previous = swap
        return false
    }

    private fun finishPart(): Boolean {
        path.close()
        val check = visit ?: return false
        val stop = check(path)
        path.rewind()
        return stop
    }

    private fun trace(stroke: Stroke): Boolean {
        val input = StrokeInput()
        repeat(stroke.inputs.size) {
            stroke.inputs.populate(it, input)
            if (add(input.x, input.y, input.pressure, input.tiltRadians, input.orientationRadians)) return true
        }
        return false
    }

    companion object {
        // All parts wind in the same direction. Test their coverage independently to avoid
        // Boolean operations over hundreds of nearly coincident contours at a turn or pause.
        // Each part is scratch space and must not be retained by the caller.
        fun anyPart(stroke: Stroke, kind: InkBrush, pressureTip: PressureTip?, check: (Path) -> Boolean): Boolean =
            TipPath(kind, stroke.brush.size, pressureTip, check).trace(stroke)

        fun outline(stroke: Stroke, kind: InkBrush, pressureTip: PressureTip?): Path =
            TipPath(kind, stroke.brush.size, pressureTip).apply { trace(stroke) }.path
    }
}
