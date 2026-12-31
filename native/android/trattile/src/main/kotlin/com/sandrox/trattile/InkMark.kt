package com.sandrox.trattile

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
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
internal fun Path.bounds(out: RectF = RectF()) = out.also { computeBounds(it, true) }

private fun Path.remove(area: Path) {
    if (!op(area, Path.Op.DIFFERENCE)) throw PathFailure(Path.Op.DIFFERENCE)
}

internal class Cut(val sweep: Sweep, val x: Float, val y: Float) {
    val path = if (x == 0f && y == 0f) sweep.path else Path(sweep.path).apply { offset(-x, -y) }
    val bounds = if (path === sweep.path) sweep.bounds else path.bounds()
}

/** Geometry and cuts are local to a mark. A lasso move translates both together. */
internal class InkMark(
    val stroke: Stroke,
    val kind: InkBrush,
    val x: Float = 0f,
    val y: Float = 0f,
    val cuts: List<Cut> = emptyList(),
    private val outline: Path? = null,
    val pressureTip: PressureTip? = null,
    private val visibleTipBounds: RectF? = null
) {
    private val shaped = kind.shaped || pressureTip != null
    val inputs get() = stroke.inputs
    val brush get() = stroke.brush
    private val shape by lazy {
        outline ?: if (shaped) TipPath.outline(stroke, kind, pressureTip) else Sweep.outline(stroke.shape).path
    }
    val bounds = when {
        visibleTipBounds != null -> RectF(visibleTipBounds)
        shaped || outline != null -> shape.bounds()
        else -> stroke.shape.computeBoundingBox()?.let { RectF(it.xMin, it.yMin, it.xMax, it.yMax) } ?: RectF()
    }.apply { offset(x, y) }

    fun moved(dx: Float, dy: Float) =
        InkMark(stroke, kind, x + dx, y + dy, cuts, outline, pressureTip, visibleTipBounds)

    private fun overlaps(query: Path): Boolean {
        val intersection = Path()
        fun hits(part: Path, area: Path): Boolean {
            if (!intersection.op(part, area, Path.Op.INTERSECT)) throw PathFailure(Path.Op.INTERSECT)
            return !intersection.isEmpty
        }
        if (!shaped) return hits(shape, query)

        // Intersect only the part of the query that is still visible on this mark.
        val area = if (cuts.isEmpty()) query else Path(query)
        val box = area.bounds()
        for (cut in cuts) {
            if (!RectF.intersects(box, cut.bounds)) continue
            area.remove(cut.path)
            if (area.isEmpty) return false
            area.bounds(box)
        }
        val partBox = RectF()
        return TipPath.anyPart(stroke, kind, pressureTip) { part ->
            RectF.intersects(part.bounds(partBox), box) && hits(part, area)
        }
    }

    fun touches(area: Path): Boolean = overlaps(Path(area).apply { offset(-x, -y) })

    fun erase(sweep: Sweep, mode: EraserMode): InkMark? {
        if (!RectF.intersects(bounds, sweep.bounds)) return this
        val cut = Cut(sweep, x, y)
        if (!overlaps(cut.path)) return this
        if (mode == EraserMode.STROKE) return null
        return subtract(cut)
    }

    fun subtract(cut: Cut): InkMark? {
        if (!shaped) {
            val next = Path(shape).apply { remove(cut.path) }
            if (next.isEmpty || next.bounds().isEmpty) return null
            return InkMark(stroke, kind, x, y, cuts + cut, next)
        }
        val masks = cuts + cut
        val visible = visibleTipBounds ?: shape.bounds()
        val box = cut.bounds
        // An interior cut cannot move any of the four extrema.
        val next = if (box.left > visible.left && box.top > visible.top &&
            box.right < visible.right && box.bottom < visible.bottom) visible else remainingBounds(masks)
        if (next.isEmpty) return null
        return InkMark(stroke, kind, x, y, masks, shape, pressureTip, next)
    }

    private fun remainingBounds(masks: List<Cut>): RectF {
        val result = RectF()
        val box = RectF()
        TipPath.anyPart(stroke, kind, pressureTip) { part ->
            part.bounds(box)
            if (!box.isEmpty && !result.contains(box)) {
                for (mask in masks) {
                    if (!RectF.intersects(box, mask.bounds)) continue
                    part.remove(mask.path)
                    if (part.isEmpty) break
                }
                if (!part.isEmpty) result.union(part.bounds(box))
            }
            false
        }
        return result
    }

    // Packed stroke meshes can produce long spikes on hardware canvases after pen-up.
    // Draw the winding fill once so translucent overlaps do not darken. Isolate the
    // eraser masks to this mark so they never punch holes in older ink or the page.
    private val clearing by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    }

    fun draw(canvas: Canvas, paint: Paint) {
        paint.color = brush.colorIntArgb
        val masked = shaped && cuts.isNotEmpty()
        if (!masked && x == 0f && y == 0f) {
            canvas.drawPath(shape, paint)
            return
        }
        val checkpoint = canvas.save()
        try {
            canvas.translate(x, y)
            if (masked) canvas.saveLayer(shape.bounds(), null)
            canvas.drawPath(shape, paint)
            if (masked) for (cut in cuts) canvas.drawPath(cut.path, clearing)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }
}
