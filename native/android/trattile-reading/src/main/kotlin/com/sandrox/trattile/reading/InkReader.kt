package com.sandrox.trattile.reading

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.nio.FloatBuffer
import kotlin.math.ceil

class InkReading internal constructor(val candidates: List<String>)

/** Local PP-OCRv6 line reader. Keep one per owner. Read and close on a worker thread. */
class InkReader(context: Context) : Closeable {
    private val assets = context.applicationContext.assets
    private var session: OrtSession? = null
    private var closed = false
    private val labels by lazy {
        assets.open("trattile/labels.txt").bufferedReader().use { it.readLines() }
            .also { require(it.size == 18709) }
    }

    /** Optional extra readings never displace the unmodified line result. */
    @JvmOverloads
    @Synchronized
    fun read(line: InkLine, includeRaisedDigits: Boolean = false): InkReading {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (closed) throw InkReadingException(InkReadingIssue.UNAVAILABLE)
        try {
            val env = OrtEnvironment.getEnvironment()
            val engine = session ?: OrtSession.SessionOptions().use { options ->
                options.setIntraOpNumThreads(2)
                options.setInterOpNumThreads(1)
                options.setMemoryPatternOptimization(false)
                assets.open("trattile/line.onnx").use { stream ->
                    env.createSession(stream.readBytes(), options)
                }
            }.also { session = it }
            val text = recognize(env, engine, line.image)
            if (text.isEmpty()) throw InkReadingException(InkReadingIssue.NO_RESULT)
            val extra = if (includeRaisedDigits) {
                line.raised?.alternative(line.image, text) { recognize(env, engine, it) }
            } else null
            return InkReading(listOfNotNull(text, extra))
        } catch (e: InkReadingException) {
            throw e
        } catch (_: Exception) {
            // Avoid leaking native runtime diagnostics or input into an application log.
            throw InkReadingException(InkReadingIssue.UNAVAILABLE)
        } catch (_: LinkageError) {
            throw InkReadingException(InkReadingIssue.UNAVAILABLE)
        }
    }

    private fun recognize(env: OrtEnvironment, engine: OrtSession, src: Bitmap): String {
        val width = ceil(48.0 * src.width / src.height).toInt().coerceAtLeast(1)
        if (width > 1536) throw InkReadingException(InkReadingIssue.TOO_WIDE)
        val stride = maxOf(320, (width + 31) / 32 * 32)
        val data = input(src, width, stride)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, 48, stride.toLong())).use { tensor ->
            engine.run(mapOf(engine.inputNames.single() to tensor)).use { result ->
                val output = result[0] as OnnxTensor
                val shape = output.info.shape
                check(shape.size == 3 && shape[0] == 1L && shape[1] in 1L..512L && shape[2] == labels.size + 1L)
                return decode(output.floatBuffer, shape[1].toInt(), labels)
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        session?.close()
        session = null
    }

    private fun input(bitmap: Bitmap, width: Int, stride: Int): FloatArray {
        if (bitmap.height >= 48 * 3) return reduceInk(bitmap, width, stride)
        val image = Bitmap.createScaledBitmap(bitmap, width, 48, true)
        val values = FloatArray(48 * stride * 3)
        val row = IntArray(width)
        try {
            for (y in 0 until 48) {
                image.getPixels(row, 0, width, 0, y, width, 1)
                for (x in row.indices) {
                    val c = row[x]
                    val i = y * stride + x
                    values[i] = Color.blue(c) / 127.5f - 1
                    values[i + 48 * stride] = Color.green(c) / 127.5f - 1
                    values[i + 96 * stride] = Color.red(c) / 127.5f - 1
                }
            }
        } finally {
            if (image !== bitmap) image.recycle()
        }
        return values
    }

    // A point sample can skip a decimal point or an entire fine pen stroke. Accumulate
    // the darkest visible coverage in each output cell before normalizing the contrast.
    private fun reduceInk(bitmap: Bitmap, width: Int, stride: Int): FloatArray {
        val cells = IntArray(width * 48) { 255 }
        val row = IntArray(bitmap.width)
        var count = 0
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            val offset = y * 48 / bitmap.height * width
            for (x in row.indices) {
                val c = row[x]
                val light = (Color.red(c) * 30 + Color.green(c) * 59 + Color.blue(c) * 11) / 100
                if (light < 192) count++
                val i = offset + x * width / row.size
                cells[i] = minOf(cells[i], light)
            }
        }
        // Expand sparse, very fine ink by at most one cell. Keep dense writing separated.
        val sparse = count.toLong() * 16 < bitmap.width.toLong() * bitmap.height
        val values = FloatArray(48 * stride * 3)
        for (y in 0 until 48) for (x in 0 until width) {
            val i = y * width + x
            var light = cells[i]
            if (sparse) {
                if (x > 0) light = minOf(light, cells[i - 1])
                if (x + 1 < width) light = minOf(light, cells[i + 1])
                if (y > 0) light = minOf(light, cells[i - width])
                if (y < 47) light = minOf(light, cells[i + width])
            }
            val v = ((light - 64) / 191f).coerceAtLeast(0f) * 2 - 1
            for (channel in 0..2) values[(channel * 48 + y) * stride + x] = v
        }
        return values
    }

    companion object {
        internal fun decode(logits: FloatBuffer, rows: Int, labels: List<String>): String {
            val result = StringBuilder()
            var previous = 0
            repeat(rows) {
                var index = 0
                var best = Float.NEGATIVE_INFINITY
                for (i in 0..labels.size) {
                    val probability = logits.get()
                    check(probability.isFinite())
                    if (probability > best) {
                        best = probability
                        index = i
                    }
                }
                if (index != previous && index > 0) result.append(labels[index - 1])
                previous = index
            }
            return result.toString().trim()
        }
    }
}
