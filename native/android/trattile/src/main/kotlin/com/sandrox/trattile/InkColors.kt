package com.sandrox.trattile

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/** RGB choices belong to the pending tool. Opacity is a separate pen property. */
@SuppressLint("ViewConstructor") // Internal palette content, supplied with a session and a selection callback.
internal class InkColors(
    context: Context, presets: List<Int>, recent: List<Int>, private val onColor: (Int) -> Unit
) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(n: Int) = (density * n).roundToInt()
    @Suppress("DEPRECATION")
    private val chinese = resources.configuration.locale.language == "zh"
    private fun text(en: String, zh: String) = if (chinese) zh else en
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val ink = if (dark) Color.WHITE else 0xff192743.toInt()
    private val accent = if (dark) 0xffb5c6ff.toInt() else 0xff274db5.toInt()
    private val chips = mutableMapOf<Int, Button>()
    private val sliders = mutableListOf<Pair<TextView, SeekBar>>()
    private val detail = LinearLayout(context)
    private val toggle = Button(context)
    private val chip = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setSize(dp(18), dp(18))
        setStroke(dp(1), 0x668899bb)
    }
    private var rgb = 0

    private fun hex(value: Int) = String.format(Locale.ROOT, "#%06X", value)

    init {
        orientation = VERTICAL
        val row = LinearLayout(context)
        addView(row, -1, dp(50))
        val labels = listOf(text("Ink", "墨黑"), text("Blue", "蓝色"), text("Green", "绿色"),
            text("Red", "红色"), text("Gold", "金色"), text("Purple", "紫色"))
        presets.forEachIndexed { i, value -> row.chip(value, labels[i]) }

        val more = LinearLayout(context)
        addView(more, -1, dp(48))
        toggle.apply {
            isAllCaps = false
            textSize = 13f
            compoundDrawablePadding = dp(6)
            setCompoundDrawablesRelativeWithIntrinsicBounds(chip, null, null, null)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(accent)
            setPadding(dp(4), 0, 0, 0)
            stateListAnimator = null
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                detail.visibility = if (detail.visibility == VISIBLE) GONE else VISIBLE
                select(rgb)
                if (detail.visibility == VISIBLE) detail.post {
                    detail.requestRectangleOnScreen(android.graphics.Rect(0, 0, detail.width, detail.height))
                }
            }
        }
        more.addView(toggle, LayoutParams(0, -1, (6 - recent.size).toFloat()))
        for (value in recent) more.chip(value, text("Recent", "最近使用") + " " + hex(value))

        detail.orientation = VERTICAL
        detail.visibility = GONE
        addView(detail, -1, -2)
        for ((i, name) in listOf(text("Red", "红"), text("Green", "绿"), text("Blue", "蓝")).withIndex()) {
            val controls = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            val value = TextView(context).apply {
                textSize = 14f
                setTextColor(ink)
                setPadding(dp(6), 0, 0, 0)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            controls.addView(value, dp(90), -2)
            val slider = SeekBar(context).apply {
                contentDescription = name
                max = 255
                thumbTintList = ColorStateList.valueOf(accent)
                progressTintList = ColorStateList.valueOf(intArrayOf(0xffde5050.toInt(), 0xff13966f.toInt(), 0xff4872dc.toInt())[i])
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(view: SeekBar) = Unit
                    override fun onStopTrackingTouch(view: SeekBar) = Unit
                    override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                        if (!user) return
                        val shift = 16 - i * 8
                        change((rgb and (255 shl shift).inv()) or (n shl shift))
                    }
                })
            }
            sliders.add(value to slider)
            controls.addView(slider, LayoutParams(0, -1, 1f))
            detail.addView(controls, -1, dp(48))
        }
    }

    private fun LinearLayout.chip(value: Int, label: String) {
        val chip = Button(context).apply {
            contentDescription = label
            setPadding(0, 0, 0, 0)
            isAllCaps = false
            stateListAnimator = null
            val color = value or Color.BLACK
            val lightness = Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114
            setTextColor(if (lightness > 145000) Color.BLACK else Color.WHITE)
            background = android.graphics.drawable.LayerDrawable(arrayOf(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                setStroke(dp(1), 0x668899bb)
            })).apply {
                setLayerSize(0, dp(36), dp(36))
                setLayerGravity(0, Gravity.CENTER)
            }
            setOnClickListener { change(value) }
        }
        chips[value] = chip
        addView(chip, LayoutParams(0, -1, 1f))
    }

    private fun change(value: Int) {
        select(value)
        onColor(value)
    }

    fun select(value: Int) {
        rgb = value
        chips.forEach { (color, chip) ->
            if (chip.isSelected != (color == rgb)) {
                chip.isSelected = color == rgb
                chip.text = if (chip.isSelected) "✓" else ""
            }
        }
        chip.setColor(Color.BLACK or rgb)
        val expanded = detail.visibility == View.VISIBLE
        toggle.text = listOf(text("Custom", "自定义"), hex(rgb), if (expanded) "▴" else "▾").joinToString("  ")
        sliders.forEachIndexed { i, (label, slider) ->
            val channel = (rgb shr (16 - i * 8)) and 255
            label.text = listOf(slider.contentDescription, channel).joinToString("  ")
            if (slider.progress != channel) slider.progress = channel
        }
    }
}
