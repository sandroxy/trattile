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
            val columns = BooleanArray(w)
            var filled = 0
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
                    columns[x] = true
                    filled++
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
            gap = 0
            for (x in left..right) {
                gap = if (columns[x]) 0 else gap + 1
                if (gap > height) review = true
            }
            if (!review) review = hasDetachedInk(occupied, w, top + 2 * height / 3, filled)
            val pad = maxOf(2, height / 8)
            val copy = Bitmap.createBitmap(width + pad * 2, height + pad * 2, Bitmap.Config.ARGB_8888)
            copy.eraseColor(Color.WHITE)
            Canvas(copy).drawBitmap(source, (pad - left).toFloat(), (pad - top).toFloat(), null)
            return InkLine(copy, box, review)
        }

        // A raised mark can overlap the base in both projections. Follow actual ink
        // from the lower third of the line using eight-connected horizontal runs.
        // Only the scratch mask is consumed. The caller has ruled out edge contact.
        private fun hasDetachedInk(mask: BooleanArray, stride: Int, row: Int, filled: Int): Boolean {
            val pending = IntArray(2 * stride)
            val neighbors = intArrayOf(-stride, stride)
            var count = 0
            var remaining = filled
            for (seed in row * stride until (row + 1) * stride) {
                if (!mask[seed]) continue
                pending[count++] = seed
                while (count > 0) {
                    val point = pending[--count]
                    if (!mask[point]) continue
                    var left = point
                    var right = point
                    while (mask[left - 1]) left--
                    while (mask[right + 1]) right++
                    mask.fill(false, left, right + 1)
                    remaining -= right - left + 1
                    for (offset in neighbors) {
                        var inside = false
                        for (i in (left - 1 + offset)..(right + 1 + offset)) {
                            if (mask[i] && !inside) {
                                // Ask for review rather than grow a stack on pathological input.
                                if (count == pending.size) return true
                                pending[count++] = i
                            }
                            inside = mask[i]
                        }
                    }
                }
            }
            return remaining != 0
        }
    }
}
