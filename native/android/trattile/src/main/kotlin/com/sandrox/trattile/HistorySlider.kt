package com.sandrox.trattile

import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** A modal seek bar that previews confirmed versions without moving the history cursor. */
internal class HistorySlider(private val editor: InkCanvas, private val range: IntRange) {
    private val context = editor.context
    private val density = editor.resources.displayMetrics.density
    private fun dp(n: Int) = (n * density).roundToInt()
    private val popup = PopupWindow(context)
    private var selected = 0

    @Suppress("DEPRECATION")
    fun show(button: View) {
        val config = editor.resources.configuration
        val chinese = config.locale.language == "zh"
        val dark = config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        val accent = if (dark) 0xffb5c6ff.toInt() else 0xff274db5.toInt()
        val label = TextView(context).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(if (dark) Color.WHITE else 0xff182338.toInt())
        }
        fun update(position: Int) {
            label.text = listOf(position, range.last - range.first).joinToString(" / ")
        }
        val seek = SeekBar(context).apply {
            contentDescription = if (chinese) "编辑历史" else "Edit history"
            progressTintList = ColorStateList.valueOf(accent)
            thumbTintList = ColorStateList.valueOf(accent)
            max = range.last - range.first
            progress = -range.first
            update(progress)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(view: SeekBar) = Unit
                override fun onStopTrackingTouch(view: SeekBar) = Unit
                override fun onProgressChanged(view: SeekBar, n: Int, user: Boolean) {
                    if (!user) return
                    update(n)
                    editor.previewHistory(range.first + n)
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
            })
        }
        val apply = Button(context).apply {
            isAllCaps = false
            text = if (chinese) "应用" else "Apply"
            setTextColor(Color.WHITE)
            stateListAnimator = null
            background = GradientDrawable().apply {
                setColor(0xff3055bd.toInt())
                cornerRadius = dp(14).toFloat()
            }
            setPadding(0, 0, 0, 0)
            setOnClickListener { selected = range.first + seek.progress; dismiss() }
        }
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            addView(label, dp(67), dp(48))
            addView(seek, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(apply, dp(72), dp(48))
        }
        popup.apply {
            contentView = bar
            width = minOf(dp(410), button.rootView.width - dp(24)).coerceAtLeast(1)
            height = dp(60)
            elevation = dp(12).toFloat()
            setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(if (dark) 0xff242735.toInt() else Color.WHITE)
            })
            isFocusable = true
            isOutsideTouchable = true
            setOnDismissListener { editor.endPreview(selected) }
            val anchor = IntArray(2)
            button.getLocationInWindow(anchor)
            val y = if (anchor[1] + button.height + height < button.rootView.height - dp(32))
                anchor[1] + button.height else maxOf(dp(28), anchor[1] - height)
            showAtLocation(button, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, y)
        }
    }

    fun dismiss() { popup.dismiss() }
}
