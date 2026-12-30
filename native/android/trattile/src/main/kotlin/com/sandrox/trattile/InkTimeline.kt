package com.sandrox.trattile

import androidx.ink.strokes.StrokeInput

/** Endpoints are exact seek targets. The gap belongs to the following stroke. */
internal class InkTimeline(snapshot: InkSnapshot) {
    private val ends = LongArray(snapshot.strokeCount)
    val duration get() = ends.lastOrNull() ?: 0L

    init {
        val point = StrokeInput()
        snapshot.strokes.forEachIndexed { index, mark ->
            val elapsed = if (mark.cuts.isEmpty() && mark.inputs.size > 1) {
                mark.inputs.populate(mark.inputs.size - 1, point)
                point.elapsedTimeMillis
            } else 0L
            ends[index] = start(index) + maxOf(160L, elapsed)
        }
    }

    fun start(index: Int) = if (index == 0) 0L else ends[index - 1] + 160L
    fun end(index: Int) = ends[index]

    fun completed(position: Long): Int {
        val index = ends.binarySearch(position)
        return if (index >= 0) index + 1 else index.inv()
    }

    fun previous(position: Long) = ends.getOrNull(completed(position - 1) - 1) ?: 0L
    fun next(position: Long) = ends.getOrNull(completed(position)) ?: duration
}
