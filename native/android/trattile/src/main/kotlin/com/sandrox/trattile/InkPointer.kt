package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.annotation.MainThread

/** Transient overlay. Mount over an aspect-fit page. No connection to an editor or a snapshot. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
@MainThread
class InkPointer(context: Context, val page: InkPage) : View(context) {
    enum class Mode { LASER, SPOTLIGHT, FADING }

    var mode = Mode.LASER
        set(value) {
            if (field != value) clear()
            field = value
        }
    var stylusOnly = false
        set(value) {
            if (field != value) clear()
            field = value
        }
    /** Opt in to stylus hover for the laser and spotlight. Contact and fading ink are unaffected. */
    var allowsStylusHover = false
        set(value) {
            field = value
            if (!value && hovering) {
                hovering = false
                invalidate()
            }
        }
    /** Opaque sRGB color. */
    var colorArgb = 0xffff304b.toInt()
        set(value) {
            require(Color.alpha(value) == 255)
            field = value
            invalidate()
        }
    /** Hold time after lifting fading ink, before its 600 ms dissolve. */
    var holdMillis = 1200L
        set(value) {
            require(value in 0..10000)
            field = value
        }

    private val unit = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private class Trace(val x: Float, val y: Float) {
        val path = Path().apply { moveTo(x, y) }
        var count = 1
        var fadeAt = 0L
    }
    private val fading = ArrayDeque<Trace>()
    private val wake = Runnable { invalidate() }
    private val area = RectF()
    private val shade = Path()
    private var trace: Trace? = null
    private var pointer = -1
    private var pen = false
    private var laserX = 0f
    private var laserY = 0f
    private var hovering = false

    /** Discard live and fading input. Subsequent moves cannot resurrect a cancelled gesture. */
    fun clear() {
        removeCallbacks(wake)
        fading.clear()
        cancelContact()
    }

    private fun cancelContact() {
        if (pointer >= 0) parent?.requestDisallowInterceptTouchEvent(false)
        pointer = -1
        hovering = false
        trace = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        clear()
        val scale = minOf(w.toFloat() / page.width, h.toFloat() / page.height)
        area.set(0f, 0f, scale * page.width, scale * page.height)
        area.offset((w - area.width()) / 2, (h - area.height()) / 2)
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) clear()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) clear()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) clear()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) clear()
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!allowsStylusHover || mode == Mode.FADING || !isEnabled || !isShown ||
            pointer >= 0 || event.getToolType(0) != MotionEvent.TOOL_TYPE_STYLUS) {
            return super.onHoverEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                laserX = event.x
                laserY = event.y
                hovering = area.contains(laserX, laserY)
            }
            MotionEvent.ACTION_HOVER_EXIT -> hovering = false
            else -> return super.onHoverEvent(event)
        }
        invalidate()
        return true
    }

    private fun append(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        laserX = x
        laserY = y
        trace?.let {
            val dx = x - it.x
            val dy = y - it.y
            if (it.count == 1 && dx * dx + dy * dy < 0.01f) return
            if (it.count == 8192) {
                // Bound the cost of an uninterrupted drag.
                trace = Trace(x, y)
                release(it)
            } else {
                it.path.lineTo(x, y)
                it.count++
            }
        }
    }

    private fun release(line: Trace) {
        if (fading.size >= 12) fading.removeFirst()
        line.fadeAt = SystemClock.uptimeMillis() + holdMillis
        fading.addLast(line)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val action = event.actionMasked
        val index = event.actionIndex
        when (action) {
            MotionEvent.ACTION_CANCEL -> cancelContact()
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val stylus = event.getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS
                // Retire a lost contact, but keep pen hover until a new contact is accepted.
                if (action == MotionEvent.ACTION_DOWN && pointer >= 0) cancelContact()
                if (pointer >= 0 && (pen || !stylus)) return true
                val x = event.getX(index)
                val y = event.getY(index)
                if ((stylusOnly && !stylus) || !area.contains(x, y)) return pointer >= 0
                hovering = false
                pen = stylus
                pointer = event.getPointerId(index)
                trace = if (mode == Mode.FADING) Trace(x, y) else null
                laserX = x
                laserY = y
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val active = event.findPointerIndex(pointer)
                if (active < 0) return false
                if (action != MotionEvent.ACTION_MOVE && active != index) return true
                if (Build.VERSION.SDK_INT >= 33 && event.flags and MotionEvent.FLAG_CANCELED != 0) {
                    cancelContact()
                    return true
                }
                for (i in 0 until event.historySize) append(event.getHistoricalX(active, i), event.getHistoricalY(active, i))
                append(event.getX(active), event.getY(active))
                if (action != MotionEvent.ACTION_MOVE) {
                    trace?.let(::release)
                    cancelContact()
                }
            }
            else -> return false
        }
        invalidate()
        return true
    }

    private fun drawTrace(canvas: Canvas, line: Trace, alpha: Float) {
        paint.style = Paint.Style.STROKE
        for (layer in 0..1) {
            paint.color = if (layer == 0) Color.WHITE else colorArgb
            paint.alpha = (alpha * if (layer == 0) 185 else 255).toInt()
            paint.strokeWidth = unit * if (layer == 0) 5.5f else 3.5f
            if (line.count == 1) canvas.drawPoint(line.x, line.y, paint) else canvas.drawPath(line.path, paint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val save = canvas.save()
        canvas.clipRect(area)
        fading.removeAll { now >= it.fadeAt + 600 }
        var delay = Long.MAX_VALUE
        for (line in fading) {
            drawTrace(canvas, line, ((line.fadeAt + 600 - now) / 600f).coerceAtMost(1f))
            delay = minOf(delay, line.fadeAt - now)
        }
        removeCallbacks(wake)
        if (delay <= 0) postInvalidateOnAnimation()
        else if (fading.isNotEmpty()) postOnAnimationDelayed(wake, delay)
        trace?.let { drawTrace(canvas, it, 1f) }
        if (mode == Mode.SPOTLIGHT && (pointer >= 0 || hovering) && area.contains(laserX, laserY)) {
            val radius = minOf(area.width(), area.height()) * 0.245f
            shade.rewind()
            shade.fillType = Path.FillType.EVEN_ODD
            shade.addRect(area, Path.Direction.CW)
            shade.addCircle(laserX, laserY, radius, Path.Direction.CW)
            paint.style = Paint.Style.FILL
            paint.color = 0x99111a30.toInt()
            canvas.drawPath(shade, paint)
            paint.color = 0xd0ffffff.toInt()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.5f * unit
            canvas.drawCircle(laserX, laserY, radius, paint)
        } else if (mode == Mode.LASER && (pointer >= 0 || hovering)) {
            paint.style = Paint.Style.FILL
            paint.color = colorArgb
            paint.alpha = 42
            canvas.drawCircle(laserX, laserY, 19 * unit, paint)
            paint.alpha = 92
            canvas.drawCircle(laserX, laserY, 11 * unit, paint)
            paint.alpha = 255
            canvas.drawCircle(laserX, laserY, 7 * unit, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(laserX, laserY, 3 * unit, paint)
        }
        canvas.restoreToCount(save)
    }
}
