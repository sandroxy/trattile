package com.sandrox.trattile.reading

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect

/** A single, smaller component to the upper right of the first baseline glyph.
 * Optional row edges separate overlapping boxes. Keep the original line intact. */
internal class RaisedInk private constructor(
    private val base: Rect,
    private val upper: Rect,
    private val edges: IntArray?
) {
    fun offset(dx: Int, dy: Int) {
        base.offset(dx, dy)
        upper.offset(dx, dy)
    }

    fun alternative(image: Bitmap, primary: String, read: (Bitmap) -> String): String? {
        if (primary.firstOrNull() !in '0'..'9' || primary.any { it in "⁰¹²³⁴⁵⁶⁷⁸⁹" }) return null
        val raised = reread(image, upper, read).singleOrNull() ?: return null
        if (raised !in '0'..'9') return null
        val main = reread(image, base, read)
        if (main.firstOrNull() !in '0'..'9') return null
        val flat = primary.replace(" ", "")
        val lower = main.replace(" ", "")
        val tail = when (flat) {
            lower -> primary.drop(1)
            lower.take(1) + raised + lower.drop(1) -> primary.drop(1).trimStart(' ').drop(1)
            else -> return null
        }
        val power = "⁰¹²³⁴⁵⁶⁷⁸⁹"[raised - '0']
        return primary.take(1) + power + tail
    }

    private fun reread(image: Bitmap, region: Rect, read: (Bitmap) -> String): String {
        val pad = maxOf(2, region.height() / 8)
        val copy = Bitmap.createBitmap(region.width() + pad * 2, region.height() + pad * 2, Bitmap.Config.ARGB_8888)
        return try {
            copy.eraseColor(Color.WHITE)
            val canvas = Canvas(copy)
            canvas.translate((pad - region.left).toFloat(), (pad - region.top).toFloat())
            canvas.clipRect(region)
            canvas.drawBitmap(image, 0f, 0f, null)
            if (edges != null) {
                val white = Paint().apply { color = Color.WHITE }
                for (i in edges.indices) {
                    val y = (upper.top + i).toFloat()
                    val split = (upper.left + edges[i]).toFloat()
                    val left = if (region === base) split else upper.left.toFloat()
                    val right = if (region === base) upper.right.toFloat() else split
                    canvas.drawRect(left, y, right, y + 1f, white)
                }
            } else if (region === base) {
                canvas.clipRect(upper)
                canvas.drawColor(Color.WHITE)
            }
            read(copy)
        } finally {
            copy.recycle()
        }
    }

    companion object {
        fun separate(
            base: Rect, first: Rect, bodyRight: Int, upper: Rect, nextLeft: Int, edges: IntArray? = null
        ): RaisedInk? {
            val height = first.height()
            // Restrict additional inference to clear, isolated glyphs on short lines.
            if (height < 12 || base.width() > height * 12 || height * 4 < base.height() * 3) return null
            if (upper.height() < height / 4 || upper.height() * 4 > height * 3 ||
                upper.width() > height || upper.width() < 2) return null
            if (upper.bottom > first.centerY() || upper.top >= first.top ||
                upper.bottom < first.top - height / 2) return null
            // A digit may sit over the foot or just past it, but it must be
            // to the right of the body and before the next baseline glyph.
            if (upper.left < (first.left + bodyRight) / 2 || upper.left > first.right + height / 2 ||
                upper.right < minOf(bodyRight, first.right - height / 4) || upper.centerX() >= nextLeft) return null
            return RaisedInk(base, upper, edges)
        }
    }
}
