package app.sadasync.subs

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * يحدد موضع الفيلم الحالي بمقارنة «هل في كلام؟» الملتقط من صوت الريسيفر مع أوقات أسطر الترجمة.
 * كل الإشارات بدقة [RES_MS] مللي ثانية. منطق صرف بلا أندرويد.
 */
object Aligner {
    const val RES_MS = 100

    /** إشارة كلام من PCM أحادي: طاقة كل إطار، ثم عتبة تكيفية فوق ضجيج الخلفية. */
    fun speechMask(pcm: ShortArray, count: Int, rate: Int): BooleanArray {
        val frame = rate * RES_MS / 1000
        val n = count / frame
        if (n <= 0) return BooleanArray(0)
        val db = DoubleArray(n)
        for (f in 0 until n) {
            var s = 0.0
            val o = f * frame
            for (i in 0 until frame) { val v = pcm[o + i].toDouble(); s += v * v }
            val rms = sqrt(s / frame) / 32768.0
            db[f] = if (rms < 1e-6) -120.0 else 20 * log10(rms)
        }
        val sorted = db.sortedArray()
        val floor = sorted[(n * 0.2).toInt().coerceIn(0, n - 1)]
        val top = sorted[(n * 0.9).toInt().coerceIn(0, n - 1)]
        // إن كان الصوت كله بنفس المستوى تقريبًا فلا معلومة فيه
        if (top - floor < 6.0) return BooleanArray(n)
        val thr = floor + max(6.0, (top - floor) * 0.35)
        val raw = BooleanArray(n) { db[it] > thr }
        // سدّ الفجوات القصيرة (< 300ms) بين كلمتين، وإزالة النتوءات (< 200ms)
        val out = raw.copyOf()
        var i = 0
        while (i < n) {
            if (!raw[i]) {
                var j = i
                while (j < n && !raw[j]) j++
                if (i > 0 && j < n && j - i <= 3) for (k in i until j) out[k] = true
                i = j
            } else i++
        }
        i = 0
        while (i < n) {
            if (out[i]) {
                var j = i
                while (j < n && out[j]) j++
                if (j - i <= 1) for (k in i until j) out[k] = false
                i = j
            } else i++
        }
        return out
    }

    /** إشارة الأسطر على المجال [fromMs, toMs): true حيث يوجد سطر ظاهر. */
    fun cueMask(cues: List<Cue>, fromMs: Long, toMs: Long): BooleanArray {
        val n = ((toMs - fromMs) / RES_MS).toInt().coerceAtLeast(0)
        val m = BooleanArray(n)
        for (c in cues) {
            if (c.endMs < fromMs || c.startMs >= toMs) continue
            val a = ((max(c.startMs, fromMs) - fromMs) / RES_MS).toInt()
            val b = ((min(c.endMs, toMs) - fromMs) / RES_MS).toInt().coerceAtMost(n)
            for (k in a until b) m[k] = true
        }
        return m
    }

    class Result(val posMs: Long, val score: Double, val z: Double, val second: Double) {
        val gap: Double get() = score - second
    }

    /**
     * قرار القفل. المعايرة من محاكاة (50 تجربة لكل طول، بسرعة 1.0 و25fps، مع البحث عن 7 نسب):
     * 60 ث: الصحيح z 5.2..7.4 وفجوة 0.3..0.5، والخاطئ z حتى 4.8 وفجوة حتى 0.2.
     * 90 ث: الصحيح z>=6.3، والخاطئ z<=4.3. 120 ث: الصحيح z>=7.5، والخاطئ z<=4.6.
     * أقل من 60 ثانية لا يكفي. المحاكاة أنظف من الواقع، فلا تخفّض العتبات دون تجربة على جهاز.
     */
    fun confident(r: Result, windowSec: Int): Boolean =
        windowSec >= 60 && r.z >= (if (windowSec >= 90) 5.5 else 5.0) && r.gap >= 0.25

    /**
     * يبحث عن موضع [cap] ضمن الفيلم. [searchFromMs]..[searchToMs] هو مجال بداية النافذة المحتمل.
     * النتيجة: زمن الفيلم عند أول عينة من [cap]. z = بُعد أفضل نتيجة عن متوسط كل النتائج بالانحرافات المعيارية.
     */
    fun locate(cap: BooleanArray, cues: List<Cue>, searchFromMs: Long, searchToMs: Long): Result? {
        val n = cap.size
        if (n < 100) return null // أقل من 10 ثوانٍ لا تكفي
        val from = max(0L, searchFromMs)
        val to = max(from + n * RES_MS, searchToMs + n * RES_MS)
        val ref = cueMask(cues, from, to)
        val positions = ref.size - n
        if (positions <= 0) return null
        // ±1 بدل 0/1 كي تُحسب الصمتات المتطابقة أيضًا
        val c = IntArray(n) { if (cap[it]) 1 else -1 }
        val prefix = IntArray(ref.size + 1)
        for (i in ref.indices) prefix[i + 1] = prefix[i] + (if (ref[i]) 1 else -1)
        val scores = DoubleArray(positions)
        var sum = 0.0
        var sum2 = 0.0
        var best = -1
        for (p in 0 until positions) {
            var s = 0
            for (k in 0 until n) s += c[k] * (if (ref[p + k]) 1 else -1)
            val v = s.toDouble() / n
            scores[p] = v
            sum += v; sum2 += v * v
            if (best < 0 || v > scores[best]) best = p
        }
        val mean = sum / positions
        val sd = sqrt(max(1e-9, sum2 / positions - mean * mean))
        // أفضل نتيجة تبعد 3 ثوانٍ على الأقل عن الأفضل: لقياس عدم الالتباس
        var second = -1.0
        val guard = 30
        for (p in 0 until positions) if (kotlin.math.abs(p - best) > guard && scores[p] > second) second = scores[p]
        return Result(from + best.toLong() * RES_MS, scores[best], (scores[best] - mean) / sd, second)
    }

    /**
     * القنوات الفضائية تبث الأفلام غالبًا بسرعة 25 إطار/ث بينما ترجمات البلوراي لـ23.976 (أسرع بـ4.27%)،
     * فتنزاح الأسطر ثوانيَ خلال دقيقتين وينهار الارتباط. نجرّب عدة نسب سرعة (فيلم/بث).
     */
    val SCALES = doubleArrayOf(1.0, 25.0 / 23.976, 23.976 / 25.0, 24.0 / 23.976, 23.976 / 24.0, 25.0 / 24.0, 24.0 / 25.0)

    class Scaled(val best: Result, val scale: Double, val table: List<Pair<Double, Result>>)

    /** يحدد الموضع (بزمن الفيلم) والنسبة معًا. النسبة = ثواني الفيلم لكل ثانية بث. */
    fun locateScaled(cap: BooleanArray, cues: List<Cue>, fromMs: Long, toMs: Long, scales: DoubleArray = SCALES): Scaled? {
        val table = ArrayList<Pair<Double, Result>>()
        for (sc in scales) {
            val cs = if (sc == 1.0) cues else cues.map { Cue((it.startMs / sc).toLong(), (it.endMs / sc).toLong(), "") }
            val r = locate(cap, cs, (fromMs / sc).toLong(), (toMs / sc).toLong()) ?: continue
            table.add(sc to Result((r.posMs * sc).toLong(), r.score, r.z, r.second))
        }
        val best = table.maxByOrNull { it.second.z } ?: return null
        return Scaled(best.second, best.first, table)
    }
}
