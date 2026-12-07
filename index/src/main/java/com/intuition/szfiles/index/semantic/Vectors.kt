package com.intuition.szfiles.index.semantic

import com.intuition.szfiles.index.TopK
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Every embedding in memory as int8 with one scale per vector (384 bytes + 4), searched by brute force: integer
 * dot products in tight loops over one flat array, split across cores. Cosine ≈ dot × scaleA × scaleB.
 */
internal class Vectors {
    private val dim = Embedder.DIM
    @Volatile private var data = ByteArray(1024 * dim)
    @Volatile private var scales = FloatArray(1024)
    @Volatile private var ids = IntArray(1024)
    @Volatile var count = 0
        private set
    private val slotOfId = HashMap<Int, Int>()

    @Synchronized
    fun put(id: Long, blob: ByteArray) {
        if (blob.size != dim + 4) return
        val slot = slotOfId[id.toInt()] ?: run {
            if (count == ids.size) grow(ids.size * 2)
            count.also { slotOfId[id.toInt()] = it; ids[it] = id.toInt(); count++ }
        }
        scales[slot] = ByteBuffer.wrap(blob, 0, 4).order(ByteOrder.LITTLE_ENDIAN).float
        System.arraycopy(blob, 4, data, slot * dim, dim)
    }

    @Synchronized
    fun remove(id: Long) {
        val slot = slotOfId.remove(id.toInt()) ?: return
        val last = count - 1
        if (slot != last) {
            System.arraycopy(data, last * dim, data, slot * dim, dim)
            scales[slot] = scales[last]; ids[slot] = ids[last]; slotOfId[ids[slot]] = slot
        }
        count = last
    }

    private fun grow(cap: Int) {
        data = data.copyOf(cap * dim); scales = scales.copyOf(cap); ids = ids.copyOf(cap)
    }

    /** Ids of the [k] vectors most similar to [query] (normalised) among those [accept] keeps, with cosines. */
    fun nearest(query: FloatArray, k: Int, accept: (Int) -> Boolean): List<Pair<Long, Float>> {
        val (q, qs) = quantize(query)
        val n: Int
        val d: ByteArray; val sc: FloatArray; val idArr: IntArray
        synchronized(this) { n = count; d = data; sc = scales; idArr = ids }
        val chunks = if (n < 10_000) 1 else THREADS
        val per = (n + chunks - 1) / chunks
        val tasks = (0 until chunks).map { c ->
            Callable {
                val top = TopK(k)
                val from = c * per
                val to = min(n, from + per)
                for (i in from until to) {
                    var base = i * dim
                    var dot = 0
                    var j = 0
                    while (j < dim) {
                        dot += q[j] * d[base] + q[j + 1] * d[base + 1] + q[j + 2] * d[base + 2] + q[j + 3] * d[base + 3]
                        j += 4; base += 4
                    }
                    val cos = dot * qs * sc[i]
                    if (top.size < k || cos > top.scores[0]) { if (accept(idArr[i])) top.offer(cos, i) }
                }
                top
            }
        }
        val tops = if (chunks == 1) listOf(tasks[0].call()) else pool.invokeAll(tasks).map { it.get() }
        val merged = TopK(k)
        for (t in tops) for (i in 0 until t.size) merged.offer(t.scores[i], t.slots[i])
        return merged.sorted().map { (cos, slot) -> idArr[slot].toLong() to cos }
    }

    companion object {
        private val THREADS = max(1, min(4, Runtime.getRuntime().availableProcessors() - 1))
        private val pool = Executors.newFixedThreadPool(THREADS) { r -> Thread(r, "szf-vectors").apply { isDaemon = true } }

        /** int8 values and their scale. */
        fun quantize(v: FloatArray): Pair<IntArray, Float> {
            var m = 1e-9f
            for (x in v) m = max(m, abs(x))
            val s = m / 127f
            return IntArray(v.size) { (v[it] / s).roundToInt().coerceIn(-127, 127) } to s
        }

        /** Stored form: float scale (little-endian) then the int8 values. */
        fun blob(v: FloatArray): ByteArray {
            val (q, s) = quantize(v)
            val b = ByteBuffer.allocate(4 + v.size).order(ByteOrder.LITTLE_ENDIAN)
            b.putFloat(s)
            for (x in q) b.put(x.toByte())
            return b.array()
        }
    }
}
