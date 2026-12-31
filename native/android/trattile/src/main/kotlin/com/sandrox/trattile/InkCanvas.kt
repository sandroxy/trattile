package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Paint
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
    private val liveRenderer = CanvasStrokeRenderer.create()
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clearing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR)
    }
    private var preview: InkSnapshot? = null
    private var slider: HistorySlider? = null
    private var contact: InkContact? = null
    enum class InputIssue { INVALID_SAMPLE, GEOMETRY }
    /** Latest interruption in this session. Contains no input samples. */
    var lastInputIssue: InputIssue? = null
        private set
    /** Native operation that failed, or null if the latest issue was unrelated to path editing. */
    var lastFailedPathOp: Path.Op? = null
        private set
    private var interrupted = false
    private var selection: InkSelection? = null
    private var unit = 1f
    private var outline = guidePaint(unit)
    private val cursor = RectF()
    private var ruler = InkRuler(initial.page.width / 2f, initial.page.height / 2f)
    private val rulerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // Separate display lists keep confirmed geometry out of the per-sample draw path.
    private val dry = object : View(context) {
        override fun onDraw(canvas: Canvas) = (preview ?: committed).draw(canvas, inkPaint, transform)
    }
    private val live = object : View(context) {
        override fun onDraw(canvas: Canvas) {
            val input = contact
            val checkpoint = canvas.save()
            canvas.concat(transform)
            canvas.clipRect(committed.pageRect())
            if (guide == InkGuide.RULER && preview == null && tool is InkTool.Pen &&
                (input == null || input.guided != null)) {
                (input?.guided?.pose ?: ruler).draw(canvas, committed.pageRect(), unit, rulerPaint)
            }
            if (input == null) {
                selection?.let { canvas.drawRect(it.bounds, outline) }
                if (!cursor.isEmpty) {
                    cursorPaint.color = 0xd0ffffff.toInt()
                    cursorPaint.strokeWidth = 3 * unit
                    canvas.drawOval(cursor, cursorPaint)
                    cursorPaint.color = 0xff253d66.toInt()
                    cursorPaint.strokeWidth = 1.35f * unit
                    canvas.drawOval(cursor, cursorPaint)
                }
            } else if (input.partial != null) {
                val radius = (input.tool as InkTool.Eraser).diameter / 2
                clearing.style = Paint.Style.STROKE
                clearing.strokeWidth = radius * 2
                canvas.drawPath(input.partial, clearing)
                clearing.style = Paint.Style.FILL
                canvas.drawCircle(input.endX, input.endY, radius, clearing)
                cursorPaint.color = 0xff556992.toInt()
                cursorPaint.strokeWidth = unit
                canvas.drawCircle(input.endX, input.endY, radius, cursorPaint)
            } else if (input.guided != null) input.guided.draw(canvas, outline)
            else if (input.tip != null) canvas.drawPath(input.tip.path, inkPaint.apply {
                color = (input.tool as InkTool.Pen).argb
            }) else liveRenderer.draw(canvas, input.stroke, transform)
            canvas.restoreToCount(checkpoint)
        }
    }

    // Isolate the live preview from the host's background. Commit geometry only on release.
    override fun dispatchDraw(canvas: Canvas) {
        if (contact?.partial == null) return super.dispatchDraw(canvas)
        val checkpoint = canvas.saveLayer(visiblePage, null)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    /** Changes affect subsequent strokes only. */
    var tool: InkTool = InkTool.Pen()
        set(value) {
            field = value
            if (value is InkTool.Eraser) {
                shortcutEraser = value
                guide = InkGuide.FREEHAND
            }
            resetOverlays()
        }
    /** The pen side button and inverted tip temporarily use the last eraser. */
    var shortcutEraser: InkTool.Eraser = InkTool.Eraser()
    var guide: InkGuide = InkGuide.FREEHAND
        set(value) {
            field = value
            resetOverlays()
        }
    var stylusOnly: Boolean = false
        set(value) {
            field = value
            if (value && contact?.stylus == false) cancelInput()
        }
    /** True during a freehand contact with a reported stylus pressure axis. */
    val hasActivePressureAxis: Boolean get() = contact?.pressure == true
    internal val acceptsTools get() = !interrupted && contact == null && preview == null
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

    // A display list still replays every outline on each input frame. On a busy page cache
    // only the settled, untransformed layer. Bound its RGBA storage and keep zoomed ink sharp.
    private val prepareLayer = android.view.ViewTreeObserver.OnPreDrawListener {
        val cache = committed.strokeCount >= 32 && dry.isHardwareAccelerated && isShown &&
            width in 1..4096 && height in 1..4096 && width * height <= 4 * 1024 * 1024 &&
            hasUntransformedAncestors()
        val type = if (cache) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
        if (dry.layerType != type) dry.setLayerType(type, null)
        true
    }

    private fun hasUntransformedAncestors(): Boolean {
        var view: View? = this
        while (view != null) {
            if (!view.matrix.isIdentity) return false
            view = view.parent as? View
        }
        return true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(prepareLayer)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(prepareLayer)
        dry.setLayerType(LAYER_TYPE_NONE, null)
        cancelInput()
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cancelInput()
        visiblePage.set(0f, 0f, w.toFloat(), h.toFloat())
        transform.setRectToRect(committed.pageRect(), visiblePage, Matrix.ScaleToFit.CENTER)
        transform.mapRect(visiblePage, committed.pageRect())
        transform.invert(inverse)
        unit = inverse.mapRadius(resources.displayMetrics.density).coerceAtLeast(0.001f)
        outline = guidePaint(unit)
        dry.invalidate()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true

    private fun MotionEvent.isPen(index: Int) = getToolType(index) == MotionEvent.TOOL_TYPE_STYLUS ||
        getToolType(index) == MotionEvent.TOOL_TYPE_ERASER

    private fun MotionEvent.selected(index: Int): InkTool =
        if (getToolType(index) == MotionEvent.TOOL_TYPE_ERASER ||
            (isPen(index) && isButtonPressed(MotionEvent.BUTTON_STYLUS_PRIMARY))) shortcutEraser else tool

    private fun resetOverlays() {
        selection = null
        cursor.setEmpty()
        live.invalidate()
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (!isEnabled || interrupted || preview != null || !event.isPen(0)) return super.onHoverEvent(event)
        cursor.setEmpty()
        if (event.actionMasked != MotionEvent.ACTION_HOVER_EXIT && visiblePage.contains(event.x, event.y)) {
            val size = when (val item = event.selected(0)) {
                is InkTool.Pen -> item.width
                is InkTool.Eraser -> item.diameter
            }
            cursor.set(event.x, event.y, event.x, event.y)
            inverse.mapRect(cursor)
            val r = maxOf(2f * unit, size / 2)
            cursor.inset(-r, -r)
        }
        live.invalidate()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (preview != null || interrupted) return false
        val action = event.actionMasked
        val first = action == MotionEvent.ACTION_DOWN
        val replaceFinger = action == MotionEvent.ACTION_POINTER_DOWN &&
            event.isPen(event.actionIndex) && contact?.stylus != true
        if (first || replaceFinger) {
            val i = event.actionIndex
            if (!isEnabled || interrupted || !visiblePage.contains(event.getX(i), event.getY(i))) return !first
            if (stylusOnly && !event.isPen(i)) return false
            cursor.setEmpty()
            parent?.requestDisallowInterceptTouchEvent(true)
            val chosen = event.selected(i)
            val guided = if (guide != InkGuide.FREEHAND && chosen is InkTool.Pen) {
                GuideContact(guide, chosen, selection, committed.pageRect(), unit, ruler)
            } else null
            contact = InkContact(event, chosen, inverse, guided)
            invalidate()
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
            interrupt(InputIssue.INVALID_SAMPLE)
            return true
        }
        if (release) {
            contact = null
            val before = committed
            try {
                selection = if (input.guided != null) {
                    val next = input.guided.commit(history, input.type)
                    input.guided.pose?.let { ruler = it }
                    if (before !== committed && input.guided.guide != InkGuide.LASSO) {
                        performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    }
                    next
                } else {
                    applyStroke(input)
                    null
                }
            } catch (failure: PathFailure) {
                interrupt(InputIssue.GEOMETRY, failure.operation)
                return true
            }
            if (before !== committed) dry.invalidate()
            invalidate()
        }
        live.invalidate()
        if (release || first || replaceFinger) notifyState()
        return true
    }

    private fun interrupt(issue: InputIssue, operation: Path.Op? = null) {
        lastInputIssue = issue
        lastFailedPathOp = operation
        interrupted = true
        contact = null
        resetOverlays()
        invalidate()
        notifyState()
    }

    /** Acknowledge an interrupted gesture. Preserve the confirmed revision and both history stacks. */
    fun resumeInput() {
        if (!interrupted) return
        interrupted = false
        notifyState()
    }

    private fun applyStroke(input: InkContact) {
        val stroke = input.stroke.toImmutable()
        when (val current = input.tool) {
            is InkTool.Pen -> history.replace(committed.strokes + InkMark(stroke, current.kind, pressureTip = input.pressureTip))
            is InkTool.Eraser -> {
                val sweep = Sweep.outline(stroke.shape)
                history.replace(committed.strokes.mapNotNull { it.erase(sweep, current.mode) })
            }
        }
    }

    /** Attach long-press history preview to an existing button. Keeps normal clicks intact. */
    fun enableHistorySlider(button: View) {
        button.setOnLongClickListener {
            if (state.isDrawing || interrupted || !isAttachedToWindow || preview != null ||
                (!history.canUndo && !history.canRedo)) return@setOnLongClickListener false
            resetOverlays()
            preview = committed
            slider = HistorySlider(this, history.offsets)
            slider?.show(button)
            true
        }
    }

    internal fun previewHistory(offset: Int) {
        if (preview == null) return
        preview = history.preview(offset)
        dry.invalidate()
    }

    internal fun endPreview(offset: Int) {
        if (preview == null) return
        slider = null
        preview = null
        live.invalidate()
        history.seek(offset)
        dry.invalidate()
        notifyState()
    }

    /** Discard only the live contact. Previously released strokes still belong to this page. */
    fun cancelInput() {
        slider?.dismiss()
        resetOverlays()
        if (contact == null) return
        contact = null
        invalidate()
        live.invalidate()
        notifyState()
    }

    /** Freeze the confirmed revision. Completions run synchronously on Android. */
    fun finish(completion: (Result<InkSnapshot>) -> Unit) = request({}, completion)

    fun undo(completion: (Result<InkSnapshot>) -> Unit) = request(history::undo, completion)

    fun redo(completion: (Result<InkSnapshot>) -> Unit) = request(history::redo, completion)

    fun clear(completion: (Result<InkSnapshot>) -> Unit) {
        if (preview != null) return completion(Result.failure(InkException(InkFailure.BUSY)))
        cancelInput()
        request({ history.replace(emptyList()) }, completion)
    }

    private fun request(edit: () -> Unit, completion: (Result<InkSnapshot>) -> Unit) {
        if (preview != null) return completion(Result.failure(InkException(InkFailure.BUSY)))
        if (interrupted || contact != null) {
            val reason = if (interrupted) InkFailure.INTERRUPTED else InkFailure.ACTIVE_INPUT
            completion(Result.failure(InkException(reason)))
            return
        }
        val before = committed
        edit()
        val result = committed
        if (before !== result) {
            resetOverlays()
            dry.invalidate()
            notifyState()
        }
        completion(Result.success(result))
    }

    private fun notifyState() { onStateChange?.invoke(state) }
}
