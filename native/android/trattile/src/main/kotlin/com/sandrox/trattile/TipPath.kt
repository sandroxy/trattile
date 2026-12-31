package com.sandrox.trattile

import android.graphics.Path
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import kotlin.math.cos
import kotlin.math.sin

/** Sweep an elliptic tip along the samples. Use one winding fill, including at overlaps. */
internal class TipPath(private val kind: InkBrush, private val width: Float) {
    var path = Path()
        private set
    private var previous = FloatArray(24)
    private var current = FloatArray(24)
    private var hasPoint = false

    fun add(x: Float, y: Float, pressure: Float, tilt: Float, orientation: Float) {
        val side = kind == InkBrush.SHADING
        val angle = if (side && orientation >= 0) orientation else -0.56f
        val force = if (pressure >= 0) 0.48f + pressure * 0.84f else 1f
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
        path.close()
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
                path.close()
            }
        }
        hasPoint = true
        val swap = current
        current = previous
        previous = swap
    }

    companion object {
        // Direct PathOps over hundreds of mutually overlapping stamps can stall even on a
        // tiny stroke. Merge adjacent pieces in input order before performing a Boolean edit.
        // The first bridge in each piece still starts at the preceding sample.
        fun editOutline(stroke: Stroke, kind: InkBrush): Path {
            val tip = TipPath(kind, stroke.brush.size)
            val input = StrokeInput()
            var index = 0
            fun merge(count: Int): Path {
                if (count <= 1) {
                    if (count == 0) return tip.path
                    stroke.inputs.populate(index++, input)
                    tip.path = Path()
                    tip.add(input.x, input.y, input.pressure, input.tiltRadians, input.orientationRadians)
                    return tip.path
                }
                val left = merge(count / 2)
                val right = merge(count - count / 2)
                if (!left.op(right, Path.Op.UNION)) throw PathFailure(Path.Op.UNION)
                return left
            }
            return merge(stroke.inputs.size)
        }

        fun outline(stroke: Stroke, kind: InkBrush): Path {
            val tip = TipPath(kind, stroke.brush.size)
            val input = StrokeInput()
            repeat(stroke.inputs.size) {
                stroke.inputs.populate(it, input)
                tip.add(input.x, input.y, input.pressure, input.tiltRadians, input.orientationRadians)
            }
            return tip.path
        }
    }
}
