package com.sandrox.trattile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.RectF
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import java.io.ByteArrayOutputStream

enum class InkCrop { PAGE, INK }

/** Immutable content. Rendering and draft encoding can run off the UI thread. */
class InkSnapshot internal constructor(
    val page: InkPage,
    val revision: Long,
    internal val strokes: List<Stroke>
) {
    constructor(page: InkPage) : this(page, 0, emptyList())

    val strokeCount: Int get() = strokes.size

    /** Visible brush geometry in page units. Null for an empty page. */
    val inkBounds: RectF?
        get() {
            val bounds = RectF()
            strokes.forEach { stroke ->
                stroke.shape.computeBoundingBox()?.let { bounds.union(it.xMin, it.yMin, it.xMax, it.yMax) }
            }
            return bounds.takeIf { it.intersect(pageRect()) }
        }

    /** Render transparent ink, centered without stretching. Padding is in output pixels on each side. */
    @JvmOverloads
    @Throws(InkException::class)
    fun render(width: Int, height: Int, crop: InkCrop = InkCrop.PAGE, padding: Int = 0): Bitmap {
        if (width !in 1..8192 || height !in 1..8192 || width.toLong() * height > 12000000 ||
            padding < 0 || padding > (minOf(width, height) - 1) / 2
        ) throw InkException(InkFailure.INVALID_OUTPUT)

        val source = if (crop == InkCrop.PAGE) pageRect() else inkBounds ?: throw InkException(InkFailure.NO_INK)
        val target = RectF(0f, 0f, width.toFloat(), height.toFloat()).apply {
            inset(padding.toFloat(), padding.toFloat())
        }
        val transform = Matrix().apply { setRectToRect(source, target, Matrix.ScaleToFit.CENTER) }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            draw(Canvas(this), CanvasStrokeRenderer.create(), transform)
        }
    }

    @JvmOverloads
    @Throws(InkException::class)
    fun png(width: Int, height: Int, crop: InkCrop = InkCrop.PAGE, padding: Int = 0): ByteArray {
        val buffer = ByteArrayOutputStream()
        val result = render(width, height, crop, padding)
        try {
            if (!result.compress(Bitmap.CompressFormat.PNG, 100, buffer)) throw InkException(InkFailure.INVALID_OUTPUT)
            return buffer.toByteArray()
        } finally {
            result.recycle()
        }
    }

    /** Trusted, same-platform editable data. Contains raw input samples. */
    @Throws(InkException::class)
    fun draft(): ByteArray = InkDraft.encode(this)

    internal fun pageRect() = RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())

    internal fun draw(canvas: Canvas, renderer: CanvasStrokeRenderer, transform: Matrix) {
        val checkpoint = canvas.save()
        canvas.concat(transform)
        canvas.clipRect(pageRect())
        for (stroke in strokes) renderer.draw(canvas, stroke, transform)
        canvas.restoreToCount(checkpoint)
    }

    companion object {
        /** Reject drafts from another page or content revision. Never use untrusted data. */
        @JvmStatic
        @Throws(InkException::class)
        fun restore(page: InkPage, data: ByteArray): InkSnapshot = InkDraft.decode(page, data)
    }
}
