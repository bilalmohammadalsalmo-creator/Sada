package app.sadasync.sync

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * مطابقة موجتي صوت لإيجاد الفرق الزمني بينهما، حتى لو كان المعلّق مختلفًا: يكفي وجود صوت مشترك
 * (جمهور، صافرة، ضربات الكرة) من نفس بث الملعب. منطق صرف بلا أندرويد.
 *
 * 1) "تبييض" طيفي: كل خانة زمن/تردد تأخذ وزنًا متساويًا تقريبًا، فلا يطغى صوت المعلّق العالي على صوت الملعب.
 * 2) ارتباط متقاطع على مستوى العينة (عبر FFT)، فتتراكم آلاف العينات المشتركة في قمة واحدة واضحة.
 */
object AudioMatcher {

    /** [lag] بالعينات: win[t] ≈ hist[t − lag]. [z] وضوح القمة مقارنة ببقية القيم. */
    class Peak(val lag: Int, val z: Float)

    private const val FRAME = 512
    private const val HOP = 256
    private const val LOW_HZ = 150
    private const val HIGH_HZ = 3400
    private const val BETA = 0.9f

    fun whiten(x: FloatArray): FloatArray {
        val out = FloatArray(x.size)
        if (x.size < FRAME) return out
        val fft = Fft.of(FRAME)
        val re = FloatArray(FRAME)
        val im = FloatArray(FRAME)
        val win = FloatArray(FRAME) { sin(PI * (it + 0.5) / FRAME).toFloat() }
        val lo = LOW_HZ * FRAME / PcmStore.RATE
        val hi = HIGH_HZ * FRAME / PcmStore.RATE
        val mag = FloatArray(FRAME / 2 + 1)
        var start = -HOP
        while (start < x.size) {
            for (i in 0 until FRAME) {
                val j = start + i
                re[i] = if (j >= 0 && j < x.size) x[j] * win[i] else 0f
                im[i] = 0f
            }
            fft.transform(re, im, false)
            var mean = 0f
            for (k in lo..hi) {
                mag[k] = sqrt(re[k] * re[k] + im[k] * im[k])
                mean += mag[k]
            }
            mean /= (hi - lo + 1)
            // صمت أو بيانات مفقودة: لا نضخّم الضجيج
            val silent = mean < 4f
            for (k in 0..FRAME / 2) {
                val g = if (silent || k < lo || k > hi) 0f
                else 1f / Math.pow((mag[k] + 0.05f * mean).toDouble(), BETA.toDouble()).toFloat()
                re[k] *= g
                im[k] *= g
                if (k in 1 until FRAME / 2) {
                    re[FRAME - k] = re[k]
                    im[FRAME - k] = -im[k]
                }
            }
            fft.transform(re, im, true)
            for (i in 0 until FRAME) {
                val j = start + i
                if (j >= 0 && j < x.size) out[j] += re[i] * win[i] * 100f
            }
            start += HOP
        }
        return out
    }

    /**
     * يبحث عن أفضل lag في [minLag, maxLag].
     * [win] نافذة طولها W (مبيّضة)، و[hist] من المصدر الآخر (مبيّضة) تبدأ قبل بداية النافذة بمقدار [maxLag]
     * وطولها W + (maxLag − minLag).
     */
    fun match(win: FloatArray, hist: FloatArray, minLag: Int, maxLag: Int): Peak? {
        val w = win.size
        val span = maxLag - minLag
        require(hist.size == w + span) { "bad sizes ${hist.size} vs ${w + span}" }

        var ew = 0.0
        for (v in win) ew += v.toDouble() * v
        if (ew < 1e-6) return null
        val cum = DoubleArray(hist.size + 1)
        for (i in hist.indices) cum[i + 1] = cum[i] + hist[i].toDouble() * hist[i]
        val typical = cum[hist.size] / hist.size * w
        if (typical < 1e-9) return null

        var n = 1
        while (n < hist.size) n *= 2
        val fft = Fft.of(n)
        // إشارتان حقيقيتان في تحويل مركّب واحد: النافذة في الجزء الحقيقي والتاريخ في التخيلي
        val re = FloatArray(n)
        val im = FloatArray(n)
        win.copyInto(re)
        hist.copyInto(im)
        fft.transform(re, im, false)
        // R[k] = conj(W[k]) · H[k]
        var k = 0
        while (k <= n / 2) {
            val m = (n - k) % n
            val ar = re[k]
            val ai = im[k]
            val br = re[m]
            val bi = im[m]
            val wr = (ar + br) * 0.5f
            val wi = (ai - bi) * 0.5f
            val hr = (ai + bi) * 0.5f
            val hv = (br - ar) * 0.5f
            val xr = wr * hr + wi * hv
            val xi = wr * hv - wi * hr
            re[k] = xr
            im[k] = xi
            re[m] = xr
            im[m] = -xi
            k++
        }
        fft.transform(re, im, true)

        val score = FloatArray(span + 1)
        var best = 0f
        var bestM = -1
        for (m in 0..span) {
            val eh = cum[m + w] - cum[m]
            // نتجاهل المواضع التي أغلبها بيانات مفقودة
            if (eh < 0.5 * typical) continue
            val s = (re[m] / sqrt(ew * eh)).toFloat()
            score[m] = s
            if (abs(s) > abs(best)) {
                best = s
                bestM = m
            }
        }
        if (bestM < 0) return null
        var sum2 = 0.0
        var cnt = 0
        for (m in 0..span) {
            if (abs(m - bestM) <= 400 || score[m] == 0f) continue
            sum2 += score[m].toDouble() * score[m]
            cnt++
        }
        if (cnt < 1000) return null
        val sigma = sqrt(sum2 / cnt)
        return Peak(maxLag - bestM, (abs(best) / sigma).toFloat())
    }
}

/** تحويل فورييه سريع (radix-2) بجداول محفوظة لكل حجم. */
class Fft private constructor(private val n: Int) {
    private val cosT = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }
    private val sinT = FloatArray(n / 2) { sin(2 * PI * it / n).toFloat() }

    fun transform(re: FloatArray, im: FloatArray, inverse: Boolean) {
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        val sign = if (inverse) 1f else -1f
        var len = 2
        while (len <= n) {
            val half = len / 2
            val stride = n / len
            for (k in 0 until half) {
                val wr = cosT[k * stride]
                val wi = sign * sinT[k * stride]
                var a = k
                while (a < n) {
                    val b = a + half
                    val tr = re[b] * wr - im[b] * wi
                    val ti = re[b] * wi + im[b] * wr
                    re[b] = re[a] - tr
                    im[b] = im[a] - ti
                    re[a] += tr
                    im[a] += ti
                    a += len
                }
            }
            len *= 2
        }
        if (inverse) {
            val s = 1f / n
            for (i in 0 until n) {
                re[i] *= s
                im[i] *= s
            }
        }
    }

    companion object {
        private val cache = HashMap<Int, Fft>()

        @Synchronized
        fun of(n: Int): Fft = cache.getOrPut(n) { Fft(n) }
    }
}
