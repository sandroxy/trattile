package com.sandrox.trattile

import android.app.Activity
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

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

    private fun expect(reason: InkFailure, block: () -> Unit) {
        val error = assertThrows(InkException::class.java, block)
        assertEquals(reason, error.reason)
    }
}
