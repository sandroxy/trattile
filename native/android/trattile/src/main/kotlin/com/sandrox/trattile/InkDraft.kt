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

/** Preserve real samples without quantizing coordinates or serializing meshes and undo history. */
internal object InkDraft {
    private const val MAGIC = 0x54524101
    private const val MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_STROKES = 4096
    private const val MAX_SAMPLES = 400000
    private val tools = listOf(InputToolType.UNKNOWN, InputToolType.MOUSE, InputToolType.TOUCH, InputToolType.STYLUS)

    fun encode(snapshot: InkSnapshot): ByteArray {
        if (snapshot.strokeCount > MAX_STROKES || snapshot.strokes.sumOf { it.inputs.size.toLong() } > MAX_SAMPLES) {
            throw InkException(InkFailure.LIMIT_EXCEEDED)
        }
        val buffer = ByteArrayOutputStream()
        val out = DataOutputStream(buffer)
        val sample = StrokeInput()
        with(out) {
            writeInt(MAGIC)
            writeUTF(snapshot.page.id)
            writeUTF(snapshot.page.contentRevision)
            writeInt(snapshot.page.width)
            writeInt(snapshot.page.height)
            writeInt(snapshot.strokeCount)
            for (stroke in snapshot.strokes) {
                val inputs = stroke.inputs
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
                if (readInt() != MAGIC) invalid()
                if (InkPage(readUTF(), readUTF(), readInt(), readInt()) != page) throw InkException(InkFailure.WRONG_PAGE)
                val count = readInt()
                if (count !in 0..MAX_STROKES) invalid()
                var budget = MAX_SAMPLES
                val strokes = List(count) {
                    val color = readInt()
                    val pen = InkTool.Pen(readFloat(), color)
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
                        batch.add(type, x, y, time, readFloat(), readFloat(), readFloat(), readFloat())
                    }
                    Stroke(pen.brush(), batch)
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
