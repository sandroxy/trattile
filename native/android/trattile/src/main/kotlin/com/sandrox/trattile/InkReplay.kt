package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.ink.strokes.StrokeInput

/**
 * Read-only, aspect-fit replay of one confirmed snapshot. All times are milliseconds.
 * Seeking, stepping and range changes pause. Install the view before calling play.
 */
@SuppressLint("ViewConstructor")
@MainThread
class InkReplay(context: Context, val snapshot: InkSnapshot) : FrameLayout(context) {
    private val timeline = InkTimeline(snapshot)
    val durationMillis get() = timeline.duration
    var positionMillis = 0L
        private set
    var startMillis = 0L
        private set
    var endMillis = durationMillis
        private set
    var completedStrokes = 0
        private set
    var isPlaying = false
        private set
    var isLooping = false
    var speed = 1.0
        set(value) {
            require(value in 0.25..4.0)
            if (value == field) return
            field = value
            anchor()
            onChange?.invoke()
        }
    /** Called synchronously on the main thread. Do not retain the view from its owner callback. */
    var onChange: (() -> Unit)? = null

    private var originTime = 0L
    private var originPosition = 0L
    private val transform = Matrix()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val prefix = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.concat(transform)
            canvas.clipRect(snapshot.pageRect())
            for (i in 0 until completedStrokes) snapshot.strokes[i].draw(canvas, ink)
            canvas.restoreToCount(save)
        }
    }
    private val reveal = StrokeReveal()
    private val current = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val index = completedStrokes
            val mark = snapshot.strokes.getOrNull(index) ?: return
            val elapsed = positionMillis - timeline.start(index)
            // Never trace a previously erased region, even via the motion of a preview tip.
            if (elapsed <= 0 || mark.cuts.isNotEmpty()) return
            val save = canvas.save()
            canvas.concat(transform)
            canvas.clipRect(snapshot.pageRect())
            reveal.draw(canvas, ink, mark, elapsed.toDouble() / (timeline.end(index) - timeline.start(index)))
            canvas.restoreToCount(save)
        }
    }
    init {
        addView(prefix)
        addView(current)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        transform.setRectToRect(snapshot.pageRect(), RectF(0f, 0f, w.toFloat(), h.toFloat()), Matrix.ScaleToFit.CENTER)
        prefix.invalidate()
        current.invalidate()
    }

    private fun anchor() {
        originPosition = positionMillis
        originTime = SystemClock.uptimeMillis()
    }

    private val frame = Runnable {
        if (isPlaying) {
            val delta = ((SystemClock.uptimeMillis() - originTime) * speed).toLong()
            advance(originPosition + delta)
        }
    }

    internal fun advance(time: Long) {
        if (!isPlaying) return
        val position = when {
            time < endMillis -> time
            isLooping -> startMillis + (time - startMillis) % (endMillis - startMillis)
            else -> {
                isPlaying = false
                endMillis
            }
        }
        if (isPlaying) postOnAnimation(frame)
        show(position)
    }

    private fun show(position: Long) {
        positionMillis = position
        val count = timeline.completed(position)
        if (count != completedStrokes) {
            completedStrokes = count
            prefix.invalidate()
        }
        current.invalidate()
        onChange?.invoke()
    }

    /** Returns false for empty ink or a detached, disabled or hidden view. Restarts at the range end. */
    fun play(): Boolean {
        if (isPlaying) return true
        if (durationMillis == 0L || !isAttachedToWindow || !isShown || !isEnabled ||
            windowVisibility != VISIBLE) return false
        if (positionMillis == endMillis) positionMillis = startMillis
        isPlaying = true
        anchor()
        postOnAnimation(frame)
        show(positionMillis)
        return true
    }

    private fun stop() {
        isPlaying = false
        removeCallbacks(frame)
    }

    fun pause() {
        if (isPlaying) {
            stop()
            onChange?.invoke()
        }
    }

    fun seekTo(millis: Long) {
        require(millis in startMillis..endMillis)
        stop()
        show(millis)
    }

    fun stepForward() = seekTo(minOf(endMillis, timeline.next(positionMillis)))
    fun stepBackward() = seekTo(maxOf(startMillis, timeline.previous(positionMillis)))

    /** Select a nonempty interval and rewind to its start. Earlier strokes remain visible. */
    fun setRange(fromMillis: Long, toMillis: Long) {
        require(fromMillis >= 0 && fromMillis < toMillis && toMillis <= durationMillis)
        startMillis = fromMillis
        endMillis = toMillis
        seekTo(fromMillis)
    }

    fun resetRange() {
        startMillis = 0
        endMillis = durationMillis
        seekTo(positionMillis)
    }

    override fun onDetachedFromWindow() {
        pause()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) pause()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) pause()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) pause()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) pause()
    }
}

/** Use input only to reveal final geometry. Never rebuild a partial brush or draw its centerline. */
private class StrokeReveal {
    private val trail = Path()
    private val line = Path()
    private val clip = Path()
    private val point = StrokeInput()
    private val next = StrokeInput()
    private val paint = Paint().apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var source: InkMark? = null
    private var duration = 0L
    private var index = -1

    fun draw(canvas: Canvas, ink: Paint, mark: InkMark, fraction: Double) {
        val last = mark.inputs.size - 1
        if (last < 0) return
        val stride = maxOf(1, (last + 4095) / 4096)
        if (source !== mark) {
            source = mark
            index = -1
            paint.strokeWidth = mark.brush.size * (if (mark.kind == InkBrush.SHADING) 5f else 2f)
            mark.inputs.populate(last, point)
            duration = point.elapsedTimeMillis
        }
        if (duration == 0L || last == 0) return mark.draw(canvas, ink)
        val time = fraction * duration
        if (index < 0 || point.elapsedTimeMillis > time) {
            index = 0
            mark.inputs.populate(0, point)
            trail.rewind()
            trail.moveTo(point.x + mark.x, point.y + mark.y)
        }
        line.rewind()
        while (index < last) {
            val target = minOf(last, index + stride)
            mark.inputs.populate(target, next)
            if (next.elapsedTimeMillis > time) {
                val t = ((time - point.elapsedTimeMillis) /
                    maxOf(1L, next.elapsedTimeMillis - point.elapsedTimeMillis)).toFloat().coerceIn(0f, 1f)
                line.set(trail)
                line.lineTo(point.x + mark.x + t * (next.x - point.x), point.y + mark.y + t * (next.y - point.y))
                break
            }
            index = target
            mark.inputs.populate(index, point)
            trail.lineTo(point.x + mark.x, point.y + mark.y)
        }
        val radius = paint.strokeWidth / 2
        clip.rewind()
        if (index < last) paint.getFillPath(line, clip)
        if (clip.isEmpty) clip.addCircle(point.x + mark.x, point.y + mark.y, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        mark.draw(canvas, ink)
    }
}
