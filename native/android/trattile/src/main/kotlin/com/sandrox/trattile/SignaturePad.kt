package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.MainThread
import kotlin.math.roundToInt

/** Optional signing UI. Place within host insets, then remove on acceptance or cancellation. */
@MainThread
@SuppressLint("ViewConstructor")
class SignaturePad(context: Context, initial: InkSnapshot) : FrameLayout(context) {
    constructor(context: Context, page: InkPage) : this(context, InkSnapshot(page))

    val canvas = InkCanvas(context, initial)
    /** The host owns image encoding, persistence and dismissal. */
    var onFinish: ((Result<InkSnapshot>) -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    /** Enable colors, additional pens and guides only when the host permits them. */
    var allowsExtendedTools = false
    private val palette by lazy { InkPalette(canvas) }
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    @Suppress("DEPRECATION")
    private val chinese = resources.configuration.locale.language == "zh"
    private fun text(en: String, zh: String) = if (chinese) zh else en
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val accent = if (dark) 0xffaabbff.toInt() else 0xff3150bb.toInt()
    private val header = LinearLayout(context)
    private val actions = LinearLayout(context)
    private val paper = FrameLayout(context)
    private val hint = TextView(context)
    private var cancelled = false
    private var working = false

    private fun button(title: String, action: () -> Unit) = Button(context).apply {
        isAllCaps = false
        text = title
        textSize = 16f
        setTextColor(accent)
        setPadding(0, 0, 0, 0)
        val value = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
        setBackgroundResource(value.resourceId)
        setOnClickListener { action() }
    }

    private val tools = button(text("Tools", "工具")) {
        palette.show(allowsExtendedTools) { refresh() }
    }
    private val resume = button(text("Last edit interrupted. Tap to resume", "上次操作中断，点此继续书写")) {
        canvas.resumeInput()
    }
    private val done = button(text("Done", "完成")) { edit(true, canvas::finish) }
    private val undo = button(text("Undo", "撤销")) { edit(false, canvas::undo) }
    private val redo = button(text("Redo", "重做")) { edit(false, canvas::redo) }
    private val clear = button(text("Clear", "清空")) { edit(false, canvas::clear) }

    init {
        setBackgroundColor(if (dark) 0xff15171c.toInt() else 0xfff3f5f9.toInt())
        val cancel = button(text("Cancel", "取消")) {
            if (!cancelled) {
                cancelled = true
                canvas.cancelInput()
                refresh()
                onCancel?.invoke()
            }
        }
        val title = TextView(context).apply {
            text = text("Signature", "签名")
            textSize = 17f
            setTextColor(if (dark) -1 else 0xff182338.toInt())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        cancel.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        done.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        done.setTypeface(done.typeface, Typeface.BOLD)
        clear.setTextColor(if (dark) 0xffff9898.toInt() else 0xffb12736.toInt())
        listOf(cancel, title, done).forEach { header.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
        listOf(tools, undo, redo, clear).forEach { actions.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
        hint.text = text("Sign above the line with your finger or pen", "请用手指或手写笔在横线上方签名")
        hint.gravity = Gravity.CENTER
        hint.setTextColor(if (dark) 0xffaab2c4.toInt() else 0xff566176.toInt())
        hint.textSize = 14f
        paper.background = GradientDrawable().apply {
            setColor(-1)
            cornerRadius = dp(14).toFloat()
            setStroke(1, 0xffc7ccd8.toInt())
        }
        paper.addView(object : View(context) {
            private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xffc1c6d3.toInt()
                strokeWidth = density
                pathEffect = DashPathEffect(floatArrayOf(5 * density, 5 * density), 0f)
            }
            override fun onDraw(canvas: Canvas) {
                canvas.drawLine(width * 0.08f, height * 0.78f, width * 0.92f, height * 0.78f, line)
            }
        })
        canvas.contentDescription = text("Signature area", "签名区域")
        canvas.tool = InkTool.Pen((initial.page.width / 142f).coerceIn(0.5f, 256f))
        paper.addView(canvas)
        addView(header)
        addView(paper)
        addView(actions)
        addView(resume)
        addView(hint)
        canvas.enableHistorySlider(undo)
        canvas.enableHistorySlider(redo)
        canvas.onStateChange = { refresh() }
        refresh()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val compact = h < dp(420)
        val available = (w - dp(if (compact) 24 else 40)).coerceAtLeast(1)
        val page = canvas.committed.page
        val scale = minOf(available.toFloat() / page.width,
            (h - dp(if (compact) 100 else 182)).coerceAtLeast(1).toFloat() / page.height)
        fun size(view: View, width: Int, height: Int) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
        size(header, available, dp(48))
        size(paper, (page.width * scale).roundToInt(), (page.height * scale).roundToInt())
        size(actions, maxOf(paper.measuredWidth, minOf(available, dp(240))), dp(48))
        size(resume, available, dp(48))
        size(hint, available, dp(28))
        hint.visibility = if (compact) GONE else VISIBLE
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        fun place(view: View, y: Int) {
            val x = (width - view.measuredWidth) / 2
            view.layout(x, y, x + view.measuredWidth, y + view.measuredHeight)
        }
        val compact = height < dp(420)
        place(header, 0)
        place(paper, if (compact) dp(50) else maxOf(dp(74), ((height - paper.measuredHeight - dp(56)) * 0.42f).toInt()))
        place(actions, paper.bottom + if (compact) 0 else dp(8))
        place(resume, actions.top)
        place(hint, actions.bottom + dp(12))
    }

    private fun refresh() {
        val state = canvas.state
        val enabled = !working && !cancelled && !state.interrupted && !state.isDrawing
        actions.visibility = if (state.interrupted) INVISIBLE else VISIBLE
        resume.visibility = if (state.interrupted) VISIBLE else GONE
        resume.isEnabled = !working && !cancelled
        tools.isEnabled = enabled
        tools.text = when ((canvas.tool as? InkTool.Eraser)?.mode) {
            EraserMode.STROKE -> text("Stroke", "整笔橡皮")
            EraserMode.PARTIAL -> text("Partial", "局部橡皮")
            null -> text("Tools", "工具")
        }
        done.isEnabled = enabled && (state.strokeCount > 0 || state.isSettling)
        undo.isEnabled = enabled && (state.canUndo || state.isSettling)
        redo.isEnabled = enabled && state.canRedo && !state.isSettling
        clear.isEnabled = done.isEnabled
        listOf(tools, done, undo, redo, clear).forEach { it.alpha = if (it.isEnabled) 1f else 0.36f }
    }

    private fun edit(deliver: Boolean, action: ((Result<InkSnapshot>) -> Unit) -> Unit) {
        if (working || cancelled) return
        working = true
        refresh()
        action {
            working = false
            refresh()
            if (!cancelled && (deliver || it.isFailure)) onFinish?.invoke(it)
        }
    }
}
