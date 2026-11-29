package app.sadasync.sync

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * ذاكرة حلقية لموجة صوت أحادية بمعدل 8000 عينة بالثانية، مفهرسة على ساعة System.nanoTime()
 * (العينة رقم i تقع عند الزمن i × 125 ميكروثانية) كي تُقارن موجتا القناة والتعليق على نفس الساعة.
 * منطق صرف بلا أندرويد.
 */
class PcmStore(seconds: Int = 120) {
    companion object {
        const val RATE = 8000
        const val SAMPLE_NS = 125_000L
        private const val BLOCK = 160 // 20 مللي ث
        private const val SNAP = 16 // 2 مللي ث: فرق أصغر من هذا نعدّه تذبذبًا ونكمل بلا قفزة

        fun indexOf(timeNs: Long): Long = Math.floorDiv(timeNs + SAMPLE_NS / 2, SAMPLE_NS)
    }

    private val blocks = seconds * RATE / BLOCK
    private val data = ShortArray(blocks * BLOCK)
    private val ids = LongArray(blocks) { -1L }
    private var next = Long.MIN_VALUE

    /** يكتب [count] عينة تبدأ عند الزمن [startNs]. الدفعات المتتالية تُلصق ببعضها. */
    @Synchronized
    fun write(startNs: Long, x: FloatArray, count: Int) {
        var idx = indexOf(startNs)
        if (next != Long.MIN_VALUE && abs(idx - next) <= SNAP) idx = next
        for (i in 0 until count) {
            val s = idx + i
            if (s < 0) continue
            val block = s / BLOCK
            val slot = (block % blocks).toInt()
            val base = slot * BLOCK
            if (ids[slot] != block) {
                data.fill(0, base, base + BLOCK)
                ids[slot] = block
            }
            data[base + (s % BLOCK).toInt()] = x[i].toInt().coerceIn(-32768, 32767).toShort()
        }
        next = idx + count
    }

    /** [count] عينة تبدأ من الفهرس [start]؛ المفقود = 0. */
    @Synchronized
    fun read(start: Long, count: Int): FloatArray {
        val out = FloatArray(count)
        var i = 0
        while (i < count) {
            val s = start + i
            if (s < 0) {
                i++
                continue
            }
            val block = s / BLOCK
            val off = (s % BLOCK).toInt()
            val n = minOf(BLOCK - off, count - i)
            val slot = (block % blocks).toInt()
            if (ids[slot] == block) {
                val base = slot * BLOCK + off
                for (k in 0 until n) out[i + k] = data[base + k].toFloat()
            }
            i += n
        }
        return out
    }

    @Synchronized
    fun clear() {
        ids.fill(-1L)
        next = Long.MIN_VALUE
    }
}

/**
 * يحوّل دفعات PCM (أي معدل وعدد قنوات) إلى أحادي 8000 ويكتبها في [store].
 *
 * [clockWindow] لتقدير الساعة: 1 عندما تكون أزمنة الدفعات محسوبة بدقة (مشغّلنا)، وأكبر من 1 عندما تكون
 * "لحظة القراءة" المتذبذبة (التقاط Echo): القراءة لا تسبق وصول الصوت أبدًا، فأصغر تقدير خلال النافذة هو الأدق.
 */
class PcmFeed(
    private val rate: Int,
    private val channels: Int,
    private val store: PcmStore,
    clockWindow: Int = 1,
) {
    private companion object {
        const val PHASES = 64
        const val GAP_NS = 400_000_000L
    }

    private val step = rate.toDouble() / PcmStore.RATE
    private val half = ceil(maxOf(step, 1.0) * 8).toInt()

    // مرشّح تمرير منخفض (sinc بنافذة Hann) محسوب مسبقًا لعدة أطوار كسرية
    private val taps: Array<FloatArray> = Array(PHASES) { p ->
        val frac = p.toDouble() / PHASES
        val fc = 3600.0 / maxOf(rate, PcmStore.RATE)
        val h = DoubleArray(2 * half) { j ->
            val x = (j - half + 1) - frac
            val s = if (abs(x) < 1e-9) 2 * fc else sin(2 * PI * fc * x) / (PI * x)
            s * (0.5 + 0.5 * cos(PI * x / half))
        }
        val sum = h.sum()
        FloatArray(2 * half) { (h[it] / sum).toFloat() }
    }

    private var buf = FloatArray(16384)
    private var bufStart = 0L // رقم الإطار الأول الموجود في buf
    private var bufLen = 0
    private var total = 0L
    private var outPos = (half - 1).toDouble() // موضع العينة التالية بوحدة إطارات الدخل

    private val bases = LongArray(maxOf(1, clockWindow))
    private var baseCount = 0
    private var baseNext = 0

    fun reset() {
        bufStart = 0L
        bufLen = 0
        total = 0L
        outPos = (half - 1).toDouble()
        baseCount = 0
        baseNext = 0
    }

    /** [endNs] زمن آخر إطار في الدفعة؛ [count] عدد العينات (كل القنوات). */
    fun add(endNs: Long, pcm: ShortArray, count: Int) {
        val frames = count / channels
        if (frames <= 0) return
        if (bufLen + frames > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, bufLen + frames))
        for (f in 0 until frames) {
            var s = 0
            for (c in 0 until channels) s += pcm[f * channels + c]
            buf[bufLen + f] = s.toFloat() / channels
        }
        bufLen += frames
        total += frames

        // الزمن المقابل للإطار رقم 0
        val base = endNs - (total * 1e9 / rate).toLong()
        var best = minBase()
        if (best != null && abs(base - best) > GAP_NS) {
            baseCount = 0
            baseNext = 0
        }
        bases[baseNext] = base
        baseNext = (baseNext + 1) % bases.size
        if (baseCount < bases.size) baseCount++
        best = minBase()!!

        val last = bufStart + bufLen - 1
        val room = last - half - 1 - outPos
        val possible = if (room < 0) 0 else (room / step).toInt() + 1
        if (possible > 0) {
            val out = FloatArray(possible)
            val firstPos = outPos
            for (k in 0 until possible) {
                val p = firstPos + k * step
                var i = p.toLong()
                var ph = ((p - i) * PHASES + 0.5).toInt()
                if (ph == PHASES) {
                    ph = 0
                    i++
                }
                val from = (i - half + 1 - bufStart).toInt()
                val h = taps[ph]
                var acc = 0f
                for (j in h.indices) acc += h[j] * buf[from + j]
                out[k] = acc
            }
            outPos = firstPos + possible * step
            store.write(best + (firstPos * 1e9 / rate).toLong(), out, possible)
        }
        // نتخلص من الإطارات التي لم نعد بحاجتها
        val drop = (outPos.toLong() - half - bufStart).toInt().coerceIn(0, bufLen)
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, bufLen - drop)
            bufLen -= drop
            bufStart += drop
        }
    }

    private fun minBase(): Long? {
        if (baseCount == 0) return null
        var m = Long.MAX_VALUE
        for (i in 0 until baseCount) if (bases[i] < m) m = bases[i]
        return m
    }
}
