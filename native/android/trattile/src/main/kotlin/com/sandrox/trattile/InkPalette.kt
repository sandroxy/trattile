package com.sandrox.trattile

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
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
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Optional tool sheet. Restricted mode keeps the host's chosen pen and offers both erasers. */
@MainThread
class InkPalette(private val editor: InkCanvas) {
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
    private val pens = mutableMapOf<InkBrush, InkTool.Pen>()
    private var lastPen = editor.tool as? InkTool.Pen ?: InkTool.Pen()
    private var popup: PopupWindow? = null

    private fun background(fill: Int, radius: Int, focus: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        if (focus) setStroke(dp(2), accent)
    }

    fun dismiss() { popup?.dismiss() }

    /** An outside tap or Back discards the sheet's pending choices. */
    @JvmOverloads
    fun show(extended: Boolean = true, onApply: () -> Unit = {}) {
        if (!editor.isAttachedToWindow || !editor.isEnabled || editor.state.isDrawing ||
            editor.state.interrupted || popup != null) return
        val pending = pens.toMutableMap()
        var pen = editor.tool as? InkTool.Pen ?: lastPen
        val initial = if (pen.kind == InkBrush.PEN) pen else pending[InkBrush.PEN] ?: InkTool.Pen()
        var eraser = editor.shortcutEraser
        var erasing = editor.tool is InkTool.Eraser
        var guide = editor.guide
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(16))
            background = background(paper, 22)
            clipToOutline = true
        }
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
        val top = row()
        top.item(title(text("Drawing tools", "绘图工具")).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
        }, weight = 2f)
        top.item(Button(context).apply {
            isAllCaps = false
            text = text("Apply", "应用")
            setTextColor(Color.WHITE)
            background = background(0xff3055bd.toInt(), 14)
            setOnClickListener {
                dismiss()
                if (!editor.isAttachedToWindow || editor.state.isDrawing || !editor.isEnabled) return@setOnClickListener
                pending[pen.kind] = pen
                if (extended) pens.putAll(pending)
                lastPen = pen
                editor.tool = if (erasing) eraser else pen
                editor.guide = if (erasing) InkGuide.FREEHAND else guide
                onApply()
            }
        })

        val sample = Preview()
        panel.addView(sample, -1, dp(64))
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
            val label = if (mode == EraserMode.PARTIAL) text("Partial", "局部橡皮") else text("Stroke", "整笔橡皮")
            eraseRow.item(button(label, { erasing && eraser.mode == mode }) {
                eraser = eraser.copy(mode = mode)
                erasing = true
                guide = InkGuide.FREEHAND
            })
        }
        if (extended) {
            val guides = row()
            val names = listOf(text("Line", "直线"), text("Box", "矩形"), text("Oval", "椭圆"), text("Lasso", "套索"))
            for ((i, value) in InkGuide.entries.drop(1).withIndex()) {
                guides.item(button(names[i], { guide == value && !erasing }) {
                    guide = if (guide == value) InkGuide.FREEHAND else value
                    erasing = false
                })
            }
            val colors = row()
            val swatches = listOf(0x182338, 0x2858ca, 0x007864, 0xd64033, 0xffb900, 0x823bc0)
            val labels = listOf(text("Ink", "墨黑"), text("Blue", "蓝色"), text("Green", "绿色"),
                text("Red", "红色"), text("Gold", "金色"), text("Purple", "紫色"))
            swatches.forEachIndexed { index, rgb ->
                val chip = Button(context).apply {
                    contentDescription = labels[index]
                    setPadding(0, 0, 0, 0)
                    setTextColor(if (index == 4) Color.BLACK else Color.WHITE)
                    setOnClickListener {
                        pen = pen.copy(argb = (pen.argb and -0x1000000) or rgb)
                        erasing = false
                        refresh()
                    }
                }
                colors.item(chip)
                refreshers.add {
                    chip.isSelected = (pen.argb and 0xffffff) == rgb
                    chip.text = if (chip.isSelected) "✓" else ""
                    chip.background = background(Color.BLACK or rgb, 24).apply { setStroke(dp(1), 0x447788a2) }
                }
            }
            val hint = title("")
            panel.addView(hint, -1, dp(54))
            refreshers.add {
                val lasso = guide == InkGuide.LASSO
                colors.visibility = if (erasing || lasso) View.GONE else View.VISIBLE
                hint.visibility = if (erasing || lasso) View.VISIBLE else View.GONE
                hint.text = when {
                    lasso -> text("Circle marks, then drag inside to move.", "圈住笔迹，再从框内拖动。")
                    eraser.mode == EraserMode.PARTIAL -> text("Erase only where the tip passes.", "只擦去笔尖经过的部分。")
                    else -> text("Remove each stroke you touch.", "擦掉碰到的整笔。")
                }
            }
        }
        fun slider(name: String, limit: Int, show: () -> Boolean, read: () -> Int,
                   format: () -> String, change: (Int) -> Unit) {
            val bar = row()
            val value = title("")
            fun label() = listOf(name, format()).joinToString(" ")
            bar.item(value, weight = 1.2f)
            val seek = SeekBar(context).apply {
                contentDescription = name
                max = limit
                progressTintList = ColorStateList.valueOf(accent)
                thumbTintList = ColorStateList.valueOf(accent)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(view: SeekBar) = Unit
                    override fun onStopTrackingTouch(view: SeekBar) = Unit
                    override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                        if (user) { change(n); value.text = label(); sample.update(if (erasing) eraser else pen) }
                    }
                })
            }
            bar.item(seek, weight = 2f)
            refreshers.add {
                bar.visibility = if (show()) View.VISIBLE else View.GONE
                value.text = label()
                seek.progress = read()
            }
        }
        fun width() = if (erasing) eraser.diameter else pen.width
        slider(text("Width", "宽度"), 512, { erasing || (extended && guide != InkGuide.LASSO) },
            { (sqrt((width() - 0.5f) / 255.5f) * 512).roundToInt() },
            { (width() * 10).roundToInt().div(10f).toString() }) {
            val size = 0.5f + 255.5f * it * it / (512f * 512)
            if (erasing) eraser = eraser.copy(diameter = size) else pen = pen.copy(width = size)
        }
        if (extended) {
            slider(text("Alpha", "不透明度"), 99, { !erasing && guide != InkGuide.LASSO },
                { ((pen.argb ushr 24) / 2.55).roundToInt() - 1 },
                { ((pen.argb ushr 24) / 2.55).roundToInt().toString() + "%" }) {
                pen = pen.copy(argb = ((it + 1) * 2.55).roundToInt().shl(24) or (pen.argb and 0xffffff))
            }

        }
        refresh()
        val width = minOf(dp(390), editor.rootView.width - dp(24)).coerceAtLeast(1)
        val scroll = ScrollView(context).apply {
            addView(panel)
            background = background(paper, 22)
            clipToOutline = true
            elevation = dp(12).toFloat()
            isClickable = true
        }
        val shade = FrameLayout(context).apply {
            setPadding(0, dp(26), 0, dp(26))
            setBackgroundColor(0x75081025)
            addView(scroll, FrameLayout.LayoutParams(width, -2, Gravity.CENTER))
            setOnClickListener { dismiss() }
        }
        val sheet = PopupWindow(shade, -1, -1, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
        }
        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = sheet.dismiss()
        }
        editor.addOnAttachStateChangeListener(detach)
        sheet.setOnDismissListener { editor.removeOnAttachStateChangeListener(detach); popup = null }
        popup = sheet
        sheet.showAtLocation(editor, Gravity.CENTER, 0, 0)
    }

    private inner class Preview : View(context) {
        private val renderer = CanvasStrokeRenderer.create()
        private var mark: InkMark? = null
        private val matrix = Matrix()
        init { background = background(0xfff8f9ff.toInt(), 12) }
        fun update(tool: InkTool) {
            val batch = MutableStrokeInputBatch()
            repeat(81) { i ->
                batch.add(InputToolType.STYLUS, 20f + i * 3.5f, 32f + 11f * sin(i * 0.13f), i * 4L,
                    pressure = 0.3f + i * 0.008f, tiltRadians = 0.4f, orientationRadians = 1.1f)
            }
            val pen = when (tool) {
                is InkTool.Eraser -> InkTool.Pen(tool.diameter, 0x66667692, InkBrush.MONOLINE)
                is InkTool.Pen -> tool
            }
            val scale = 320f / editor.committed.page.width
            val size = (pen.width * scale).coerceIn(0.75f, 34f)
            mark = InkMark(Stroke(pen.copy(width = size).brush(), batch), pen.kind)
            invalidate()
        }
        override fun onDraw(canvas: Canvas) {
            matrix.setScale(width / 320f, height / 64f)
            canvas.concat(matrix)
            mark?.draw(canvas, renderer, matrix)
        }
    }
}
