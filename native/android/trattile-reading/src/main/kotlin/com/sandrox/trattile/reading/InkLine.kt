package com.sandrox.trattile.reading

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.sandrox.trattile.InkSnapshot

enum class InkReadingIssue { EMPTY, MULTIPLE_LINES, TOO_WIDE, UNAVAILABLE, NO_RESULT }
class InkReadingException(val issue: InkReadingIssue) : Exception(issue.name)

/** One confirmed selection. Only its white-backed image is available to OCR. */
class InkLine private constructor(
    val image: Bitmap,
    area: RectF,
    val requiresLayoutReview: Boolean
) {
    private val box = RectF(area)
    val region get() = RectF(box)

    companion object {
        @JvmStatic
        fun select(snapshot: InkSnapshot, region: RectF): InkLine {
            val box = RectF(region)
            val source = snapshot.renderRegion(box)
            return try { crop(source, box) } finally { source.recycle() }
        }

        internal fun crop(source: Bitmap, box: RectF): InkLine {
            val w = source.width
            val h = source.height
            require(w <= 1536 && h <= 1536)
            val low = IntArray(w) { -1 }
            val high = IntArray(w) { h }
            val rows = BooleanArray(h)
            val occupied = BooleanArray(w * h)
            val row = IntArray(w)
            var left = w
            var right = -1
            var top = h
            var bottom = -1
            for (y in 0 until h) {
                source.getPixels(row, 0, w, 0, y, w, 1)
                for (x in row.indices) {
                    val c = row[x]
                    if (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11 >= 25000) continue
                    top = minOf(top, y)
                    bottom = y
                    left = minOf(left, x)
                    right = maxOf(right, x)
                    rows[y] = true
                    occupied[y * w + x] = true
                    high[x] = minOf(y, high[x])
                    low[x] = y
                }
            }
            if (bottom < top) throw InkReadingException(InkReadingIssue.EMPTY)
            val height = bottom - top + 1
            val width = right - left + 1
            var gap = 0
            for (y in top..bottom) {
                gap = if (rows[y]) 0 else gap + 1
                if (gap * 8 > height && y - gap + 1 - top > height / 5 && bottom - y > height / 5) {
                    throw InkReadingException(InkReadingIssue.MULTIPLE_LINES)
                }
            }
            if (width > 32 * height) throw InkReadingException(InkReadingIssue.TOO_WIDE)
            // An edge contact can be a clipped digit. Never infer the missing content.
            var review = left == 0 || right == w - 1 || top == 0 || bottom == h - 1
            var start = left
            var upper = h
            var lower = -1
            gap = 0
            for (x in left..right + 1) {
                if (x <= right && low[x] >= 0) {
                    upper = minOf(upper, high[x])
                    lower = maxOf(lower, low[x])
                    gap = 0
                } else {
                    // Raised clusters, detached dots and long gaps can change the meaning.
                    if (!review && lower >= 0) {
                        review = lower < bottom - height / 3 || upper > top + 2 * height / 3
                        // Separate bands within the same column group can be the two dots
                        // of a division sign, an equals sign or stacked notation.
                        var blank = 0
                        for (y in upper..lower) {
                            val offset = y * w
                            val present = (start until x).any { occupied[offset + it] }
                            blank = if (present) 0 else blank + 1
                            if (blank >= maxOf(2, height / 24)) {
                                review = true
                                break
                            }
                        }
                    }
                    start = x + 1
                    upper = h
                    lower = -1
                    if (++gap > height) review = true
                }
            }
            val pad = maxOf(2, height / 8)
            val copy = Bitmap.createBitmap(width + pad * 2, height + pad * 2, Bitmap.Config.ARGB_8888)
            copy.eraseColor(Color.WHITE)
            Canvas(copy).drawBitmap(source, (pad - left).toFloat(), (pad - top).toFloat(), null)
            return InkLine(copy, box, review)
        }
    }
}
