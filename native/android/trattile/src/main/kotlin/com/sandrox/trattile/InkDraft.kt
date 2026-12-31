package com.sandrox.trattile

import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32

/** Preserve input samples and shared eraser contours without serializing meshes or history. */
internal object InkDraft {
    private const val PLAIN = 0x54524101
    private const val EDITABLE = 0x54524102
    // An explicit rendering profile keeps existing pressure pen samples on their original brush.
    private const val ROUND_PRESSURE_TIP = 6
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_STROKES = 4096
    private const val MAX_SAMPLES = 400000
    private val tools = listOf(InputToolType.UNKNOWN, InputToolType.MOUSE, InputToolType.TOUCH, InputToolType.STYLUS)

    fun encode(snapshot: InkSnapshot): ByteArray {
        if (snapshot.strokeCount > MAX_STROKES || snapshot.strokes.sumOf { it.inputs.size.toLong() } > MAX_SAMPLES) {
            throw InkException(InkFailure.LIMIT_EXCEEDED)
        }
        val cuts = snapshot.strokes.sumOf { it.cuts.size.toLong() }
        if (cuts > MAX_SAMPLES) throw InkException(InkFailure.LIMIT_EXCEEDED)
        val sweeps = snapshot.strokes.flatMap { it.cuts }.map { it.sweep }.distinct()
        val ids = sweeps.withIndex().associate { it.value to it.index }
        val points = sweeps.sumOf { sweep -> sweep.contours.sumOf { it.size.toLong() / 2 } }
        val payload = snapshot.strokes.sumOf { 26L + it.inputs.size * 32L } + cuts * 12L +
            points * 8L + sweeps.sumOf { (1L + it.contours.size) * 4 }
        if (sweeps.size > MAX_STROKES || points > MAX_SAMPLES || payload > MAX_BYTES) {
            throw InkException(InkFailure.LIMIT_EXCEEDED)
        }
        val buffer = ByteArrayOutputStream()
        val out = DataOutputStream(buffer)
        val sample = StrokeInput()
        with(out) {
            writeInt(EDITABLE)
            writeUTF(snapshot.page.id)
            writeUTF(snapshot.page.contentRevision)
            writeInt(snapshot.page.width)
            writeInt(snapshot.page.height)
            if (payload + buffer.size() + 12 > MAX_BYTES) throw InkException(InkFailure.LIMIT_EXCEEDED)
            writeInt(sweeps.size)
            for (sweep in sweeps) {
                writeInt(sweep.contours.size)
                for (points in sweep.contours) {
                    writeInt(points.size / 2)
                    points.forEach(::writeFloat)
                }
            }
            writeInt(snapshot.strokeCount)
            for (stroke in snapshot.strokes) {
                val inputs = stroke.inputs
                writeByte(if (stroke.pressureTip) ROUND_PRESSURE_TIP else stroke.kind.code)
                writeFloat(stroke.x)
                writeFloat(stroke.y)
                writeInt(stroke.cuts.size)
                for (cut in stroke.cuts) {
                    writeInt(ids.getValue(cut.sweep))
                    writeFloat(cut.x)
                    writeFloat(cut.y)
                }
                writeInt(stroke.brush.colorIntArgb)
                writeFloat(stroke.brush.size)
                writeByte(tools.indexOf(inputs.getToolType()))
                writeInt(inputs.size)
                repeat(inputs.size) { index ->
                    inputs.populate(index, sample)
                    writeFloat(sample.x)
                    writeFloat(sample.y)
                    writeLong(sample.elapsedTimeMillis)
                    writeFloat(sample.strokeUnitLengthCm)
                    writeFloat(sample.pressure)
                    writeFloat(sample.tiltRadians)
                    writeFloat(sample.orientationRadians)
                }
            }
            writeInt(CRC32().apply { update(buffer.toByteArray()) }.value.toInt())
        }
        if (buffer.size() > MAX_BYTES) throw InkException(InkFailure.LIMIT_EXCEEDED)
        return buffer.toByteArray()
    }

    fun decode(page: InkPage, data: ByteArray): InkSnapshot {
        fun invalid(): Nothing = throw InkException(InkFailure.INVALID_DRAFT)
        if (data.size !in 8..MAX_BYTES) invalid()
        try {
            val input = DataInputStream(data.inputStream())
            val checksum = CRC32().apply { update(data, 0, data.size - 4) }.value.toInt()
            if (checksum != DataInputStream(data.inputStream(data.size - 4, 4)).readInt()) invalid()
            return with(input) {
                val format = readInt()
                if (format != PLAIN && format != EDITABLE) invalid()
                if (InkPage(readUTF(), readUTF(), readInt(), readInt()) != page) throw InkException(InkFailure.WRONG_PAGE)
                fun coordinate() = readFloat().also { if (it !in -131072f..131072f) invalid() }
                fun bounded(low: Int, high: Int) = readInt().also { if (it !in low..high) invalid() }
                var vertices = MAX_SAMPLES
                var cuts = MAX_SAMPLES
                val sweeps = if (format == PLAIN) emptyList() else List(bounded(0, MAX_STROKES)) {
                    Sweep(List(bounded(1, vertices / 3)) {
                        val n = bounded(3, vertices)
                        vertices -= n
                        if (available() < n * 8) invalid()
                        FloatArray(2 * n) { coordinate() }
                    })
                }
                val count = readInt()
                if (count !in 0..MAX_STROKES) invalid()
                var budget = MAX_SAMPLES
                val strokes = List(count) {
                    val code = if (format == PLAIN) InkBrush.PEN.code else readUnsignedByte()
                    val pressureTip = code == ROUND_PRESSURE_TIP
                    val kind = if (pressureTip) InkBrush.PEN else InkBrush.entries.find { it.code == code } ?: invalid()
                    val dx = if (format == PLAIN) 0f else coordinate()
                    val dy = if (format == PLAIN) 0f else coordinate()
                    val n = if (format == PLAIN) 0 else bounded(0, minOf(cuts, sweeps.size))
                    cuts -= n
                    val used = mutableSetOf<Int>()
                    val masks = List(n) {
                        val id = readInt()
                        if (!used.add(id)) invalid()
                        Cut(sweeps.getOrNull(id) ?: invalid(), coordinate(), coordinate())
                    }
                    val color = readInt()
                    val pen = InkTool.Pen(readFloat(), color, kind)
                    val type = tools.getOrNull(readUnsignedByte()) ?: invalid()
                    val batch = MutableStrokeInputBatch()
                    val size = readInt()
                    if (size !in 1..budget || size * 32 > available() - 4) invalid()
                    budget -= size
                    repeat(size) {
                        val x = readFloat()
                        val y = readFloat()
                        val time = readLong()
                        if (x !in -65536f..65536f || y !in -65536f..65536f || time !in 0..86400000L) invalid()
                        val length = readFloat()
                        val pressure = readFloat()
                        if (pressureTip && (type != InputToolType.STYLUS || pressure !in 0f..1f)) invalid()
                        batch.add(type, x, y, time, length, pressure, readFloat(), readFloat())
                    }
                    var mark = InkMark(Stroke(pen.brush(), batch), kind, dx, dy, pressureTip = pressureTip)
                    for (cut in masks) {
                        mark = try { mark.subtract(cut) ?: invalid() }
                        catch (_: PathFailure) { invalid() }
                    }
                    mark
                }
                if (available() != 4) invalid()
                InkSnapshot(page, 0, strokes)
            }
        } catch (_: IOException) {
            invalid()
        } catch (_: IllegalArgumentException) {
            invalid()
        }
    }
}
