package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Build
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.annotation.MainThread
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer

/** Single-writer, transparent aspect-fit editor. Use one canvas per editing session on the main thread. */
// A freehand surface has no click action. It requires the host's page identity at construction.
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
@MainThread
class InkCanvas(context: Context, initial: InkSnapshot) : FrameLayout(context) {
    constructor(context: Context, page: InkPage) : this(context, InkSnapshot(page))

    private val history = InkHistory(initial)
    private val transform = Matrix()
    private val inverse = Matrix()
    private val visiblePage = RectF()
    private val renderer = CanvasStrokeRenderer.create()
    private val tipPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private var contact: InkContact? = null
    private var interrupted = false

    // Separate display lists keep confirmed geometry out of the per-sample draw path.
    private val dry = object : View(context) {
        override fun onDraw(canvas: Canvas) = committed.draw(canvas, renderer, transform)
    }
    private val live = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val input = contact ?: return
            val checkpoint = canvas.save()
            canvas.concat(transform)
            canvas.clipRect(committed.pageRect())
            if (input.tip != null) canvas.drawPath(input.tip.path, tipPaint.apply {
                color = (input.tool as InkTool.Pen).argb
            }) else renderer.draw(canvas, input.stroke, transform)
            canvas.restoreToCount(checkpoint)
        }
    }

    /** Changes affect subsequent strokes only. */
    var tool: InkTool = InkTool.Pen()
    var stylusOnly: Boolean = false
    var onStateChange: ((InkState) -> Unit)? = null

    /** Last confirmed version, even during a gesture. Use finish for delivery. */
    val committed: InkSnapshot get() = history.snapshot
    val state: InkState get() = InkState(
        committed.revision, committed.strokeCount, contact != null, false, history.canUndo, history.canRedo, interrupted
    )

    init {
        addView(dry, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(live, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isSaveEnabled = false
    }

    override fun onDetachedFromWindow() {
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cancelInput()
        visiblePage.set(0f, 0f, w.toFloat(), h.toFloat())
        transform.setRectToRect(committed.pageRect(), visiblePage, Matrix.ScaleToFit.CENTER)
        transform.mapRect(visiblePage, committed.pageRect())
        transform.invert(inverse)
        dry.invalidate()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            if (!isEnabled || interrupted || !visiblePage.contains(event.x, event.y)) return false
            val type = event.getToolType(0)
            if (stylusOnly && type != MotionEvent.TOOL_TYPE_STYLUS && type != MotionEvent.TOOL_TYPE_ERASER) return false
            cancelInput()
            parent?.requestDisallowInterceptTouchEvent(true)
            val selected = if (type == MotionEvent.TOOL_TYPE_ERASER) InkTool.Eraser() else tool
            contact = InkContact(event, selected, inverse)
            requestUnbufferedDispatch(event)
        }
        val input = contact ?: return true
        val index = event.findPointerIndex(input.pointer)
        val release = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
        if (index < 0 || action == MotionEvent.ACTION_CANCEL ||
            (release && index == event.actionIndex && Build.VERSION.SDK_INT >= 33 &&
                event.flags and MotionEvent.FLAG_CANCELED != 0)
        ) {
            cancelInput()
            return true
        }
        if (release && index != event.actionIndex) return true
        if (!input.append(event, index, release)) {
            interrupted = true
            cancelInput()
            return true
        }
        if (release) {
            val stroke = input.stroke.toImmutable()
            contact = null
            try {
                when (val current = input.tool) {
                    is InkTool.Pen -> history.replace(committed.strokes + InkMark(stroke, current.kind))
                    is InkTool.Eraser -> {
                        val sweep = Sweep.outline(stroke.shape)
                        history.replace(committed.strokes.mapNotNull { it.erase(sweep, current.mode) })
                    }
                }
            } catch (_: InkException) {
                interrupted = true
            }
            dry.invalidate()
        }
        live.invalidate()
        if (release || action == MotionEvent.ACTION_DOWN) notifyState()
        return true
    }

    /** Discard only the live contact. Previously released strokes still belong to this page. */
    fun cancelInput() {
        if (contact == null) return
        contact = null
        live.invalidate()
        notifyState()
    }

    /** Freeze the confirmed revision. Completions run synchronously on Android. */
    fun finish(completion: (Result<InkSnapshot>) -> Unit) = request({}, completion)

    fun undo(completion: (Result<InkSnapshot>) -> Unit) = request(history::undo, completion)

    fun redo(completion: (Result<InkSnapshot>) -> Unit) = request(history::redo, completion)

    fun clear(completion: (Result<InkSnapshot>) -> Unit) {
        cancelInput()
        request({ history.replace(emptyList()) }, completion)
    }

    private fun request(edit: () -> Unit, completion: (Result<InkSnapshot>) -> Unit) {
        if (interrupted || contact != null) {
            val reason = if (interrupted) InkFailure.INTERRUPTED else InkFailure.ACTIVE_INPUT
            completion(Result.failure(InkException(reason)))
            return
        }
        val before = committed
        edit()
        val result = committed
        if (before !== result) {
            dry.invalidate()
            notifyState()
        }
        completion(Result.success(result))
    }

    private fun notifyState() { onStateChange?.invoke(state) }
}
