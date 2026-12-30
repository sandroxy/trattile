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
        set(value) {
            if (field == value) return
            palette.dismiss()
            field = value
        }
    private val palette by lazy { InkPalette(canvas) }
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    @Suppress("DEPRECATION")
    private val chinese = resources.configuration.locale.language == "zh"
    private fun text(en: String, zh: String) = if (chinese) zh else en
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val accent = if (dark) 0xffaabbff.toInt() else 0xff3150bb.toInt()
    private val header = LinearLayout(context)
    private val shortcuts = LinearLayout(context)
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

    private fun shortcut(label: String, mode: EraserMode?) = button(label) {
        if (mode == null) palette.selectPen() else palette.selectEraser(mode)
        refresh()
    }

    private val draw = shortcut(text("Pen", "画笔"), null)
    private val stroke = shortcut(text("Erase stroke", "整笔擦"), EraserMode.STROKE)
    private val partial = shortcut(text("Erase part", "局部擦"), EraserMode.PARTIAL)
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
        shortcuts.background = GradientDrawable().apply {
            cornerRadius = dp(13).toFloat()
            setColor(if (dark) 0xff242731.toInt() else -1)
        }
        listOf(draw, stroke, partial, tools).forEach {
            it.textSize = if (chinese) 14f else 13f
            it.maxLines = 2
            it.minWidth = 0
            it.minimumWidth = 0
            it.stateListAnimator = null
            shortcuts.addView(it, LinearLayout.LayoutParams(0, -1, 1f))
        }
        stroke.contentDescription = text("Stroke eraser", "整笔橡皮")
        partial.contentDescription = text("Partial eraser", "局部橡皮")
        listOf(undo, redo, clear).forEach { actions.addView(it, LinearLayout.LayoutParams(0, -1, 1f)) }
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
        addView(shortcuts)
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
        val inline = compact && available >= dp(448)
        val chrome = if (inline) 104 else if (compact) 154 else 224
        val scale = minOf(available.toFloat() / page.width,
            (h - dp(chrome)).coerceAtLeast(1).toFloat() / page.height)
        fun size(view: View, width: Int, height: Int) {
            view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        }
        size(header, available, dp(48))
        size(paper, (page.width * scale).roundToInt(), (page.height * scale).roundToInt())
        val bar = if (inline) minOf(available, dp(696)) else minOf(available, dp(468))
        size(shortcuts, if (inline) bar * 4 / 7 else bar, dp(48))
        size(actions, if (inline) bar - shortcuts.measuredWidth else bar, dp(48))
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
        val inline = compact && width - dp(24) >= dp(448)
        val space = height - paper.measuredHeight - dp(if (compact) 0 else 112)
        place(paper, if (compact) dp(50) else maxOf(dp(60), (space * 0.42f).toInt()))
        val y = paper.bottom + dp(if (compact) 4 else 12)
        if (inline) {
            val x = (width - shortcuts.measuredWidth - actions.measuredWidth) / 2
            shortcuts.layout(x, y, x + shortcuts.measuredWidth, y + shortcuts.measuredHeight)
            actions.layout(shortcuts.right, y, shortcuts.right + actions.measuredWidth, shortcuts.bottom)
        } else {
            place(shortcuts, y)
            place(actions, shortcuts.bottom + dp(2))
        }
        place(resume, y)
        place(hint, actions.bottom + dp(6))
    }

    private fun highlight(button: Button, selected: Boolean) {
        if (button.isSelected == selected && button.background is android.graphics.drawable.RippleDrawable) return
        button.isSelected = selected
        val fill = GradientDrawable().apply {
            setColor(if (selected) 0x30486bff else 0)
            cornerRadius = dp(12).toFloat()
        }
        button.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x22486bff), fill, null)
    }

    private fun refresh() {
        val state = canvas.state
        val enabled = !working && !cancelled && !state.interrupted && !state.isDrawing
        actions.visibility = if (state.interrupted) INVISIBLE else VISIBLE
        resume.visibility = if (state.interrupted) VISIBLE else GONE
        resume.isEnabled = !working && !cancelled
        shortcuts.visibility = actions.visibility
        val mode = (canvas.tool as? InkTool.Eraser)?.mode
        val guide = canvas.guide
        highlight(draw, mode == null && guide == InkGuide.FREEHAND)
        highlight(stroke, mode == EraserMode.STROKE)
        highlight(partial, mode == EraserMode.PARTIAL)
        highlight(tools, guide != InkGuide.FREEHAND)
        val label = palette.guideLabel ?: text("Tools", "工具")
        val menuTitle = "$label ▾"
        if (tools.text != menuTitle) {
            tools.text = menuTitle
            tools.contentDescription = text("Drawing tools", "绘图工具") + " · " + label
        }
        for (button in listOf(draw, stroke, partial, tools)) button.isEnabled = enabled
        done.isEnabled = enabled && (state.strokeCount > 0 || state.isSettling)
        undo.isEnabled = enabled && (state.canUndo || state.isSettling)
        redo.isEnabled = enabled && state.canRedo && !state.isSettling
        clear.isEnabled = done.isEnabled
        listOf(draw, stroke, partial, tools, done, undo, redo, clear).forEach { it.alpha = if (it.isEnabled) 1f else 0.36f }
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
