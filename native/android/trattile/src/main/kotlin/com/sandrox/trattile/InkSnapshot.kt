package com.sandrox.trattile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import java.io.ByteArrayOutputStream

enum class InkCrop { PAGE, INK }

/** Immutable content. Rendering and draft encoding can run off the UI thread. */
class InkSnapshot internal constructor(
    val page: InkPage,
    val revision: Long,
    internal val strokes: List<InkMark>
) {
    constructor(page: InkPage) : this(page, 0, emptyList())

    val strokeCount: Int get() = strokes.size

    /** Visible brush geometry in page units. Null for an empty page. */
    val inkBounds: RectF?
        get() {
            val bounds = RectF()
            strokes.forEach { bounds.union(it.bounds) }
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
            draw(Canvas(this), Paint(Paint.ANTI_ALIAS_FLAG), transform)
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

    /** Render only the requested ink on white. Page coordinates, independent of the viewport.
     * The new buffer contains no surrounding pixels, background content or editable samples. */
    @Throws(InkException::class)
    fun renderRegion(region: RectF): Bitmap {
        val box = RectF(region)
        if (!pageRect().contains(box) || box.width() < 1f || box.height() < 1f ||
            !box.width().isFinite() || !box.height().isFinite()) throw InkException(InkFailure.INVALID_OUTPUT)
        val scale = minOf(4f, 1536f / maxOf(box.width(), box.height()))
        val w = (box.width() * scale).toInt().coerceAtLeast(1)
        val h = (box.height() * scale).toInt().coerceAtLeast(1)
        val transform = Matrix().apply {
            setRectToRect(box, RectF(0f, 0f, w.toFloat(), h.toFloat()), Matrix.ScaleToFit.FILL)
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.WHITE)
            draw(Canvas(this), Paint(Paint.ANTI_ALIAS_FLAG), transform)
        }
    }

    internal fun pageRect() = RectF(0f, 0f, page.width.toFloat(), page.height.toFloat())

    internal fun draw(canvas: Canvas, paint: Paint, transform: Matrix) {
        val checkpoint = canvas.save()
        canvas.concat(transform)
        canvas.clipRect(pageRect())
        for (stroke in strokes) stroke.draw(canvas, paint)
        canvas.restoreToCount(checkpoint)
    }

    companion object {
        /** Reject drafts from another page or content revision. Never use untrusted data. */
        @JvmStatic
        @Throws(InkException::class)
        fun restore(page: InkPage, data: ByteArray): InkSnapshot = InkDraft.decode(page, data)
    }
}
