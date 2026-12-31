package com.sandrox.trattile.reading

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sandrox.trattile.InkPage
import com.sandrox.trattile.InkSnapshot
import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingTest {
    private val box = RectF(0f, 0f, 600f, 155f)
    private fun sample(draw: Canvas.(Paint) -> Unit): InkLine {
        val image = Bitmap.createBitmap(600, 155, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.WHITE)
        Canvas(image).draw(Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 90f })
        return InkLine.crop(image, box)
    }

    @Test fun readsBundledModel() {
        val reader = InkReader(InstrumentationRegistry.getInstrumentation().targetContext)
        val strokes = sample { p ->
            p.strokeWidth = 8f
            drawLine(50f, 30f, 50f, 120f, p)
            drawLine(86f, 75f, 150f, 75f, p)
            drawLine(118f, 43f, 118f, 107f, p)
            drawLine(190f, 30f, 190f, 120f, p)
        }
        reader.use {
            for (text in listOf("TEST 123", "中文识别", "12+3", "22")) {
                val line = sample { p -> drawText(text, 20f, 115f, p) }
                assertEquals(text.replace(" ", ""), it.read(line).candidates.first().replace(" ", ""))
            }
            assertEquals("1+1", it.read(strokes).candidates.first().replace(" ", ""))
        }
        assertEquals(InkReadingIssue.UNAVAILABLE, failure { reader.read(strokes) })
    }

    @Test fun confirmedLinesAreExplicitAndReplaceable() {
        val index = InkLineIndex(InkSnapshot(InkPage("sample", "1", 600, 155)))
        assertFalse(index.confirm(box, "A\nB"))
        assertFalse(index.confirm(RectF(box).apply { offset(-50f, 0f) }, "A"))
        assertTrue(index.confirm(box, "中文 ABC 2²"))
        assertEquals(box, index.find("abc").single().region)
        index.find("中文").single().region.offset(20f, 0f)
        assertTrue(index.find("22").isEmpty())
        assertTrue(index.confirm(box, "22"))
        assertTrue(index.find("中文").isEmpty())
        assertEquals(1, index.find("22").size)
        index.clear()
        assertEquals(0, index.size)
    }

    @Test fun penExamples() {
        fun glyph(vararg paths: IntArray) = sample { p ->
            p.strokeCap = Paint.Cap.ROUND
            p.strokeWidth = 6f
            for (path in paths) for (i in 2 until path.size step 2) {
                drawLine(path[i - 2].toFloat(), path[i - 1].toFloat(),
                    path[i].toFloat(), path[i + 1].toFloat(), p)
            }
        }
        val mixed = glyph(
            intArrayOf(24, 44, 27, 105), intArrayOf(24, 44, 124, 42, 123, 102),
            intArrayOf(27, 99, 123, 98), intArrayOf(73, 14, 72, 138),
            intArrayOf(220, 13, 231, 32), intArrayOf(162, 48, 283, 44),
            intArrayOf(254, 46, 240, 80, 215, 108, 188, 126, 163, 134),
            intArrayOf(190, 60, 211, 90, 246, 118, 280, 134))
        fun two(x: Int) = intArrayOf(x, 52, x+12, 37, x+31, 33, x+47, 39, x+54, 54,
            x+50, 70, x+35, 88, x, 121, x+57, 121)
        val pair = glyph(two(12), two(96))
        val decimal = glyph(two(12), intArrayOf(88, 120, 88, 121), two(111))
        assertFalse(pair.requiresLayoutReview)
        assertTrue(decimal.requiresLayoutReview)
        InkReader(InstrumentationRegistry.getInstrumentation().targetContext).use {
            val texts = listOf(mixed, pair, decimal).map { line -> it.read(line).candidates.first().replace(" ", "") }
            assertEquals(listOf("中文", "22", "2.2"), texts)
        }
    }

    @Test fun disconnectedMarksAndTruncatedInkRequireReview() {
        for (width in listOf(5f, 9f)) {
            fun expression(dots: Boolean) = sample { p ->
                p.strokeWidth = width
                p.strokeCap = Paint.Cap.ROUND
                drawText("8", 16f, 115f, p)
                drawLine(104f, 81f, 156f, 81f, p)
                if (dots) {
                    drawPoint(130f, 60f, p)
                    drawPoint(130f, 102f, p)
                } else drawLine(130f, 60f, 130f, 102f, p)
                drawText("2", 188f, 115f, p)
            }
            assertTrue(expression(true).requiresLayoutReview)
            assertFalse(expression(false).requiresLayoutReview)
        }
        assertTrue(sample { p -> drawRect(0f, 30f, 40f, 110f, p) }.requiresLayoutReview)
    }

    @Test fun overlappingRaisedInkRequiresReview() {
        // Synthetic 2²+3. The base extends under the exponent without touching it.
        val paths = listOf(
            intArrayOf(89,159, 96,144, 111,135, 129,132, 146,135, 158,146, 161,158, 155,174, 141,187, 92,229, 191,229),
            intArrayOf(167,87, 172,78, 182,73, 197,74, 206,80, 208,88, 204,97, 169,123, 221,123),
            intArrayOf(295,147, 295,215),
            intArrayOf(262,181, 328,181),
            intArrayOf(365,146, 379,136, 400,133, 418,140, 422,153, 416,167, 399,178, 385,180, 405,180, 421,187, 427,202, 421,218, 407,228, 384,228, 365,217)
        )
        InkReader(InstrumentationRegistry.getInstrumentation().targetContext).use { reader ->
            for (width in listOf(6f, 3f, 10f)) {
                for ((end, dx, dy) in listOf(
                    Triple(191, 0, 0), Triple(191, 33, 0), Triple(191, 0, 18), Triple(191, 15, 32),
                    Triple(250, 0, 0), Triple(243, -5, 0), Triple(250, 0, 18)
                )) {
                    paths.first()[paths.first().lastIndex - 1] = end
                    val image = Bitmap.createBitmap(656, 369, Bitmap.Config.ARGB_8888)
                    image.eraseColor(Color.WHITE)
                    val canvas = Canvas(image)
                    val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        strokeWidth = width
                        strokeCap = Paint.Cap.ROUND
                    }
                    for ((index, path) in paths.withIndex()) {
                        canvas.save()
                        if (index == 1) canvas.translate(dx.toFloat(), dy.toFloat())
                        for (i in 2 until path.size step 2) {
                            canvas.drawLine(path[i - 2].toFloat(), path[i - 1].toFloat(),
                                path[i].toFloat(), path[i + 1].toFloat(), pen)
                        }
                        canvas.restore()
                    }
                    val line = InkLine.crop(image, RectF(0f, 0f, 656f, 369f))
                    assertTrue("width=$width offset=($dx,$dy)", line.requiresLayoutReview)
                    if (dy == 0 || end == 250) {
                        val alternatives = reader.read(line, includeRaisedDigits = true).candidates
                        assertTrue("width=$width end=$end offset=($dx,$dy) $alternatives",
                            alternatives.any { it.replace(" ", "") == "2²+3" })
                        if (width == 6f && dx == 0 && dy == 0) {
                            assertEquals(listOf(alternatives.first()), reader.read(line).candidates)
                        }
                    }
                    image.recycle()
                    line.image.recycle()
                }
            }
        }
    }

    @Test fun overlappingBoxesKeepEachComponentsOwnPixels() {
        fun countInk(image: Bitmap): Int {
            val row = IntArray(image.width)
            var count = 0
            repeat(image.height) { y ->
                image.getPixels(row, 0, image.width, 0, y, image.width, 1)
                count += row.count { it != Color.WHITE }
            }
            return count
        }
        val line = sample { p ->
            drawRect(30f, 60f, 90f, 130f, p)
            drawRect(82f, 32f, 115f, 38f, p)
            drawRect(109f, 38f, 115f, 73f, p)
        }
        val upper = 33 * 6 + 6 * 35
        val lower = 60 * 70
        val expected = listOf(upper to "3", lower to "7").iterator()
        val result = line.raised!!.alternative(line.image, "7") { image ->
            val (count, digit) = expected.next()
            assertEquals(count, countInk(image))
            digit
        }
        assertEquals("7³", result)
        assertEquals(upper + lower, countInk(line.image))
        line.image.recycle()

        // Reject an interleaved row even if the components do not touch.
        val ambiguous = sample { p ->
            drawRect(30f, 84f, 94f, 130f, p)
            drawRect(88f, 60f, 94f, 87f, p)
            drawRect(76f, 32f, 110f, 38f, p)
            drawRect(76f, 38f, 82f, 73f, p)
        }
        assertTrue(ambiguous.requiresLayoutReview)
        assertNull(ambiguous.raised)
        ambiguous.image.recycle()
    }

    @Test fun raisedAlternativesNeedIndependentAgreement() {
        val parts = RaisedInk.separate(android.graphics.Rect(10, 50, 230, 140),
            android.graphics.Rect(10, 50, 70, 140), 70, android.graphics.Rect(65, 20, 92, 48), 110)!!
        val image = Bitmap.createBitmap(240, 155, Bitmap.Config.ARGB_8888)
        fun candidate(primary: String, top: String, base: String): String? {
            val answers = listOf(top, base).iterator()
            return parts.alternative(image, primary) { answers.next() }
        }
        assertEquals("7³+4", candidate("73+4", "3", "7 +4"))
        assertEquals("7³+4", candidate("7+4", "3", "7+4"))
        assertNull(candidate("73+4", "2", "7+4"))
        assertNull(candidate("7+4", "3", "1+4"))
        assertNull(candidate("7+4", "33", "7+4"))
        assertNull(candidate("7+4", "", "7+4"))
        assertNull(candidate("中文12", "1", "文12"))
        image.recycle()
    }

    @Test fun alignedDigitsStayDistinctFromLoweredDots() {
        fun sum(decimal: Boolean) = sample { p ->
            drawText("2", 10f, 115f, p)
            if (decimal) drawCircle(75f, 112f, 3f, p)
            drawText("2+3", 90f, 115f, p)
        }
        assertNull(sum(false).raised)
        assertNull(sum(true).raised)
        assertFalse(sum(false).requiresLayoutReview)
        assertTrue(sum(true).requiresLayoutReview)
        assertFalse(sample { p -> drawRect(1f, 1f, 599f, 154f, p) }.requiresLayoutReview)
    }

    @Test fun layout() {
        assertEquals(InkReadingIssue.EMPTY, failure { sample {} })
        assertEquals(InkReadingIssue.MULTIPLE_LINES, failure {
            sample { p ->
                drawRect(10f, 10f, 50f, 55f, p)
                drawRect(10f, 90f, 50f, 140f, p)
            }
        })
        assertTrue(sample { p ->
            drawRect(10f, 45f, 75f, 140f, p)
            drawRect(90f, 8f, 120f, 50f, p)
        }.requiresLayoutReview)
        assertFalse(sample { p -> drawText("22", 20f, 115f, p) }.requiresLayoutReview)
        assertTrue(sample { p ->
            drawText("22", 20f, 115f, p)
            drawText("33", 400f, 115f, p)
        }.requiresLayoutReview)
    }

    @Test fun preservesRepeatsSeparatedByBlank() {
        val logits = FloatBuffer.wrap(floatArrayOf(0f, 1f, 0f, 1f, 1f, 0f, 0f, 1f))
        assertEquals("22", InkReader.decode(logits, 4, listOf("2")))
    }

    private fun failure(block: () -> Unit): InkReadingIssue {
        try { block() } catch (e: InkReadingException) { return e.issue }
        error("Unexpected success")
    }
}
