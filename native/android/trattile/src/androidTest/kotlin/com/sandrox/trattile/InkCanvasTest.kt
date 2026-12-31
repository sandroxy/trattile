package com.sandrox.trattile

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.PixelCopy
import android.widget.FrameLayout
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos

class CanvasActivity : Activity()

@RunWith(AndroidJUnit4::class)
class InkCanvasTest {
    private val page = InkPage("slide/3", "sample", 1920, 1080)
    private lateinit var editor: InkCanvas
    private lateinit var root: FrameLayout

    private fun editing(block: () -> Unit) {
        ActivityScenario.launch(CanvasActivity::class.java).use { scenario ->
            scenario.onActivity {
                root = FrameLayout(it)
                editor = InkCanvas(it, page)
                root.addView(editor, 960, 540)
                it.setContentView(root)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            block()
        }
    }

    private fun ui(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun complete(action: ((Result<InkSnapshot>) -> Unit) -> Unit): InkSnapshot {
        val latch = CountDownLatch(1)
        var response: Result<InkSnapshot>? = null
        ui {
            action {
                assertNull(response)
                response = it
                latch.countDown()
            }
        }
        assertTrue("Missing completion", latch.await(6, TimeUnit.SECONDS))
        return response!!.getOrThrow()
    }

    private var began = 0L
    private var elapsed = 0L

    private fun touch(action: Int, x: Float, y: Float) {
        if (action == MotionEvent.ACTION_DOWN) {
            began = SystemClock.uptimeMillis() - 32
            elapsed = 0
        } else elapsed += 16
        val event = MotionEvent.obtain(began, began + elapsed, action, x, y, 0)
        try {
            assertTrue(editor.dispatchTouchEvent(event))
        } finally {
            event.recycle()
        }
    }

    private fun line(x: Float, y: Float, endX: Float = x + 80, endY: Float = y) {
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_MOVE, (x + endX) / 2, (y + endY) / 2)
        touch(MotionEvent.ACTION_UP, endX, endY)
    }

    @Test fun pointerHoverIsOptInAndDoesNotCancelContact() = editing {
        ui {
            val pointer = InkPointer(root.context, page)
            root.addView(pointer, 480, 480)
            pointer.layout(0, 0, 480, 480)
            val pixels = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
            fun visible(x: Int): Boolean {
                pixels.eraseColor(0)
                pointer.draw(Canvas(pixels))
                return Color.alpha(pixels.getPixel(x, 220)) > 0
            }
            fun send(action: Int, x: Float, type: Int = MotionEvent.TOOL_TYPE_STYLUS, accepted: Boolean = true) {
                val properties = MotionEvent.PointerProperties().apply { id = 0; toolType = type }
                val point = MotionEvent.PointerCoords().apply { this.x = x; y = 220f }
                val source = when (type) {
                    MotionEvent.TOOL_TYPE_FINGER -> android.view.InputDevice.SOURCE_TOUCHSCREEN
                    MotionEvent.TOOL_TYPE_MOUSE -> android.view.InputDevice.SOURCE_MOUSE
                    else -> android.view.InputDevice.SOURCE_STYLUS
                }
                val event = MotionEvent.obtain(10L, 15L, action, 1, arrayOf(properties), arrayOf(point),
                    0, 0, 1f, 1f, 0, 0, source, 0)
                try {
                    when (action) {
                        MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP -> assertEquals(accepted, pointer.dispatchTouchEvent(event))
                        else -> pointer.dispatchGenericMotionEvent(event)
                    }
                } finally { event.recycle() }
            }
            assertFalse(pointer.allowsStylusHover)
            assertFalse(pointer.stylusOnly)
            for (mode in listOf(InkPointer.Mode.LASER, InkPointer.Mode.SPOTLIGHT)) {
                pointer.mode = mode
                val laser = mode == InkPointer.Mode.LASER
                fun checkLeft() {
                    assertEquals(laser, visible(120))
                    assertEquals(!laser, visible(340))
                }
                fun checkEmpty() {
                    assertFalse(visible(120))
                    assertFalse(visible(340))
                }
                send(MotionEvent.ACTION_HOVER_ENTER, 120f)
                send(MotionEvent.ACTION_HOVER_MOVE, 340f)
                checkEmpty()
                pointer.stylusOnly = true
                send(MotionEvent.ACTION_DOWN, 120f)
                checkLeft()
                send(MotionEvent.ACTION_UP, 120f)
                send(MotionEvent.ACTION_HOVER_MOVE, 120f)
                checkEmpty()
                pointer.allowsStylusHover = true
                checkEmpty()
                send(MotionEvent.ACTION_HOVER_ENTER, 120f, MotionEvent.TOOL_TYPE_MOUSE)
                checkEmpty()
                send(MotionEvent.ACTION_HOVER_MOVE, 120f)
                checkLeft()
                send(MotionEvent.ACTION_DOWN, 340f, MotionEvent.TOOL_TYPE_FINGER, accepted = false)
                checkLeft()
                send(MotionEvent.ACTION_HOVER_MOVE, 340f)
                assertEquals(laser, visible(340))
                send(MotionEvent.ACTION_HOVER_EXIT, 340f)
                checkEmpty()
                send(MotionEvent.ACTION_HOVER_ENTER, 120f)
                checkLeft()
                pointer.allowsStylusHover = false
                checkEmpty()
                pointer.allowsStylusHover = true
                pointer.stylusOnly = false
                send(MotionEvent.ACTION_HOVER_MOVE, 340f)
                send(MotionEvent.ACTION_DOWN, 120f, MotionEvent.TOOL_TYPE_FINGER)
                send(MotionEvent.ACTION_HOVER_MOVE, 340f)
                pointer.allowsStylusHover = false
                checkLeft()
                send(MotionEvent.ACTION_UP, 120f, MotionEvent.TOOL_TYPE_FINGER)
                checkEmpty()
            }
            pointer.allowsStylusHover = true
            send(MotionEvent.ACTION_HOVER_ENTER, 120f)
            pointer.mode = InkPointer.Mode.FADING
            send(MotionEvent.ACTION_HOVER_MOVE, 120f)
            assertFalse(visible(120))
            assertFalse(visible(340))
            send(MotionEvent.ACTION_DOWN, 120f)
            send(MotionEvent.ACTION_UP, 120f)
            pointer.allowsStylusHover = false
            assertTrue(visible(120))
            pointer.clear()
            assertFalse(visible(120))
        }
    }

    @Test fun laserAndFadingInkAreTemporaryAndIndependent() = editing {
        lateinit var pointer: InkPointer
        val image = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888)
        fun ink(x: Int, y: Int): Int {
            image.eraseColor(0)
            pointer.draw(Canvas(image))
            return Color.alpha(image.getPixel(x, y))
        }
        fun send(action: Int, x: Float, y: Float = 220f): Boolean {
            val event = MotionEvent.obtain(10L, 15L, action, x, y, 0)
            return try { pointer.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        ui {
            pointer = InkPointer(root.context, page)
            root.addView(pointer, 480, 480)
            pointer.layout(0, 0, 480, 480)
            assertFalse(send(MotionEvent.ACTION_DOWN, 12f, 15f))
            pointer.stylusOnly = true
            assertFalse(send(MotionEvent.ACTION_DOWN, 120f))
            pointer.stylusOnly = false
            assertTrue(send(MotionEvent.ACTION_DOWN, 120f))
            assertEquals(255, ink(120, 220))
            send(MotionEvent.ACTION_MOVE, 330f)
            assertEquals(0, ink(120, 220))
            send(MotionEvent.ACTION_UP, 330f)
            assertEquals(0, ink(330, 220))
            pointer.mode = InkPointer.Mode.SPOTLIGHT
            send(MotionEvent.ACTION_DOWN, 120f)
            assertEquals(0, ink(120, 220))
            assertTrue(ink(310, 220) > 100)
            send(MotionEvent.ACTION_MOVE, 310f)
            assertEquals(0, ink(310, 220))
            assertTrue(ink(120, 220) > 100)
            assertEquals(0, ink(310, 30))
            send(MotionEvent.ACTION_UP, 120f)
            assertEquals(0, ink(310, 220))
            pointer.mode = InkPointer.Mode.FADING
            pointer.holdMillis = 0
            send(MotionEvent.ACTION_DOWN, 100f)
            send(MotionEvent.ACTION_UP, 340f)
            assertTrue(ink(220, 220) > 0)
        }
        SystemClock.sleep(650)
        ui {
            assertEquals(0, ink(220, 220))
            send(MotionEvent.ACTION_DOWN, 220f)
            send(MotionEvent.ACTION_CANCEL, 220f)
            assertEquals(0, ink(220, 220))
            send(MotionEvent.ACTION_DOWN, 220f)
            send(MotionEvent.ACTION_UP, 220f)
            assertTrue(ink(220, 220) > 0)
            root.removeView(pointer)
            assertEquals(0, ink(220, 220))
            assertFalse(editor.state.canUndo)
        }
        assertEquals(0, complete(editor::finish).strokeCount)
    }

    @Test fun replayStepsRangesLoopsAndDetachment() = editing {
        ui {
            val empty = InkReplay(root.context, editor.committed)
            assertFalse(empty.play())
            line(100f, 180f)
            line(110f, 240f)
            val replay = InkReplay(root.context, editor.committed)
            assertFalse(replay.play())
            root.addView(replay, 960, 540)
            assertEquals(480L, replay.durationMillis)
            replay.stepForward()
            assertEquals(1, replay.completedStrokes)
            assertEquals(160L, replay.positionMillis)
            replay.stepForward()
            assertEquals(2, replay.completedStrokes)
            replay.stepBackward()
            assertEquals(160L, replay.positionMillis)
            replay.setRange(75, 370)
            assertThrows(IllegalArgumentException::class.java) { replay.speed = Double.NaN }
            assertThrows(IllegalArgumentException::class.java) { replay.seekTo(371) }
            assertThrows(IllegalArgumentException::class.java) { replay.setRange(99, 99) }
            replay.speed = 0.5
            replay.stepForward()
            assertEquals(160L, replay.positionMillis)
            replay.stepBackward()
            assertEquals(75L, replay.positionMillis)
            assertTrue(replay.play())
            replay.advance(400)
            assertFalse(replay.isPlaying)
            assertEquals(370L, replay.positionMillis)
            replay.isLooping = true
            assertTrue(replay.play())
            assertEquals(75L, replay.positionMillis)
            replay.advance(384)
            assertEquals(89L, replay.positionMillis)
            root.removeView(replay)
            assertFalse(replay.isPlaying)
            replay.advance(111)
            assertEquals(89L, replay.positionMillis)
            replay.resetRange()
            assertEquals(480L, replay.endMillis)
            assertEquals(2L, editor.committed.revision)
        }
    }

    @Test fun regionFollowsVisibleInkAndRejectsInvalidCoordinates() = editing {
        ui {
            val pen = InkTool.Pen(16f, kind = InkBrush.MONOLINE)
            val batch = androidx.ink.strokes.MutableStrokeInputBatch()
            for (i in 0..200) batch.add(androidx.ink.brush.InputToolType.TOUCH, 100f + i, 100f, i.toLong())
            val mark = InkMark(androidx.ink.strokes.Stroke(pen.brush(), batch), pen.kind)
            val cut = Sweep(listOf(floatArrayOf(175f, 65f, 225f, 65f, 225f, 135f, 175f, 135f)))
            val moved = mark.erase(cut, EraserMode.PARTIAL)!!.moved(100f, 100f)
            val snapshot = InkSnapshot(page, 1, listOf(moved, mark.moved(0f, 200f)))
            val tile = snapshot.renderRegion(RectF(100f, 100f, 450f, 250f))
            assertEquals(1400, tile.width)
            assertEquals(Color.WHITE, tile.getPixel(200, 0))
            assertNotEquals(Color.WHITE, tile.getPixel(600, 400))
            assertEquals(Color.WHITE, tile.getPixel(800, 400))
            assertNotEquals(Color.WHITE, tile.getPixel(1000, 400))
            assertEquals(Color.WHITE, tile.getPixel(600, 599))
            assertEquals(1536, snapshot.renderRegion(snapshot.pageRect()).width)
            for (x in listOf(-1f, Float.NaN, 450f, 900f)) {
                try {
                    snapshot.renderRegion(RectF(x, 100f, 450f, 250f))
                    fail("Expected invalid output")
                } catch (_: InkException) {}
            }
        }
    }

    @Test fun replayReusesTheMaskAcrossLongAndDenseMarks() = editing {
        ui {
            val pen = InkTool.Pen(16f, kind = InkBrush.MONOLINE)
            val samples = androidx.ink.strokes.MutableStrokeInputBatch()
            for (i in 0..5000) samples.add(androidx.ink.brush.InputToolType.TOUCH, 100f + i / 4f, 100f, i.toLong())
            val first = InkMark(androidx.ink.strokes.Stroke(pen.brush(), samples), pen.kind)
            val marks = List(128) { i -> first.moved((i % 2) * 100f, i * 7f) }
            val snapshot = InkSnapshot(page, 1, marks)
            val replay = InkReplay(root.context, snapshot)
            replay.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            replay.layout(0, 0, 960, 540)
            val frame = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
            fun draw(position: Long) {
                frame.eraseColor(0)
                replay.seekTo(position)
                replay.draw(Canvas(frame))
            }
            draw(replay.durationMillis - 2500)
            assertNotEquals(0, frame.getPixel(300, 495))
            assertEquals(0, frame.getPixel(680, 497))
            draw(4000)
            assertNotEquals(0, frame.getPixel(500, 50))
            assertEquals(0, frame.getPixel(300, 495))
            draw(400)
            assertEquals(0, frame.getPixel(500, 50))
            draw(replay.durationMillis)
            assertTrue(frame.sameAs(snapshot.render(960, 540)))
        }
    }

    @Test fun replayRendersProgressivelyAndSeeksWithoutExposingCuts() = editing {
        ui {
            editor.tool = InkTool.Pen(28f, kind = InkBrush.MONOLINE)
            line(100f, 180f, 660f, 180f)
            editor.tool = InkTool.Eraser(100f, EraserMode.PARTIAL)
            line(240f, 110f, 240f, 255f)
            editor.tool = InkTool.Pen(28f, kind = InkBrush.MONOLINE)
            line(100f, 340f, 660f, 340f)
            val original = editor.committed
            val snapshot = InkSnapshot.restore(page, original.draft())
            val replay = InkReplay(root.context, snapshot)
            replay.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            replay.layout(0, 0, 960, 540)
            val frame = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
            fun show(millis: Long) {
                replay.seekTo(millis)
                frame.eraseColor(0)
                replay.draw(Canvas(frame))
                assertEquals(0, frame.getPixel(240, 180))
            }
            show(90)
            assertEquals(0, frame.getPixel(420, 180))
            show(160)
            assertNotEquals(0, frame.getPixel(420, 180))
            show(400)
            assertNotEquals(0, frame.getPixel(250, 340))
            assertEquals(0, frame.getPixel(560, 340))
            show(470)
            assertNotEquals(0, frame.getPixel(560, 340))
            show(350)
            assertEquals(0, frame.getPixel(560, 340))
            show(480)
            assertTrue(frame.sameAs(original.render(960, 540)))
            show(0)
            assertEquals(0, frame.getPixel(420, 180))
            assertSame(original, editor.committed)
        }
    }

    @Test fun immediateFinishIndependentHistoryAndRestore() = editing {
        val pair = complete { done ->
            line(100f, 90f)
            line(720f, 135f)
            assertFalse(editor.state.isSettling)
            editor.finish(done)
        }
        assertEquals(2, pair.strokeCount)
        assertEquals(2L, pair.revision)
        val first = complete(editor::undo)
        assertEquals(1, first.strokeCount)
        assertTrue(first.inkBounds!!.right < 420f)
        assertEquals(2, complete(editor::redo).strokeCount)
        assertEquals(0, complete(editor::clear).strokeCount)
        assertEquals(2, complete(editor::undo).strokeCount)
        val data = pair.draft()
        val restored = InkSnapshot.restore(page, data)
        assertEquals(pair.inkBounds, restored.inkBounds)
        assertTrue(pair.render(480, 270).sameAs(restored.render(480, 270)))
        expect(InkFailure.WRONG_PAGE) { InkSnapshot.restore(page.copy(id = "slide/4"), data) }
        expect(InkFailure.WRONG_PAGE) { InkSnapshot.restore(page.copy(contentRevision = "new"), data) }
        expect(InkFailure.INVALID_DRAFT) { InkSnapshot.restore(page, data.copyOf(data.size - 3)) }
        data[data.lastIndex] = data.last().inc()
        expect(InkFailure.INVALID_DRAFT) { InkSnapshot.restore(page, data) }
    }

    @Test fun contactAndCancellationDoNotDeliverStaleInk() = editing {
        ui {
            touch(MotionEvent.ACTION_DOWN, 40f, 80f)
            editor.finish { assertEquals(InkFailure.ACTIVE_INPUT, (it.exceptionOrNull() as InkException).reason) }
            touch(MotionEvent.ACTION_CANCEL, 40f, 80f)
        }
        assertEquals(0, complete(editor::finish).strokeCount)
        ui {
            line(100f, 90f)
            touch(MotionEvent.ACTION_DOWN, 75f, 75f)
            root.removeView(editor)
            assertFalse(editor.state.isDrawing)
            root.addView(editor, 960, 540)
            editor.finish { assertEquals(1, it.getOrThrow().strokeCount) }
        }
    }

    @Test fun interruptedGestureRequiresExplicitResumeAndKeepsBothHistoryStacks() = editing {
        ui {
            line(100f, 90f)
            line(100f, 150f)
            editor.undo { it.getOrThrow() }
            val saved = editor.committed
            val notifications = mutableListOf<InkState>()
            editor.onStateChange = { notifications += it }
            touch(MotionEvent.ACTION_DOWN, 50f, 60f)
            touch(MotionEvent.ACTION_MOVE, 100000f, 60f)
            assertEquals(InkCanvas.InputIssue.INVALID_SAMPLE, editor.lastInputIssue)
            assertTrue(notifications.last().interrupted)
            assertFalse(editor.state.isDrawing)
            var rejected = 0
            for (command in listOf(editor::finish, editor::undo, editor::redo, editor::clear)) {
                command {
                    assertEquals(InkFailure.INTERRUPTED, (it.exceptionOrNull() as InkException).reason)
                    rejected++
                }
            }
            assertEquals(4, rejected)
            assertSame(saved, editor.committed)
            editor.resumeInput()
            val count = notifications.size
            editor.resumeInput()
            assertEquals(count, notifications.size)
            assertFalse(notifications.last().interrupted)
            assertSame(saved, editor.committed)
            assertTrue(editor.state.canRedo && editor.state.canUndo)
            editor.redo { assertEquals(2, it.getOrThrow().strokeCount) }
            line(100f, 260f)
            assertEquals(3, editor.committed.strokeCount)
        }
    }

    @Test fun signatureResumeDoesNotFinishOrClearEarlierInk() = editing {
        lateinit var pad: SignaturePad
        ui {
            pad = SignaturePad(root.context, page)
            pad.onFinish = { fail("Resuming must not deliver a signature") }
            root.removeView(editor)
            editor = pad.canvas
            root.addView(pad)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        ui {
            val x = editor.width / 2f
            val y = editor.height / 2f
            line(x, y)
            touch(MotionEvent.ACTION_DOWN, x, y)
            touch(MotionEvent.ACTION_MOVE, Float.NaN, y)
            assertTrue(editor.state.interrupted)
            val resume = (0 until pad.childCount).map(pad::getChildAt)
                .filterIsInstance<android.widget.Button>().single { it.isShown }
            assertTrue(resume.performClick())
            assertFalse(editor.state.interrupted)
            assertFalse(resume.isShown)
            editor.undo { assertEquals(0, it.getOrThrow().strokeCount) }
        }
    }

    @Test fun dotAlignmentCropAndReattachment() = editing {
        val dot = complete { done ->
            touch(MotionEvent.ACTION_DOWN, 720f, 135f)
            touch(MotionEvent.ACTION_UP, 720f, 135f)
            editor.finish(done)
        }
        assertEquals(1, dot.strokeCount)
        assertTrue(abs(dot.inkBounds!!.centerX() - 1440) < 1)
        assertTrue(abs(dot.inkBounds!!.centerY() - 270) < 1)
        val png = dot.png(480, 180, InkCrop.INK, 12)
        val image = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertTrue(image.getPixel(240, 90) ushr 24 > 0)
        assertEquals(0, image.getPixel(0, 0))
        assertEquals(0, image.getPixel(240, 9))
        ui {
            root.removeView(editor)
            root.addView(editor, 960, 540)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        assertEquals(2, complete { line(100f, 180f); editor.finish(it) }.strokeCount)
    }

    @Test fun oneEraserSweepIsOneEditAndMissDoesNotClearRedo() = editing {
        complete {
            line(100f, 90f)
            line(100f, 160f)
            editor.finish(it)
        }
        assertTrue("Expected a full sweep", editor.committed.inkBounds!!.width() > 140f)
        val erased = complete {
            editor.tool = InkTool.Eraser()
            line(140f, 50f, 140f, 210f)
            editor.finish(it)
        }
        assertEquals(0, erased.strokeCount)
        assertEquals(2, complete(editor::undo).strokeCount)
        complete { line(500f, 320f); editor.finish(it) }
        assertEquals(0, complete(editor::redo).strokeCount)
    }

    @Test fun equalTimestampsPreserveGeometryAndHistory() = editing {
        val sample = complete { done ->
            val t = SystemClock.uptimeMillis()
            fun send(action: Int, x: Float) {
                val event = MotionEvent.obtain(t, t, action, x, 150f, 0)
                editor.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 100f)
            send(MotionEvent.ACTION_MOVE, 150f)
            send(MotionEvent.ACTION_UP, 200f)
            editor.finish(done)
        }
        assertTrue(sample.inkBounds!!.width() > 160f)
        assertEquals(3, sample.strokes.single().inputs.size)
        assertEquals(0, complete(editor::undo).strokeCount)
    }

    @androidx.annotation.RequiresApi(29)
    private fun checkWindow(inspect: (Bitmap) -> Unit) {
        val frame = CountDownLatch(1)
        ui {
            assertTrue(editor.isHardwareAccelerated)
            root.setBackgroundColor(Color.WHITE)
            editor.viewTreeObserver.registerFrameCommitCallback { frame.countDown() }
            editor.invalidate()
        }
        assertTrue("No committed frame", frame.await(5, TimeUnit.SECONDS))
        val copied = CountDownLatch(1)
        val image = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        var status = -1
        ui {
            val origin = IntArray(2)
            editor.getLocationInWindow(origin)
            val source = Rect(0, 0, 960, 540).apply { offset(origin[0], origin[1]) }
            PixelCopy.request((editor.context as Activity).window, source, image, {
                status = it
                copied.countDown()
            }, Handler(Looper.getMainLooper()))
        }
        assertTrue("No window pixels", copied.await(5, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, status)
        try { inspect(image) } finally { image.recycle() }
    }

    @SdkSuppress(minSdkVersion = 29)
    @Test fun hardwareShadingCutPreservesTheUnderlyingStrokeAfterReopening() = editing {
        val mark = shadingLoop(29, 450, 525f)
        val cut = mark.erase(eraserTap(840f, 377f), EraserMode.PARTIAL)!!
        val dot = androidx.ink.strokes.MutableStrokeInputBatch().apply {
            add(androidx.ink.brush.InputToolType.STYLUS, 840f, 377f, 0L)
        }
        val pen = InkTool.Pen(28f, Color.GREEN, InkBrush.MONOLINE)
        val bottom = InkMark(androidx.ink.strokes.Stroke(pen.brush(), dot), pen.kind)
        val reopened = InkSnapshot.restore(page, InkSnapshot(page, 2, listOf(bottom, cut)).draft())
        ui {
            root.removeView(editor)
            editor = InkCanvas(root.context, reopened)
            root.addView(editor, 960, 540)
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        checkWindow { image ->
            val under = image.getPixel(420, 188)
            assertTrue(Color.green(under) > 240 && Color.red(under) < 15 && Color.blue(under) < 15)
            assertEquals(Color.WHITE, image.getPixel(432, 190))
            assertTrue((255..270).any { Color.red(image.getPixel(230, it)) < 180 })
        }
    }

    // A Bitmap-backed Canvas alone cannot detect GPU artifacts in the displayed stroke.
    @SdkSuppress(minSdkVersion = 29)
    @Test fun hardwareCanvasKeepsTheSpaceBelowACurveClearAfterLiftAndReopen() = editing {
        fun checkFrame() = checkWindow { image ->
            // At the middle of the stroke the crest is near y=90. No stroke crosses y=220.
            for (x in 410..550 step 2) {
                assertTrue("Missing curve at x=$x", (70..150).any { Color.red(image.getPixel(x, it)) < 128 })
                assertFalse("Spurious vertical ink at x=$x", (220..440).any { Color.red(image.getPixel(x, it)) < 128 })
            }
        }
        val saved = complete { done ->
            editor.tool = InkTool.Pen(16f)
            for (i in 0..80) {
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    80 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                touch(action, 80f + i * 10, 270f + 180f * cos(i * Math.PI / 40).toFloat())
            }
            editor.finish(done)
        }
        checkFrame()
        val reopened = InkSnapshot.restore(page, saved.draft())
        ui {
            root.removeView(editor)
            editor = InkCanvas(root.context, reopened)
            root.addView(editor, 960, 540)
        }
        checkFrame()
        ui {
            repeat(48) { line(30f, 60f + 5 * it, 140f, 60f + 5 * it) }
            editor.tool = InkTool.Eraser(70f, EraserMode.PARTIAL)
            line(90f, 50f, 90f, 320f)
        }
        checkFrame()
        ui {
            assertEquals(android.view.View.LAYER_TYPE_HARDWARE, editor.getChildAt(0).layerType)
            // A transformed parent must draw the original paths, never scale a raster cache.
            root.scaleX = 1.5f
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(android.view.View.LAYER_TYPE_NONE, editor.getChildAt(0).layerType)
            root.scaleX = 1f
            editor.clear { assertEquals(0, it.getOrThrow().strokeCount) }
            root.viewTreeObserver.dispatchOnPreDraw()
            assertEquals(android.view.View.LAYER_TYPE_NONE, editor.getChildAt(0).layerType)
            editor.undo { assertEquals(49, it.getOrThrow().strokeCount) }
        }
        checkFrame()
        ui {
            val cached = editor.getChildAt(0)
            root.removeView(editor)
            assertEquals(android.view.View.LAYER_TYPE_NONE, cached.layerType)
            root.addView(editor, 960, 540)
        }
        checkFrame()
    }

    @Test fun stockBrushOutlinesMatchTheSoftwareRenderer() = editing {
        val renderer = CanvasStrokeRenderer.create()
        val scale = Matrix().apply { setScale(0.5f, 0.5f) }
        for (kind in InkBrush.entries.filterNot { it.shaped }) {
            val snapshot = complete { done ->
                editor.tool = InkTool.Pen(28f, 0x993452bc.toInt(), kind)
                line(90f, 120f, 780f, 360f)
                editor.finish(done)
            }
            val reference = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
            val output = snapshot.render(960, 540)
            try {
                val canvas = Canvas(reference).apply { concat(scale) }
                renderer.draw(canvas, snapshot.strokes.single().stroke, scale)
                assertTrue("Unexpected outline or color for $kind", output.sameAs(reference))
            } finally {
                reference.recycle()
                output.recycle()
            }
            complete(editor::clear)
        }
    }

    @Test fun batchedMovesAndSystemCancellationRespectInputPolicy() = editing {
        ui {
            editor.stylusOnly = true
            val now = SystemClock.uptimeMillis()
            val finger = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 200f, 100f, 0)
            assertFalse(editor.dispatchTouchEvent(finger))
            finger.recycle()
            editor.stylusOnly = false
            touch(MotionEvent.ACTION_DOWN, 120f, 30f)
            val history = MotionEvent.obtain(began, began + 6, MotionEvent.ACTION_MOVE, 170f, 80f, 0)
            history.addBatch(began + 12, 270f, 100f, 1f, 1f, 0)
            editor.dispatchTouchEvent(history)
            history.recycle()
            touch(MotionEvent.ACTION_UP, 300f, 130f)
        }
        val confirmed = complete(editor::finish)
        assertEquals(4, confirmed.strokes.single().inputs.size)
        ui {
            touch(MotionEvent.ACTION_DOWN, 60f, 60f)
            touch(MotionEvent.ACTION_MOVE, 135f, 70f)
            touch(MotionEvent.ACTION_CANCEL, 220f, 180f)
        }
        assertSame(confirmed, complete(editor::finish))
    }

    @Test fun historyHasABoundedDepthAndBranchingDoesNotMutateOutput() = editing {
        val saved = complete { done ->
            repeat(80) { i -> line(50f + i * 8, 120f) }
            editor.finish(done)
        }
        ui {
            repeat(70) { editor.undo { it.getOrThrow() } }
            assertEquals(16, editor.committed.strokeCount)
            assertFalse(editor.state.canUndo)
            assertTrue(editor.state.canRedo)
            line(80f, 220f)
            assertFalse(editor.state.canRedo)
            assertEquals(17, editor.committed.strokeCount)
        }
        assertEquals(80, saved.strokeCount)
        val draft = saved.draft()
        assertTrue(saved.render(960, 540).sameAs(InkSnapshot.restore(page, draft).render(960, 540)))
    }

    @Test fun repeatedPageChanges() = editing {
        repeat(12) { index ->
            val snapshot = complete {
                line(100f, 90f)
                editor.finish(it)
            }
            assertEquals(1, snapshot.strokeCount)
            ui {
                root.removeView(editor)
                editor = InkCanvas(root.context, page.copy(id = "page-$index"))
                root.addView(editor, 960, 540)
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }

    @Test fun emptyPageAndBadDimensions() {
        val empty = InkSnapshot(page)
        assertNull(empty.inkBounds)
        assertEquals(0, empty.render(4, 4).getPixel(2, 2))
        expect(InkFailure.NO_INK) { empty.render(10, 10, InkCrop.INK) }
        expect(InkFailure.INVALID_OUTPUT) { empty.render(8000, 8000) }
        expect(InkFailure.INVALID_OUTPUT) { empty.render(100, 100, padding = 50) }
    }

    @Test fun partialEraserPreservesTransparencyAndHistoryAcrossReopen() = editing {
        val original = complete {
            editor.tool = InkTool.Pen(28f, kind = InkBrush.MONOLINE)
            line(100f, 180f, 660f, 180f)
            editor.finish(it)
        }
        val cut = complete {
            editor.tool = InkTool.Eraser(100f, EraserMode.PARTIAL)
            line(240f, 110f, 240f, 255f)
            editor.finish(it)
        }
        assertEquals(1, cut.strokeCount)
        assertEquals(2L, cut.revision)
        val image = cut.render(960, 540)
        assertEquals(0, image.getPixel(240, 180))
        assertTrue(image.getPixel(420, 180) ushr 24 > 0)
        assertTrue(original.render(960, 540).getPixel(240, 180) ushr 24 > 0)
        val restored = InkSnapshot.restore(page, cut.draft())
        assertTrue(image.sameAs(restored.render(960, 540)))
        val miss = complete {
            editor.tool = InkTool.Eraser(20f)
            line(240f, 160f, 240f, 200f)
            editor.finish(it)
        }
        assertSame(cut, miss)
        assertTrue(complete(editor::undo).render(960, 540).sameAs(original.render(960, 540)))
        assertTrue(complete(editor::redo).render(960, 540).sameAs(image))
        val shortened = complete {
            editor.tool = InkTool.Eraser(90f, EraserMode.PARTIAL)
            line(60f, 180f, 300f, 180f)
            editor.finish(it)
        }
        assertTrue(shortened.inkBounds!!.left > 600f)
        assertTrue(shortened.render(600, 240, InkCrop.INK).sameAs(
            InkSnapshot.restore(page, shortened.draft()).render(600, 240, InkCrop.INK)))
        val empty = complete {
            line(80f, 180f, 740f, 180f)
            editor.finish(it)
        }
        assertNull(empty.inkBounds)
        assertEquals(0, empty.strokeCount)
    }

    @Test fun denseStylusErasersRespectVisibleInkAndHistory() = editing {
        val eraser = InkTool.Eraser(52f, EraserMode.PARTIAL)
        fun trace(count: Int, button: Boolean = false, point: (Int) -> Pair<Float, Float>) {
            val start = SystemClock.uptimeMillis()
            val pen = MotionEvent.PointerProperties().apply {
                id = 1
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
            for (i in 0..count) {
                val pos = point(i)
                val coordinates = MotionEvent.PointerCoords().apply {
                    x = pos.first
                    y = pos.second
                    pressure = if (i == count) 0f else 0.5f + 0.4f * cos(i * 0.06f)
                }
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    count -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val event = MotionEvent.obtain(start, start + i * 4L, action, 1,
                    arrayOf(pen), arrayOf(coordinates), 0,
                    if (button && i < count) MotionEvent.BUTTON_STYLUS_PRIMARY else 0,
                    1f, 1f, 0, 0, android.view.InputDevice.SOURCE_STYLUS, 0)
                try { assertTrue(editor.dispatchTouchEvent(event)) } finally { event.recycle() }
                assertNull(editor.lastInputIssue)
            }
        }

        for (kind in listOf(InkBrush.NIB, InkBrush.SHADING, InkBrush.MONOLINE)) {
            val before = complete { done ->
                editor.tool = InkTool.Pen(18f, kind = kind)
                for (row in 1..5) trace(320) { i ->
                    (80.5f + 1.8f * i) to (row * 80f + 1.4f * cos(i * 0.1f))
                }
                editor.shortcutEraser = eraser
                trace(76, true) { i -> (225.5f + 1.7f * cos(i * 0.17f)) to (40f + i) }
                editor.finish(done)
            }
            assertEquals(5, before.strokeCount)
            assertEquals(1, before.strokes[0].cuts.size)
            val cut = complete { done ->
                editor.tool = eraser
                trace(100) { i -> (345.5f + 1.2f * cos(i * 0.17f)) to (192f + i) }
                editor.finish(done)
            }
            assertEquals(before.revision + 1, cut.revision)
            val bitmap = cut.render(960, 540)
            assertEquals(0, bitmap.getPixel(226, 80))
            assertEquals(0, bitmap.getPixel(346, 240))
            assertTrue(bitmap.getPixel(395, 240) ushr 24 > 0)
            assertTrue(bitmap.sameAs(InkSnapshot.restore(page, cut.draft()).render(960, 540)))
            val removed = complete { done ->
                editor.tool = InkTool.Pen(18f, kind = kind)
                editor.shortcutEraser = InkTool.Eraser(24f)
                trace(60, true) { i -> 346f to (210f + i) }
                assertSame(cut, editor.committed)
                trace(60, true) { i -> 395f to (210f + i) }
                editor.tool = InkTool.Eraser(24f)
                trace(60) { i -> 290f to (50f + i) }
                editor.finish(done)
            }
            assertEquals(3, removed.strokeCount)
            assertEquals(4, complete(editor::undo).strokeCount)
            assertEquals(3, complete(editor::redo).strokeCount)
            complete(editor::clear)
        }
    }

    private fun shadingLoop(seed: Int, count: Int, y: Float, tight: Boolean = false): InkMark {
        val batch = androidx.ink.strokes.MutableStrokeInputBatch()
        val random = kotlin.random.Random(seed)
        val pen = InkTool.Pen(18f, 0x951746a0.toInt(), InkBrush.SHADING)
        val turn = seed % 7
        val jitter = if (tight) 0.002f else 0.1f
        for (i in 0..count) {
            val t = 2f * i / count
            val angle = (t - 1f) * 6.2831855f
            val x = if (tight) 840f + (5f + seed % 45) * kotlin.math.sin(angle * (1 + seed % 4))
                else if (t <= 1) 80f + t * 760f else 840f + 89f * kotlin.math.sin(angle)
            val dy = if (tight) (3f + seed % 45) * (cos(angle) - 1f)
                else if (t <= 1) 44f * kotlin.math.sin(18.849556f * t) else 74f * (cos(angle) - 1f)
            val force = if (i == count) 0f else random.nextInt(10, 779) / 4096f
            val tilt = (if (tight) 1.05f else 0.5f) + 0.38f * cos(t * 4.1f) + random.nextFloat() * 0.08f
            val rotation = when (turn) {
                0 -> if (tight) 0f else 1.75f
                1 -> random.nextFloat() * 6.28f
                else -> (2.2f + cos(turn * t) + random.nextFloat() * 0.03f)
            }
            batch.add(androidx.ink.brush.InputToolType.STYLUS, x + random.nextFloat() * jitter,
                y + dy + random.nextFloat() * jitter, i * 4L, pressure = force,
                tiltRadians = tilt, orientationRadians = rotation)
        }
        return InkMark(androidx.ink.strokes.Stroke(pen.brush(), batch), pen.kind)
    }

    private fun eraserTap(x: Float, y: Float, diameter: Float = 82f): Sweep {
        val batch = androidx.ink.strokes.MutableStrokeInputBatch()
        batch.add(androidx.ink.brush.InputToolType.STYLUS, x, y, 0L)
        return Sweep.outline(androidx.ink.strokes.Stroke(InkTool.Eraser(diameter).brush(), batch).shape)
    }

    @Test fun shadingTurnsSupportBothErasersAndKeepTheirGapsAfterMoving() {
        for ((seed, count) in listOf(62 to 445, 120 to 90, 29 to 450, 71 to 450, 323 to 450)) {
            val y = if (seed % 2 == 0) 1030f else 525f
            val tight = seed == 62 || seed == 120
            val mark = shadingLoop(seed, count, y, tight)
            val tap = if (tight) eraserTap(840f, y, 5f) else eraserTap(840f, y - 148f)
            assertNull(mark.erase(tap, EraserMode.STROKE))
            val cut = mark.erase(tap, EraserMode.PARTIAL)!!
            assertNotSame(mark, cut)
            assertSame(cut, cut.erase(tap, EraserMode.PARTIAL))
            assertFalse(cut.touches(tap.path))
            if (tight) continue
            assertTrue(cut.bounds.top > mark.bounds.top)
            val second = cut.erase(eraserTap(460f, y), EraserMode.PARTIAL)!!
            assertNotSame(cut, second)
            val moved = second.moved(50f, 20f)
            assertSame(moved, moved.erase(eraserTap(510f, y + 20f, 16f), EraserMode.STROKE))
            assertNull(moved.erase(eraserTap(890f, y + 20f), EraserMode.STROKE))
            assertNull(moved.erase(Sweep(listOf(floatArrayOf(0f, 0f, 1200f, 0f, 1200f, 1080f, 0f, 1080f))),
                EraserMode.PARTIAL))
        }
    }

    @Test fun shadingMasksOnlyAffectTheirOwnStroke() {
        val mark = shadingLoop(29, 450, 525f)
        val tap = eraserTap(840f, 377f)
        val cut = mark.erase(tap, EraserMode.PARTIAL)!!.moved(30f, 0f)
        val below = mark.moved(30f, 0f)
        val area = RectF(700f, 340f, 1040f, 560f)
        val single = InkSnapshot(page, 1, listOf(below)).renderRegion(area)
        val layered = InkSnapshot(page, 2, listOf(below, cut))
        val image = layered.renderRegion(area)
        val restored = InkSnapshot.restore(page, layered.draft())
        assertTrue(image.sameAs(restored.renderRegion(area)))
        assertNotEquals(Color.WHITE, single.getPixel(680, 148))
        assertEquals(single.getPixel(680, 148), image.getPixel(680, 148))
        assertNotEquals(single.getPixel(680, 740), image.getPixel(680, 740))
        assertFalse(restored.strokes.last().touches(eraserTap(870f, 377f, 12f).path))
    }

    @Test fun stationaryTipsAndRotatingShadingSurviveRepeatedCuts() {
        val sweep = Sweep(listOf(floatArrayOf(310f, 100f, 340f, 100f, 340f, 360f, 310f, 360f)))
        for (kind in listOf(InkBrush.NIB, InkBrush.SHADING)) {
            val pen = InkTool.Pen(18f, kind = kind)
            val batch = androidx.ink.strokes.MutableStrokeInputBatch()
            val random = kotlin.random.Random(65)
            for (i in 0..360) {
                // Pause over one location with tiny movements, varying pressure and rotation.
                val x = 65f + (if (i < 90) i else maxOf(90, i - 180)) * 2.9f
                val y = 230f + random.nextInt(4) * 0.125f
                batch.add(androidx.ink.brush.InputToolType.STYLUS, x, y, i * 4L,
                    pressure = 0.72f + 0.22f * cos(i * 0.13f), tiltRadians = 0.6f,
                    orientationRadians = random.nextFloat() * 6.28f)
            }
            val mark = InkMark(androidx.ink.strokes.Stroke(pen.brush(), batch), kind)
            val cut = mark.erase(sweep, EraserMode.PARTIAL)!!
            assertNotSame(mark, cut)
            assertSame(cut, cut.erase(sweep, EraserMode.STROKE))
            val snapshot = InkSnapshot(page, 1, listOf(cut))
            val result = snapshot.render(1920, 1080)
            for (x in 80..560) {
                if (x in 309..341) continue
                assertTrue("Missing $kind at $x", result.getPixel(x, 230) ushr 24 > 0)
            }
            assertEquals(0, result.getPixel(325, 230))
            assertTrue(result.sameAs(InkSnapshot.restore(page, snapshot.draft()).render(1920, 1080)))
        }
    }

    @Test fun stylusPressureChangesWidthEvenBelowTheStockBrushThreshold() {
        val stylus = android.view.InputDevice.SOURCE_STYLUS
        val touch = android.view.InputDevice.SOURCE_TOUCHSCREEN
        assertTrue(penAxisSource(stylus, stylus or touch))
        assertTrue(penAxisSource(stylus or touch, stylus))
        assertFalse(penAxisSource(stylus, touch))
        assertFalse(penAxisSource(stylus, android.view.InputDevice.SOURCE_MOUSE))

        fun trace(brush: InkBrush, advertised: Boolean): InkMark {
            val tool = InkTool.Pen(9f, kind = brush)
            val properties = MotionEvent.PointerProperties().apply {
                id = 1
                toolType = MotionEvent.TOOL_TYPE_STYLUS
            }
            lateinit var contact: InkContact
            for (i in 0..90) {
                val point = MotionEvent.PointerCoords().apply {
                    x = 50f + i * 6f
                    y = 120f
                    pressure = when (i) {
                        in 0..29, 90 -> 0f
                        in 30..59 -> 0.35f
                        else -> 0.75f
                    }
                }
                val action = when (i) {
                    0 -> MotionEvent.ACTION_DOWN
                    90 -> MotionEvent.ACTION_UP
                    else -> MotionEvent.ACTION_MOVE
                }
                val event = MotionEvent.obtain(0, i * 4L, action, 1, arrayOf(properties), arrayOf(point),
                    0, 0, 1f, 1f, 0, 0, stylus, 0)
                try {
                    if (i == 0) contact = InkContact(event, tool, Matrix(), null) {
                        advertised && it == MotionEvent.AXIS_PRESSURE
                    }
                    assertTrue(contact.append(event, 0, i == 90))
                } finally { event.recycle() }
            }
            val mark = InkMark(contact.stroke.toImmutable(), brush, pressureTip = contact.pressureTip)
            if (contact.pressureTip != null) {
                val preview = Bitmap.createBitmap(640, 240, Bitmap.Config.ARGB_8888)
                Canvas(preview).drawPath(contact.tip!!.path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    .apply { color = tool.argb })
                val final = InkSnapshot(InkPage("pressure", "a", 640, 240), 1, listOf(mark))
                assertTrue(preview.sameAs(final.render(640, 240)))
            }
            return mark
        }
        val surface = InkPage("pressure", "a", 640, 240)
        fun widths(mark: InkMark): List<Float> {
            val before = InkSnapshot(surface, 1, listOf(mark))
            val image = before.render(640, 240)
            val restored = InkSnapshot.restore(surface, before.draft())
            assertTrue(image.sameAs(restored.render(640, 240)))
            return listOf(140, 310, 490).map { x ->
                (80..160).sumOf { y -> image.getPixel(x, y) ushr 24 } / 255f
            }
        }
        val pen = trace(InkBrush.PEN, true)
        val (light, medium, heavy) = widths(pen)
        assertTrue(light > 0f && medium > light + 1f && heavy > medium + 1f)
        for (control in listOf(trace(InkBrush.PEN, false), trace(InkBrush.MONOLINE, true),
            InkMark(pen.stroke, InkBrush.PEN))) {
            assertNull(control.pressureTip)
            assertTrue(widths(control).all { abs(it - 9f) < 0.5f })
        }
        val sweep = Sweep(listOf(floatArrayOf(295f, 80f, 325f, 80f, 325f, 160f, 295f, 160f)))
        val cut = pen.erase(sweep, EraserMode.PARTIAL)!!.moved(0f, 8f)
        val after = widths(cut)
        assertEquals(0f, after[1])
        assertEquals(heavy, after[2], 0.3f)
    }

    @Test fun lightPressureHasRoomToVaryWithoutChangingOldRoundPenDrafts() {
        val pen = InkTool.Pen(9f, Color.BLACK, InkBrush.PEN)
        val batch = androidx.ink.strokes.MutableStrokeInputBatch()
        val pressures = listOf(0f, 0.05f, 0.12f, 0.18f, 0.36f, 1f)
        pressures.forEachIndexed { index, p ->
            repeat(5) { step ->
                val point = index * 5 + step
                batch.add(androidx.ink.brush.InputToolType.STYLUS, 10f + point * 10f, 30f, point * 5L, pressure = p)
            }
        }
        val stroke = androidx.ink.strokes.Stroke(pen.brush(), batch)
        val surface = InkPage("tip", "a", 300, 60)
        fun widths(profile: PressureTip): List<Float> {
            val mark = InkMark(stroke, pen.kind, pressureTip = profile)
            val before = InkSnapshot(surface, 1, listOf(mark))
            val after = InkSnapshot.restore(surface, before.draft())
            assertEquals(profile, after.strokes.single().pressureTip)
            val image = after.render(1200, 240)
            assertTrue(before.render(1200, 240).sameAs(image))
            return pressures.indices.map { i ->
                (0 until 240).sumOf { y -> Color.alpha(image.getPixel(120 + 200 * i, y)) } / (255f * 4)
            }
        }
        val linear = widths(PressureTip.LINEAR)
        pressures.forEachIndexed { i, p -> assertEquals(9f * (0.48f + 0.84f * p), linear[i], 0.45f) }
        val response = widths(PressureTip.RESPONSIVE)
        assertTrue(response.first() > 0f && response.zipWithNext().all { (a, b) -> a < b })
        assertTrue(response[3] - response[1] > 2f)
        assertTrue(response[4] - response[2] > 2.4f)
        assertEquals(linear.last(), response.last(), 0.1f)
    }

    @Test fun brushFamiliesAndSharedSweepRoundTrip() = editing {
        val output = complete {
            InkBrush.entries.forEachIndexed { i, kind ->
                editor.tool = InkTool.Pen(30f, 0x992076bb.toInt(), kind)
                val y = 60f + i * 80f
                line(70f, y, 655f, y)
            }
            editor.tool = InkTool.Eraser(75f, EraserMode.PARTIAL)
            line(200f, 10f, 200f, 510f)
            editor.finish(it)
        }
        assertEquals(InkBrush.entries.size + 1L, output.revision)
        val restored = InkSnapshot.restore(page, output.draft())
        assertEquals(InkBrush.entries.toList(), restored.strokes.map { it.kind })
        assertTrue(output.render(960, 540).sameAs(restored.render(960, 540)))
        assertTrue(complete(editor::undo).strokes.all { it.cuts.isEmpty() })
    }

    @Test fun firstFormatPenDraftStillOpens() {
        val bytes = java.io.ByteArrayOutputStream()
        with(java.io.DataOutputStream(bytes)) {
            writeInt(0x54524101)
            writeUTF(page.id)
            writeUTF(page.contentRevision)
            writeInt(page.width)
            writeInt(page.height)
            writeInt(1)
            writeInt(0xff002277.toInt())
            writeFloat(20f)
            writeByte(2)
            writeInt(2)
            repeat(2) {
                writeFloat(100f + it * 300f)
                writeFloat(200f)
                writeLong(it * 60L)
                writeFloat(0f)
                repeat(3) { writeFloat(-1f) }
            }
            writeInt(java.util.zip.CRC32().apply { update(bytes.toByteArray()) }.value.toInt())
        }
        val loaded = InkSnapshot.restore(page, bytes.toByteArray())
        assertEquals(InkBrush.PEN, loaded.strokes.single().kind)
        assertTrue(loaded.render(960, 540).getPixel(110, 100) ushr 24 > 0)
    }

    @Test fun shortcutsKeepCustomInkAndIndependentEraserSizes() = editing {
        ui {
            val custom = InkTool.Pen(22f, 0x8044aa57.toInt(), InkBrush.SHADING)
            editor.tool = custom
            editor.guide = InkGuide.RECTANGLE
            val palette = InkPalette(editor)
            palette.selectEraser(EraserMode.PARTIAL)
            editor.tool = InkTool.Eraser(11f, EraserMode.PARTIAL)
            palette.selectEraser(EraserMode.STROKE)
            assertEquals(InkTool.Eraser(), editor.tool)
            editor.tool = InkTool.Eraser(125f)
            palette.selectEraser(EraserMode.PARTIAL)
            assertEquals(InkTool.Eraser(11f, EraserMode.PARTIAL), editor.tool)
            palette.selectEraser(EraserMode.STROKE)
            assertEquals(InkTool.Eraser(125f), editor.tool)
            palette.selectPen()
            assertEquals(custom, editor.tool)
            assertEquals(InkGuide.FREEHAND, editor.guide)
            touch(MotionEvent.ACTION_DOWN, 100f, 90f)
            palette.selectEraser(EraserMode.STROKE)
            assertEquals(custom, editor.tool)
            touch(MotionEvent.ACTION_UP, 160f, 90f)
            assertEquals(1, editor.committed.strokeCount)
        }
    }

    @Test fun rulerPoseIsTemporaryAndOnlyInkIsExported() = editing {
        ui {
            editor.tool = InkTool.Pen(12f, kind = InkBrush.MONOLINE)
            editor.guide = InkGuide.RULER
            line(480f, 270f, 480f, 230f)
            assertFalse(editor.state.canUndo)
            touch(MotionEvent.ACTION_DOWN, 480f, 230f)
            touch(MotionEvent.ACTION_MOVE, 480f, 340f)
            touch(MotionEvent.ACTION_CANCEL, 480f, 340f)
            assertEquals(0, editor.committed.strokeCount)
            val unit = editor.resources.displayMetrics.density
            val edge = 230f - 16f * unit
            line(200f, edge, 700f, edge - 35)
            val first = editor.committed
            assertEquals(1, first.strokeCount)
            val bounds = first.inkBounds!!
            assertEquals(2 * edge - 6, bounds.centerY(), 2f)
            assertTrue(bounds.height() < 16)
            val image = first.render(960, 540)
            assertEquals(0, image.getPixel(480, 230))
            assertTrue(image.sameAs(InkSnapshot.restore(page, first.draft()).render(960, 540)))
            line(480f + 960f * 0.42f - unit * 16, 230f, 480f, 435f)
            assertSame(first, editor.committed)
            line(220f, 85f, 245f, 410f)
            assertEquals(2, editor.committed.strokeCount)
            val final = editor.committed.strokes.last().bounds
            assertTrue(final.width() < 16 && final.height() > 600)
            editor.undo { assertTrue(it.getOrThrow().render(960, 540).sameAs(image)) }
            editor.undo { assertEquals(0, it.getOrThrow().strokeCount) }
        }
    }

    @Test fun shapedMarksMoveWithTheirCutsAsOneEdit() = editing {
        val before = complete {
            editor.tool = InkTool.Pen(30f, kind = InkBrush.MONOLINE)
            editor.guide = InkGuide.LINE
            line(120f, 120f, 600f, 120f)
            editor.tool = InkTool.Eraser(80f, EraserMode.PARTIAL)
            line(280f, 70f, 280f, 155f)
            editor.finish(it)
        }
        val after = complete {
            editor.tool = InkTool.Pen()
            editor.guide = InkGuide.LASSO
            touch(MotionEvent.ACTION_DOWN, 60f, 60f)
            touch(MotionEvent.ACTION_MOVE, 660f, 60f)
            touch(MotionEvent.ACTION_MOVE, 660f, 175f)
            touch(MotionEvent.ACTION_MOVE, 60f, 175f)
            touch(MotionEvent.ACTION_UP, 60f, 60f)
            assertSame(before, editor.committed)
            line(170f, 120f, 200f, 300f)
            editor.finish(it)
        }
        assertEquals(3L, after.revision)
        val image = after.render(960, 540)
        assertEquals(0, image.getPixel(170, 120))
        assertEquals(0, image.getPixel(310, 300))
        assertTrue(image.getPixel(200, 300) ushr 24 > 0)
        assertTrue(image.sameAs(InkSnapshot.restore(page, after.draft()).render(960, 540)))
        assertTrue(before.render(960, 540).sameAs(complete(editor::undo).render(960, 540)))
        assertTrue(image.sameAs(complete(editor::redo).render(960, 540)))
        val shapes = complete {
            editor.guide = InkGuide.RECTANGLE
            line(80f, 60f, 280f, 235f)
            editor.guide = InkGuide.ELLIPSE
            line(340f, 60f, 540f, 260f)
            editor.finish(it)
        }
        assertEquals(3, shapes.strokeCount)
        assertTrue(shapes.render(960, 540).sameAs(InkSnapshot.restore(page, shapes.draft()).render(960, 540)))
    }

    @Test fun stylusTakesOverPalmAndTemporaryErasersPreserveThePen() = editing {
        ui {
            val pen = InkTool.Pen(40f, kind = InkBrush.MONOLINE)
            editor.tool = pen
            val now = SystemClock.uptimeMillis()
            var time = now
            fun send(action: Int, x: Float, y: Float, palm: Boolean = false, button: Boolean = false,
                     type: Int = MotionEvent.TOOL_TYPE_STYLUS) {
                val properties = Array(if (palm) 2 else 1) { i -> MotionEvent.PointerProperties().apply {
                    id = if (palm && i == 0) 0 else 1
                    toolType = if (id == 0) MotionEvent.TOOL_TYPE_FINGER else type
                } }
                val coords = Array(properties.size) { i -> MotionEvent.PointerCoords().apply {
                    this.x = if (properties[i].id == 0) 55f else x
                    this.y = if (properties[i].id == 0) 35f else y
                    pressure = 1f
                } }
                time += 16L
                val event = MotionEvent.obtain(now, time, action, properties.size, properties, coords, 0,
                    if (button) MotionEvent.BUTTON_STYLUS_PRIMARY else 0, 1f, 1f, 0, 0,
                    android.view.InputDevice.SOURCE_STYLUS, 0)
                try {
                    if (action == MotionEvent.ACTION_HOVER_MOVE || action == MotionEvent.ACTION_HOVER_EXIT)
                        assertTrue(editor.onHoverEvent(event))
                    else assertTrue(editor.dispatchTouchEvent(event))
                } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_HOVER_MOVE, 300f, 200f)
            send(MotionEvent.ACTION_HOVER_EXIT, 300f, 200f)
            assertEquals(0, editor.committed.strokeCount)
            touch(MotionEvent.ACTION_DOWN, 55f, 35f)
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            send(MotionEvent.ACTION_POINTER_DOWN or second, 120f, 200f, palm = true)
            send(MotionEvent.ACTION_MOVE, 260f, 200f, palm = true)
            send(MotionEvent.ACTION_POINTER_UP or second, 420f, 200f, palm = true)
            touch(MotionEvent.ACTION_UP, 55f, 35f)
            assertEquals(1, editor.committed.strokeCount)
            assertTrue(editor.committed.inkBounds!!.top > 340f)
            editor.shortcutEraser = InkTool.Eraser(80f, EraserMode.PARTIAL)
            send(MotionEvent.ACTION_DOWN, 200f, 150f, button = true)
            send(MotionEvent.ACTION_UP, 200f, 275f)
            assertEquals(2L, editor.committed.revision)
            assertEquals(0, editor.committed.render(960, 540).getPixel(200, 200))
            editor.shortcutEraser = InkTool.Eraser()
            send(MotionEvent.ACTION_DOWN, 330f, 150f, type = MotionEvent.TOOL_TYPE_ERASER)
            send(MotionEvent.ACTION_UP, 330f, 275f, type = MotionEvent.TOOL_TYPE_ERASER)
            assertEquals(0, editor.committed.strokeCount)
            assertEquals(pen, editor.tool)
        }
    }

    @Test fun eraserPreviewLeavesTheHostAndHistoryIntactOnCancel() = editing {
        ui {
            editor.tool = InkTool.Pen(28f, kind = InkBrush.MONOLINE)
            line(100f, 180f, 660f, 180f)
            val before = editor.committed
            editor.tool = InkTool.Eraser(100f, EraserMode.PARTIAL)
            touch(MotionEvent.ACTION_DOWN, 300f, 120f)
            touch(MotionEvent.ACTION_MOVE, 300f, 240f)
            val view = android.graphics.Bitmap.createBitmap(960, 540, android.graphics.Bitmap.Config.ARGB_8888)
            val surface = android.graphics.Canvas(view)
            surface.drawColor(0xffeec424.toInt())
            editor.draw(surface)
            assertEquals(0xffeec424.toInt(), view.getPixel(300, 180))
            assertNotEquals(0xffeec424.toInt(), view.getPixel(450, 180))
            touch(MotionEvent.ACTION_CANCEL, 300f, 240f)
            assertSame(before, editor.committed)
            editor.draw(surface)
            assertNotEquals(0xffeec424.toInt(), view.getPixel(300, 180))
        }
    }

    @Test fun commandsCannotCommitOrClearDuringHistoryPreview() = editing {
        ui {
            line(80f, 180f)
            line(180f, 240f)
            val confirmed = editor.committed
            val undo = android.widget.Button(root.context)
            root.addView(undo)
            editor.enableHistorySlider(undo)
            assertTrue(undo.performLongClick())
            editor.previewHistory(-1)
            var replies = 0
            for (command in listOf(editor::finish, editor::undo, editor::redo, editor::clear)) {
                command {
                    assertEquals(InkFailure.BUSY, (it.exceptionOrNull() as? InkException)?.reason)
                    replies++
                }
            }
            assertEquals(4, replies)
            assertSame(confirmed, editor.committed)
            editor.cancelInput()
            editor.finish { assertSame(confirmed, it.getOrThrow()) }
            editor.clear { assertEquals(0, it.getOrThrow().strokeCount) }
        }
    }

    @Test fun historyPreviewDoesNotBranchUntilANewEdit() = editing {
        val saved = complete {
            repeat(5) { index -> line(40f + 120f * index, 180f) }
            editor.finish(it)
        }
        val history = InkHistory(InkSnapshot(page))
        for (i in 1..5) history.replace(saved.strokes.take(i))
        assertEquals(-5..0, history.offsets)
        assertEquals(2, history.preview(-3).strokeCount)
        assertEquals(5, history.snapshot.strokeCount)
        history.seek(-3)
        assertEquals(-2..3, history.offsets)
        assertEquals(5, history.preview(3).strokeCount)
        history.seek(2)
        assertEquals(4, history.snapshot.strokeCount)
        history.undo()
        history.replace(emptyList())
        assertFalse(history.canRedo)
    }

    private fun expect(reason: InkFailure, block: () -> Unit) {
        val error = assertThrows(InkException::class.java, block)
        assertEquals(reason, error.reason)
    }
}
