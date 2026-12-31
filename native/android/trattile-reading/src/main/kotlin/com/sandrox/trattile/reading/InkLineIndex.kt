package com.sandrox.trattile.reading

import android.graphics.RectF
import com.sandrox.trattile.InkSnapshot

/** Host-owned, single-threaded and ephemeral. Drop the index when the owner or ink changes. */
class InkLineIndex(val snapshot: InkSnapshot) {
    class Entry internal constructor(val text: String, region: RectF) {
        private val box = RectF(region)
        val region get() = RectF(box)
    }
    private val entries = mutableListOf<Entry>()
    val size get() = entries.size

    /** Accept only explicit corrections or confirmations. Reconfirming a box replaces its text. */
    fun confirm(region: RectF, text: String): Boolean {
        val value = text.trim()
        if (value.length !in 1..256 || value.any { it.isISOControl() || it == '\u2028' || it == '\u2029' }) return false
        if (region.width() < 1f || region.height() < 1f ||
            !RectF(0f, 0f, snapshot.page.width.toFloat(), snapshot.page.height.toFloat()).contains(region)) return false
        val index = entries.indexOfFirst { it.region == region }
        val entry = Entry(value, region)
        if (index >= 0) entries[index] = entry
        else if (size < 64) entries.add(entry)
        else return false
        return true
    }

    /** Literal substring search. Matches locate the entire confirmed line. */
    fun find(query: String): List<Entry> {
        val term = query.trim()
        if (term.length !in 1..256) return emptyList()
        return entries.filter { it.text.contains(term, ignoreCase = true) }
    }

    fun clear() = entries.clear()
}
