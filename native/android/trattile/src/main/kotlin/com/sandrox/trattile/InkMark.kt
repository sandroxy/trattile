package com.sandrox.trattile

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.ink.geometry.MutableVec
import androidx.ink.geometry.PartitionedMesh
import androidx.ink.strokes.Stroke

internal class PathFailure(val operation: Path.Op) : Exception(operation.name)

/** A sweep is shared across the marks it actually intersects. Retain page-unit geometry, never pixels. */
internal class Sweep(val contours: List<FloatArray>) {
    val path = Path().apply {
        contours.forEach { points ->
            moveTo(points[0], points[1])
            for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1])
            close()
        }
    }
    val bounds = path.bounds()

    companion object {
        fun outline(mesh: PartitionedMesh): Sweep {
            val point = MutableVec()
            val contours = buildList {
                for (group in 0 until mesh.getRenderGroupCount()) {
                    for (index in 0 until mesh.getOutlineCount(group)) {
                        val count = mesh.getOutlineVertexCount(group, index)
                        if (count < 3) continue
                        val coordinates = FloatArray(count * 2)
                        repeat(count) { i ->
                            mesh.populateOutlinePosition(group, index, i, point)
                            coordinates[2 * i] = point.x
                            coordinates[2 * i + 1] = point.y
                        }
                        add(coordinates)
                    }
                }
            }
            return Sweep(contours)
        }
    }
}

@Suppress("DEPRECATION")
internal fun Path.bounds() = RectF().also { computeBounds(it, true) }

internal class Cut(val sweep: Sweep, val x: Float, val y: Float) {
    fun path() = Path(sweep.path).apply { offset(-x, -y) }
}

/** Geometry and cuts are local to a mark. A lasso move translates both together. */
internal class InkMark(
    val stroke: Stroke,
    val kind: InkBrush,
    val x: Float = 0f,
    val y: Float = 0f,
    val cuts: List<Cut> = emptyList(),
    private val remaining: Path? = null,
    val pressureTip: Boolean = false
) {
    private val shaped = kind.shaped || pressureTip
    val inputs get() = stroke.inputs
    val brush get() = stroke.brush
    private val shape by lazy {
        remaining ?: if (shaped) TipPath.outline(stroke, kind) else Sweep.outline(stroke.shape).path
    }
    // Only build the compact boundary on the first edit. Keep pen-up and rendering cheap.
    private val editable by lazy {
        if (shaped && remaining == null) TipPath.editOutline(stroke, kind) else shape
    }
    val bounds = (if (shaped) shape.bounds() else remaining?.bounds() ?: stroke.shape.computeBoundingBox()?.let {
        RectF(it.xMin, it.yMin, it.xMax, it.yMax)
    } ?: RectF()).apply { offset(x, y) }

    fun moved(dx: Float, dy: Float) = InkMark(stroke, kind, x + dx, y + dy, cuts, remaining, pressureTip)

    private fun overlaps(path: Path): Boolean {
        val intersection = Path()
        if (!intersection.op(editable, path, Path.Op.INTERSECT)) throw PathFailure(Path.Op.INTERSECT)
        return !intersection.isEmpty
    }

    fun touches(area: Path): Boolean = overlaps(Path(area).apply { offset(-x, -y) })

    fun erase(sweep: Sweep, mode: EraserMode): InkMark? {
        if (!RectF.intersects(bounds, sweep.bounds)) return this
        val cut = Cut(sweep, x, y)
        val path = cut.path()
        if (!overlaps(path)) return this
        if (mode == EraserMode.STROKE) return null
        return subtract(cut, path)
    }

    fun subtract(cut: Cut, path: Path = cut.path()): InkMark? {
        val next = Path()
        if (!next.op(editable, path, Path.Op.DIFFERENCE)) throw PathFailure(Path.Op.DIFFERENCE)
        if (next.isEmpty || next.bounds().isEmpty) return null
        return InkMark(stroke, kind, x, y, cuts + cut, next, pressureTip)
    }

    // Packed stroke meshes can produce long spikes on hardware canvases after pen-up.
    // All supported brushes use a solid fill. Reuse the visible outline used for hit testing.
    fun draw(canvas: Canvas, paint: Paint) {
        paint.color = brush.colorIntArgb
        if (x == 0f && y == 0f) {
            canvas.drawPath(shape, paint)
            return
        }
        val checkpoint = canvas.save()
        try {
            canvas.translate(x, y)
            canvas.drawPath(shape, paint)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }
}
