package com.sandrox.trattile

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/** A page-local straightedge. Neither pose changes nor its graphics belong to the ink history. */
internal data class InkRuler(val x: Float, val y: Float, val angle: Float = 0f) {
    private val radians = Math.toRadians(angle.toDouble())
    val ux = cos(radians).toFloat()
    val uy = sin(radians).toFloat()

    private fun radius(page: RectF, unit: Float) =
        min(16 * unit, min(page.width(), page.height()) * 0.12f)

    private fun extent(page: RectF, unit: Float): Float {
        // Keep both rotation handles reachable when turning on a narrow page.
        val margin = radius(page, unit)
        val horizontal = (min(x, page.width() - x) - margin) / maxOf(abs(ux), 0.001f)
        val vertical = (min(y, page.height() - y) - margin) / maxOf(abs(uy), 0.001f)
        return minOf(horizontal, vertical, page.width() * 0.42f).coerceAtLeast(2.5f * margin)
    }

    fun draw(canvas: Canvas, page: RectF, unit: Float, paint: Paint) {
        val size = radius(page, unit)
        val half = extent(page, unit)
        val save = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(angle)
        paint.style = Paint.Style.FILL
        paint.color = 0xd9e0ebff.toInt()
        canvas.drawRoundRect(-half, -size, half, size, size / 4, size / 4, paint)
        paint.color = 0xff3055ab.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size / 16
        canvas.drawRoundRect(-half, -size, half, size, size / 4, size / 4, paint)
        val ticks = (half * 2 / size).toInt()
        for (i in -ticks..ticks) {
            val at = i * size / 2
            if (abs(at) > half - size * 2) continue
            val height = if (i % 5 == 0) size * 0.42f else size * 0.21f
            canvas.drawLine(at, -size, at, -size + height, paint)
        }
        for (side in intArrayOf(-1, 1)) {
            val center = (half - size) * side
            canvas.drawCircle(center, 0f, size * 0.55f, paint)
            paint.style = Paint.Style.FILL
            canvas.drawCircle(center, 0f, size * 0.22f, paint)
            paint.style = Paint.Style.STROKE
        }
        paint.style = Paint.Style.FILL
        paint.textSize = size * 0.76f
        paint.textAlign = Paint.Align.CENTER
        if (ux < 0) canvas.rotate(180f)
        canvas.drawText("${angle.roundToInt().mod(180)}°", 0f, -(paint.ascent() + paint.descent()) / 2, paint)
        canvas.restoreToCount(save)
    }

    /** Commit a change in pose only on release. A cancelled drag restores the original pose. */
    inner class Drag(private val page: RectF, private val unit: Float, private val width: Float,
                     private val startX: Float, private val startY: Float) {
        private val size = radius(page, unit)
        private val along = (startX - x) * ux + (startY - y) * uy
        private val across = (startY - y) * ux - (startX - x) * uy
        private val distance = extent(page, unit) - abs(along)
        private val turn = distance in -0.25f * size..1.95f * size && abs(across) <= 1.25f * size
        private val move = !turn && distance >= 0 && abs(across) < size * 0.7f
        private val edge = (if (across > 0f) 1 else -1) * (size + width / 2)
        private val offset = if (abs(across) < size + width / 2 + 14 * unit &&
            page.contains(startX - (edge - across) * uy, startY + (edge - across) * ux)) edge else across
        var pose = this@InkRuler
            private set

        fun update(px: Float, py: Float, path: Path) {
            if (turn) {
                val delta = atan2(py - y, px - x) - atan2(startY - y, startX - x)
                val value = angle + Math.toDegrees(delta.toDouble()).toFloat()
                val snap = round(value / 15) * 15
                pose = copy(angle = (if (abs(snap - value) < 2) snap else value).mod(360f))
            } else if (move) {
                val margin = size * 3.5f
                pose = copy(x = (x + px - startX).coerceIn(margin, page.width() - margin),
                    y = (y + py - startY).coerceIn(margin, page.height() - margin))
            } else {
                val end = (px - x) * ux + (py - y) * uy
                path.rewind()
                path.moveTo(x + along * ux - offset * uy, y + along * uy + offset * ux)
                path.lineTo(x + end * ux - offset * uy, y + end * uy + offset * ux)
            }
        }
    }
}
