package com.sandrox.trattile

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import kotlin.math.ceil

enum class InkGuide { FREEHAND, LINE, RECTANGLE, ELLIPSE, LASSO, RULER }

/** Page-local, ephemeral selection. Only a completed drag enters history. */
internal class InkSelection(val marks: Set<InkMark>) {
    val bounds = RectF().apply { marks.forEach { union(it.bounds) } }

    companion object {
        fun select(ink: List<InkMark>, path: Path): InkSelection? {
            val bounds = path.bounds()
            if (bounds.isEmpty) return null
            path.close()
            return ink.filterTo(mutableSetOf()) {
                RectF.intersects(bounds, it.bounds) && it.touches(path)
            }.takeIf { it.isNotEmpty() }?.let { InkSelection(it) }
        }
    }
}

internal class GuideContact(
    val guide: InkGuide, private val pen: InkTool.Pen, private val selected: InkSelection?,
    private val page: RectF, private val unit: Float, private val ruler: InkRuler
) {
    private var drag: InkRuler.Drag? = null
    val pose get() = drag?.pose
    private val path = Path()
    private val box = RectF()
    private var startX = Float.NaN
    private var startY = Float.NaN
    private var moving = false
    private var dx = 0f
    private var dy = 0f

    fun sample(x: Float, y: Float) {
        if (startX.isNaN()) {
            startX = x
            startY = y
            if (guide == InkGuide.RULER) drag = ruler.Drag(page, unit, pen.width, x, y)
            path.moveTo(x, y)
            if (guide == InkGuide.LASSO && selected != null) {
                box.set(selected.bounds)
                box.inset(-10 * unit, -10 * unit)
                moving = box.contains(x, y)
            }
        }
        drag?.let { it.update(x, y, path); return }
        if (moving) {
            val bounds = requireNotNull(selected).bounds
            dx = (x - startX).coerceIn(minOf(0f, -bounds.left), maxOf(0f, page.right - bounds.right))
            dy = (y - startY).coerceIn(minOf(0f, -bounds.top), maxOf(0f, page.bottom - bounds.bottom))
            box.set(bounds)
            box.offset(dx, dy)
        } else if (guide == InkGuide.LASSO) path.lineTo(x, y)
        else {
            path.rewind()
            box.set(minOf(startX, x), minOf(startY, y), maxOf(startX, x), maxOf(startY, y))
            when (guide) {
                InkGuide.LINE -> { path.moveTo(startX, startY); path.lineTo(x, y) }
                InkGuide.RECTANGLE -> path.addRect(box, Path.Direction.CW)
                InkGuide.ELLIPSE -> path.addOval(box, Path.Direction.CW)
                else -> Unit
            }
        }
    }

    fun draw(canvas: Canvas, guidePaint: Paint) {
        if (moving) canvas.drawRect(box, guidePaint)
        else if (guide == InkGuide.LASSO) canvas.drawPath(path, guidePaint)
        else canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = pen.width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = pen.argb
        })
    }

    fun commit(history: InkHistory, type: InputToolType): InkSelection? {
        val marks = history.snapshot.strokes
        if (guide == InkGuide.LASSO) {
            if (!moving || selected == null) return InkSelection.select(marks, path)
            if (dx * dx + dy * dy < unit * unit) return selected
            val moved = selected.marks.associateWith { it.moved(dx, dy) }
            history.replace(marks.map { moved[it] ?: it })
            return InkSelection(moved.values.toSet())
        }
        val measure = PathMeasure(path, false)
        if (measure.length < unit || (guide != InkGuide.LINE && guide != InkGuide.RULER && box.isEmpty)) return null
        val steps = ceil(measure.length / 4).toInt().coerceIn(2, 4096)
        val point = FloatArray(2)
        val inputs = MutableStrokeInputBatch()
        for (i in 0..steps) {
            if (measure.getPosTan(measure.length * i / steps, point, null)) {
                inputs.add(type, point[0], point[1], i * 4L)
            }
        }
        if (!inputs.isEmpty()) history.replace(marks + InkMark(Stroke(pen.brush(), inputs), pen.kind))
        return null
    }
}

internal fun guidePaint(unit: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    color = 0xff345ac8.toInt()
    strokeWidth = 1.5f * unit
    pathEffect = DashPathEffect(floatArrayOf(unit * 5, unit * 3), 0f)
}
