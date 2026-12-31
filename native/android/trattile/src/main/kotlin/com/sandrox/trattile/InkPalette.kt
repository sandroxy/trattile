package com.sandrox.trattile

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.MainThread
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Optional tool sheet. Restricted mode keeps the host's chosen pen and offers both erasers. */
@MainThread
class InkPalette @JvmOverloads constructor(
    private val editor: InkCanvas,
    private val preferences: Preferences = Preferences()
) {
    /** Share within one document to remember brush settings across editors. Holds no views or ink. */
    class Preferences {
        internal val pens = mutableMapOf<InkBrush, InkTool.Pen>()
        internal val erasers = mutableMapOf<EraserMode, InkTool.Eraser>()
        internal val colors = mutableListOf<Int>()
        internal var lastPen = InkTool.Pen()
    }
    private val context = editor.context
    private val density = context.resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).roundToInt()
    private val config get() = context.resources.configuration
    @Suppress("DEPRECATION")
    private fun text(en: String, zh: String) = if (config.locale.language == "zh") zh else en
    private val dark get() = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val accent get() = if (dark) 0xffb5c6ff.toInt() else 0xff274db5.toInt()
    private val ink get() = if (dark) Color.WHITE else 0xff192743.toInt()
    private val paper get() = if (dark) 0xff21242c.toInt() else Color.WHITE
    private val tile get() = if (dark) 0xff303541.toInt() else 0xfff0f3fa.toInt()

    /** The freehand pen restored by the pen shortcut, including its current color. */
    private val pen: InkTool.Pen get() = editor.tool as? InkTool.Pen ?: preferences.lastPen
    private val ready get() = editor.isAttachedToWindow && editor.isEnabled && editor.acceptsTools
    private val swatches = listOf(0x182338, 0x2858ca, 0x007864, 0xd64033, 0xffb900, 0x823bc0)
    private var popup: PopupWindow? = null

    init {
        (editor.tool as? InkTool.Pen)?.let { preferences.lastPen = it }
    }

    private fun background(fill: Int, radius: Int, focus: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (focus) setStroke(dp(2), accent)
    }

    /** Return to freehand without forgetting the selected brush or its attributes. */
    fun selectPen() {
        if (!ready || popup != null) return
        editor.tool = pen
        editor.guide = InkGuide.FREEHAND
    }

    /** Switch in one tap. Keep the two eraser diameters independent. */
    fun selectEraser(mode: EraserMode) {
        if (!ready || popup != null) return
        preferences.lastPen = pen
        val last = editor.shortcutEraser
        preferences.erasers[last.mode] = last
        editor.tool = preferences.erasers[mode] ?: last.copy(mode = mode)
    }

    /** Name of the active guide for a compact tools button. */
    val guideLabel: String? get() = name(editor.guide)

    private fun name(guide: InkGuide): String? = when (guide) {
        InkGuide.FREEHAND -> null
        InkGuide.LINE -> text("Line", "直线")
        InkGuide.RECTANGLE -> text("Box", "矩形")
        InkGuide.ELLIPSE -> text("Oval", "椭圆")
        InkGuide.RULER -> text("Ruler", "直尺")
        InkGuide.LASSO -> text("Lasso", "套索")
    }

    fun dismiss() { popup?.dismiss() }

    /** An outside tap or Back discards the sheet's pending choices. */
    @JvmOverloads
    fun show(extended: Boolean = true, onApply: () -> Unit = {}) {
        if (!ready || popup != null) return
        val pending = preferences.pens.toMutableMap()
        val erasers = preferences.erasers.toMutableMap()
        var pen = this.pen
        val initial = if (pen.kind == InkBrush.PEN) pen else pending[InkBrush.PEN] ?: InkTool.Pen()
        var eraser = editor.shortcutEraser
        var erasing = editor.tool is InkTool.Eraser
        var guide = editor.guide
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(12))
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = background(paper, 22)
            clipToOutline = true
            isClickable = true
            elevation = dp(12).toFloat()
        }
        val scroll = ScrollView(context).apply { addView(panel) }
        fun row() = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            panel.addView(this, -1, -2)
        }
        fun LinearLayout.item(view: View, h: Int = 48, weight: Float = 1f) =
            addView(view, LinearLayout.LayoutParams(0, dp(h), weight).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
        fun title(value: String) = TextView(context).apply {
            text = value
            textSize = 15f
            setTextColor(ink)
            gravity = Gravity.CENTER_VERTICAL
        }
        val refreshers = mutableListOf<() -> Unit>()
        fun refresh() = refreshers.forEach { it() }
        fun button(label: String, active: () -> Boolean, tap: () -> Unit) = Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setPadding(0, 0, 0, 0)
            stateListAnimator = null
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                tap()
                refresh()
            }
            refreshers.add {
                isSelected = active()
                setTextColor(if (isSelected) accent else ink)
                background = background(if (isSelected) 0x244b73ff else tile, 12, isSelected)
            }
        }
        val top = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(9), dp(12), dp(6))
        }
        card.addView(top, -1, -2)
        card.addView(scroll, -1, -2)
        top.item(title(text("Drawing tools", "绘图工具")).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, weight = 2f)
        top.item(Button(context).apply {
            isAllCaps = false
            text = text("Apply", "应用")
            stateListAnimator = null
            setTextColor(Color.WHITE)
            background = background(0xff3055bd.toInt(), 14)
            setOnClickListener {
                dismiss()
                if (!ready) return@setOnClickListener
                if (extended) {
                    pending[pen.kind] = pen
                    preferences.pens.putAll(pending)
                    val rgb = pen.argb and 0xffffff
                    if (!erasing && guide != InkGuide.LASSO && rgb !in swatches) {
                        val recent = preferences.colors
                        recent.remove(rgb)
                        recent.add(0, rgb)
                        if (recent.size > 3) recent.removeAt(3)
                    }
                }
                erasers[eraser.mode] = eraser
                preferences.erasers.putAll(erasers)
                preferences.lastPen = pen
                editor.tool = if (erasing) eraser else pen
                editor.guide = if (erasing) InkGuide.FREEHAND else guide
                onApply()
            }
        })

        val sample = Preview()
        panel.addView(sample, LinearLayout.LayoutParams(-1, dp(56)).apply {
            setMargins(dp(3), 0, dp(3), dp(6))
        })
        refreshers.add { sample.update(if (erasing) eraser else pen) }

        if (extended) {
            val brushes = listOf(text("Pen", "压感笔"), text("Mono", "等宽笔"), text("Highlight", "荧光笔"),
                text("Dashed", "虚线"), text("Nib", "宽尖笔"), text("Shade", "侧锋笔"))
            for (group in InkBrush.entries.chunked(3)) {
                val bar = row()
                for (kind in group) bar.item(button(brushes[kind.ordinal], { !erasing && pen.kind == kind }) {
                    pending[pen.kind] = pen
                    pen = pending[kind] ?: when (kind) {
                        InkBrush.HIGHLIGHTER -> InkTool.Pen((initial.width * 4).coerceIn(24f, 144f), 0x88ffb900.toInt(), kind)
                        InkBrush.NIB, InkBrush.SHADING -> InkTool.Pen((initial.width * 2).coerceIn(10f, 80f), pen.argb, kind)
                        else -> InkTool.Pen(initial.width, initial.argb, kind)
                    }
                    erasing = false
                    guide = InkGuide.FREEHAND
                })
            }
        }
        val eraseRow = row()
        if (!extended) eraseRow.item(button(text("Pen", "画笔"), { !erasing }) { erasing = false })
        for (mode in EraserMode.entries) {
            val label = when (mode) {
                EraserMode.PARTIAL -> text("Partial eraser", "局部橡皮")
                EraserMode.STROKE -> text("Stroke eraser", "整笔橡皮")
            }
            eraseRow.item(button(label, { erasing && eraser.mode == mode }) {
                erasers[eraser.mode] = eraser
                eraser = erasers[mode] ?: eraser.copy(mode = mode)
                erasing = true
                guide = InkGuide.FREEHAND
            })
        }
        if (extended) {
            val guides = row()
            for (value in listOf(InkGuide.LINE, InkGuide.RECTANGLE, InkGuide.ELLIPSE, InkGuide.RULER, InkGuide.LASSO)) {
                guides.item(button(requireNotNull(name(value)), { guide == value && !erasing }) {
                    guide = if (guide == value) InkGuide.FREEHAND else value
                    erasing = false
                })
            }
            val colors = InkColors(context, swatches, preferences.colors) { rgb ->
                pen = pen.copy(argb = (pen.argb and -0x1000000) or rgb)
                sample.update(pen)
            }
            panel.addView(colors, -1, -2)
            val hint = title("").apply {
                setPadding(dp(4), dp(6), dp(4), dp(6))
                minHeight = dp(46)
                textSize = 14f
            }
            panel.addView(hint, -1, -2)
            refreshers.add {
                val lasso = guide == InkGuide.LASSO
                colors.visibility = if (erasing || lasso) View.GONE else View.VISIBLE
                colors.select(pen.argb and 0xffffff)
                hint.visibility = if (erasing || lasso || guide == InkGuide.RULER) View.VISIBLE else View.GONE
                hint.text = when {
                    lasso -> text("Circle marks, then drag inside to move.", "圈住笔迹，再从框内拖动。")
                    guide == InkGuide.RULER -> text("Drag the center to move or the ends to rotate. Draw along either edge.",
                        "拖动尺身移动，拖两端旋转。沿任意一侧画线。")
                    eraser.mode == EraserMode.PARTIAL -> text("Erase only where the tip passes.", "只擦去笔尖经过的部分。")
                    else -> text("Remove each stroke you touch.", "擦掉碰到的整笔。")
                }
            }
        }
        fun width() = if (erasing) eraser.diameter else pen.width
        fun widthTenths() = (width() * 10).roundToInt()
        fun resize(tenths: Int) {
            val size = tenths.coerceIn(5, 2560) / 10f
            if (erasing) eraser = eraser.copy(diameter = size) else pen = pen.copy(width = size)
        }
        fun slider(name: String, limit: Int, show: () -> Boolean, read: () -> Int,
                   format: () -> String, fineWidth: Boolean = false, change: (Int) -> Unit) {
            val bar = row()
            val value = title("")
            fun label() = listOf(name, format()).joinToString(" ")
            val steps = mutableListOf<() -> Unit>()
            fun updateSteps() = steps.forEach { it() }
            fun step(delta: Int) {
                val increase = delta > 0
                val control = button(if (increase) "+" else "−", { false }) {
                    resize(widthTenths() + delta)
                }.apply {
                    textSize = 21f
                    contentDescription = if (increase) text("Increase width by 0.1", "加宽 0.1")
                        else text("Decrease width by 0.1", "减窄 0.1")
                }
                bar.addView(control, dp(48), dp(48))
                steps.add {
                    control.isEnabled = if (increase) widthTenths() < 2560 else widthTenths() > 5
                    control.alpha = if (control.isEnabled) 1f else 0.4f
                }
            }
            bar.item(value, weight = 1.2f)
            if (fineWidth) step(-1)
            val seek = SeekBar(context).apply {
                contentDescription = name
                max = limit
                progressTintList = ColorStateList.valueOf(accent)
                thumbTintList = ColorStateList.valueOf(accent)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(view: SeekBar) = Unit
                    override fun onStopTrackingTouch(view: SeekBar) = Unit
                    override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                        if (!user) return
                        change(n)
                        value.text = label()
                        sample.update(if (erasing) eraser else pen)
                        if (fineWidth) updateSteps()
                    }
                })
            }
            bar.item(seek, weight = 2f)
            if (fineWidth) step(1)
            refreshers.add {
                updateSteps()
                bar.visibility = if (show()) View.VISIBLE else View.GONE
                value.text = label()
                seek.progress = read()
            }
        }
        slider(text("Width", "宽度"), 512, { erasing || (extended && guide != InkGuide.LASSO) },
            { (sqrt((width() - 0.5f) / 255.5f) * 512).roundToInt() },
            { (widthTenths() / 10f).toString() }, fineWidth = true) {
            resize((5f + 2555f * it * it / (512f * 512)).roundToInt())
        }
        if (extended) {
            fun percent() = maxOf(1, ((pen.argb ushr 24) / 2.55).roundToInt())
            slider(text("Opacity", "不透明度"), 99, { !erasing && guide != InkGuide.LASSO },
                { percent() - 1 }, { percent().toString() + "%" }) {
                pen = pen.copy(argb = ((it + 1) * 2.55).roundToInt().shl(24) or (pen.argb and 0xffffff))
            }
        }
        refresh()
        val width = minOf(dp(408), editor.rootView.width - dp(20)).coerceAtLeast(1)
        // Keep the header and choices still when switching an eraser or lasso hides rows.
        val shade = object : FrameLayout(context) {
            private var anchor: Int? = null
            override fun onLayout(changed: Boolean, left: Int, y: Int, right: Int, bottom: Int) {
                super.onLayout(changed, left, y, right, bottom)
                val preferred = anchor ?: card.top.also { anchor = it }
                val top = minOf(preferred, height - paddingBottom - card.height)
                card.offsetTopAndBottom(top - card.top)
            }
        }.apply {
            setPadding(dp(10), dp(16), dp(10), dp(16))
            setBackgroundColor(0x75081025)
            addView(card, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
            setOnClickListener { dismiss() }
        }
        val sheet = PopupWindow(shade, -1, -1, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        val resized = View.OnLayoutChangeListener { _, left, y, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (right - left != oldRight - oldLeft || bottom - y != oldBottom - oldTop) sheet.dismiss()
        }
        val root = editor.rootView
        root.addOnLayoutChangeListener(resized)
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = sheet.dismiss()
        }
        editor.addOnAttachStateChangeListener(detach)
        sheet.setOnDismissListener {
            root.removeOnLayoutChangeListener(resized)
            editor.removeOnAttachStateChangeListener(detach)
            popup = null
        }
        popup = sheet
        sheet.showAtLocation(editor, Gravity.CENTER, 0, 0)
    }

    private inner class Preview : View(context) {
        private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var mark: InkMark? = null
        private val matrix = Matrix()
        private val gap = android.graphics.Path()
        private var radius = 0f
        private var tool: InkTool? = null
        private val batch = MutableStrokeInputBatch().apply {
            repeat(81) { i ->
                add(InputToolType.STYLUS, 20f + i * 3.5f, 32f + 11f * sin((i - 40) * 0.13f), i * 4L,
                    pressure = 0.04f + i * 0.011f, tiltRadians = 0.4f, orientationRadians = 1.1f)
            }
        }
        init { background = background(0xfff8f9ff.toInt(), 12) }

        fun update(tool: InkTool) {
            if (this.tool == tool) return
            this.tool = tool
            if (tool is InkTool.Eraser) {
                radius = (tool.diameter * 160 / editor.committed.page.width).coerceIn(3f, 28f)
                gap.rewind()
                gap.addCircle(160f, 32f, radius, android.graphics.Path.Direction.CW)
            }
            val pen = when (tool) {
                is InkTool.Eraser -> InkTool.Pen((editor.committed.page.width / 80f).coerceAtLeast(0.5f),
                    if (tool.mode == EraserMode.STROKE) 0x4863769a else 0xff253d66.toInt(), InkBrush.MONOLINE)
                is InkTool.Pen -> tool
            }
            val scale = 320f / editor.committed.page.width
            val size = (pen.width * scale).coerceIn(0.75f, 34f)
            val tip = if (pen.kind == InkBrush.PEN) PressureTip.RESPONSIVE else null
            mark = InkMark(Stroke(pen.copy(width = size).brush(), batch), pen.kind, pressureTip = tip)
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            matrix.setScale(width / 320f, height / 64f)
            canvas.concat(matrix)
            val eraser = tool as? InkTool.Eraser
            if (eraser == null) {
                mark?.draw(canvas, inkPaint)
                return
            }
            val checkpoint = canvas.save()
            if (eraser.mode == EraserMode.PARTIAL) {
                @Suppress("DEPRECATION")
                canvas.clipPath(gap, android.graphics.Region.Op.DIFFERENCE)
            }
            mark?.draw(canvas, inkPaint)
            canvas.restoreToCount(checkpoint)
            inkPaint.color = 0x303055bd
            canvas.drawCircle(160f, 32f, radius, inkPaint)
            inkPaint.style = Paint.Style.STROKE
            inkPaint.color = 0xff3055bd.toInt()
            inkPaint.strokeWidth = 1.2f
            canvas.drawCircle(160f, 32f, radius, inkPaint)
            inkPaint.style = Paint.Style.FILL
        }
    }
}
