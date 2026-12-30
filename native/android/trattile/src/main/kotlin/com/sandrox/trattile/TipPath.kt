package com.sandrox.trattile

import android.graphics.Path
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import kotlin.math.cos
import kotlin.math.sin

/** Sweep an elliptic tip along the samples. Use one winding fill, including at overlaps. */
internal class TipPath(private val kind: InkBrush, private val width: Float) {
    val path = Path()
    private var previous = FloatArray(24)
    private var current = FloatArray(24)
    private var hasPoint = false

    fun add(x: Float, y: Float, pressure: Float, tilt: Float, orientation: Float) {
        val side = kind == InkBrush.SHADING
        val angle = if (side && orientation >= 0) orientation else -0.56f
        val force = if (pressure >= 0) 0.48f + pressure * 0.84f else 1f
        val radius = width * force * 0.5f
        val major = if (side) radius * (1f + 2.2f * sin(tilt.coerceAtLeast(0f))) else radius
        val minor = radius * if (side) 0.65f else 0.36f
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
                path.lineTo(current[j], current[j + 1])
                path.close()
            }
        }
        hasPoint = true
        val swap = current
        current = previous
        previous = swap
    }

    companion object {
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
