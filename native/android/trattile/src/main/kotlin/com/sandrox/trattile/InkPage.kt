package com.sandrox.trattile

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.brush.SelfOverlap

/** Stable content identity and logical units. Change the revision when replacing the background. */
data class InkPage(val id: String, val contentRevision: String, val width: Int, val height: Int) {
    init {
        require(id.isNotBlank() && id.length <= 256 && contentRevision.isNotBlank() && contentRevision.length <= 256)
        require(width in 1..16384 && height in 1..16384)
    }
}

/** Stable draft identifiers. These do not depend on enum order. */
enum class InkBrush(internal val code: Int) {
    PEN(0), MONOLINE(1), HIGHLIGHTER(2), DASHED(3), NIB(4), SHADING(5);

    internal fun family() = when (this) {
        PEN -> StockBrushes.pressurePen(StockBrushes.PressurePenVersion.V1)
        MONOLINE, NIB, SHADING -> StockBrushes.marker(StockBrushes.MarkerVersion.V1)
        HIGHLIGHTER -> StockBrushes.highlighter(SelfOverlap.DISCARD, StockBrushes.HighlighterVersion.V1)
        DASHED -> StockBrushes.dashedLine(StockBrushes.DashedLineVersion.V1)
    }

    internal val shaped get() = this == NIB || this == SHADING
}

enum class EraserMode { STROKE, PARTIAL }

/** Widths are measured in page units. */
sealed class InkTool {
    data class Pen @JvmOverloads constructor(
        val width: Float = 6f,
        val argb: Int = 0xff182338.toInt(),
        val kind: InkBrush = InkBrush.PEN
    ) : InkTool() {
        init { require(width in 0.5f..256f && argb ushr 24 != 0) }
    }

    data class Eraser @JvmOverloads constructor(
        val diameter: Float = 36f, val mode: EraserMode = EraserMode.STROKE
    ) : InkTool() {
        init { require(diameter in 0.5f..256f) }
    }

    internal fun brush(): Brush = when (this) {
        is Pen -> Brush.createWithColorIntArgb(kind.family(), argb, width, 0.1f)
        is Eraser -> Brush.createWithColorIntArgb(
            StockBrushes.marker(StockBrushes.MarkerVersion.V1), 0x40788099, diameter, 0.1f
        )
    }
}

enum class InkFailure { ACTIVE_INPUT, BUSY, INTERRUPTED, NO_INK, INVALID_OUTPUT, INVALID_DRAFT, WRONG_PAGE, LIMIT_EXCEEDED }

class InkException(val reason: InkFailure) : Exception(reason.name)

data class InkState(
    val revision: Long,
    val strokeCount: Int,
    val isDrawing: Boolean,
    val isSettling: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val interrupted: Boolean
)

/** Revision numbers are local to one editing session. Each edit stores references to immutable strokes. */
internal class InkHistory(initial: InkSnapshot) {
    var snapshot = initial
        private set
    private val past = ArrayDeque<List<InkMark>>()
    private val future = ArrayDeque<List<InkMark>>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()
    val offsets get() = -past.size..future.size

    fun preview(offset: Int): InkSnapshot {
        if (offset == 0 || offset !in offsets) return snapshot
        val marks = if (offset < 0) past[past.size + offset] else future[future.size - offset]
        return InkSnapshot(snapshot.page, snapshot.revision, marks)
    }

    fun seek(offset: Int) {
        if (offset !in offsets) return
        repeat(kotlin.math.abs(offset)) { if (offset < 0) undo() else redo() }
    }

    fun replace(next: List<InkMark>) {
        if (next == snapshot.strokes) return
        if (past.size == 64) past.removeFirst()
        past.addLast(snapshot.strokes)
        future.clear()
        move(next)
    }

    fun undo() = transfer(past, future)
    fun redo() = transfer(future, past)

    private fun transfer(from: ArrayDeque<List<InkMark>>, to: ArrayDeque<List<InkMark>>) {
        if (from.isEmpty()) return
        to.addLast(snapshot.strokes)
        move(from.removeLast())
    }

    private fun move(next: List<InkMark>) {
        snapshot = InkSnapshot(snapshot.page, snapshot.revision + 1, next)
    }
}
