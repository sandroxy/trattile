package com.sandrox.trattile

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.strokes.Stroke

/** Stable content identity and logical units. Change the revision when replacing the background. */
data class InkPage(val id: String, val contentRevision: String, val width: Int, val height: Int) {
    init {
        require(id.isNotBlank() && id.length <= 256 && contentRevision.isNotBlank() && contentRevision.length <= 256)
        require(width in 1..16384 && height in 1..16384)
    }
}

/** Widths are measured in page units. The eraser removes whole intersected strokes. */
sealed class InkTool {
    data class Pen(val width: Float = 6f, val argb: Int = 0xff182338.toInt()) : InkTool() {
        init {
            require(width in 0.5f..256f && argb ushr 24 != 0)
        }
    }

    data class Eraser(val diameter: Float = 36f) : InkTool() {
        init { require(diameter in 0.5f..256f) }
    }

    internal fun brush(): Brush = when (this) {
        is Pen -> Brush.createWithColorIntArgb(
            StockBrushes.pressurePen(StockBrushes.PressurePenVersion.V1), argb, width, 0.1f
        )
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
    private val past = ArrayDeque<List<Stroke>>()
    private val future = ArrayDeque<List<Stroke>>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun replace(next: List<Stroke>) {
        if (next == snapshot.strokes) return
        if (past.size == 64) past.removeFirst()
        past.addLast(snapshot.strokes)
        future.clear()
        move(next)
    }

    fun undo() = transfer(past, future)
    fun redo() = transfer(future, past)

    private fun transfer(from: ArrayDeque<List<Stroke>>, to: ArrayDeque<List<Stroke>>) {
        if (from.isEmpty()) return
        to.addLast(snapshot.strokes)
        move(from.removeLast())
    }

    private fun move(next: List<Stroke>) {
        snapshot = InkSnapshot(snapshot.page, snapshot.revision + 1, next)
    }
}
