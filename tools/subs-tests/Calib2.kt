import app.sadasync.subs.*
import java.util.Random
fun synth(rnd: Random, totalMs: Long): List<Cue> { val o = ArrayList<Cue>(); var t = 20_000L; while (t < totalMs) { val d = 800L + rnd.nextInt(3200); o.add(Cue(t, t + d, "x")); t += d + 300 + rnd.nextInt(7000) }; return o }
/** صوت البث: الفيلم يمر بسرعة s (ثوانٍ فيلم لكل ثانية بث) والكلام = أسطر الفيلم مع انحراف وموسيقى. */
fun capture(rnd: Random, audioCues: List<Cue>, moviePos: Long, winSec: Int, s: Double, music: Boolean): BooleanArray {
    val rate = 16000; val n = winSec * rate; val pcm = ShortArray(n)
    val real = audioCues.map { Cue((it.startMs / s).toLong() + rnd.nextInt(500) - 250, (it.endMs / s).toLong() + rnd.nextInt(500) - 250, "") }.filter { it.endMs > it.startMs }
    val mask = Aligner.cueMask(real, (moviePos / s).toLong(), (moviePos / s).toLong() + winSec * 1000L)
    for (i in 0 until n) { val f = (i * 10L / rate).toInt().coerceAtMost(mask.size - 1)
        val v = rnd.nextGaussian() * 250 + (if (mask[f]) rnd.nextGaussian() * 6000 else 0.0) + (if (music) Math.sin(i * 0.05) * 2500 else 0.0)
        pcm[i] = v.coerceIn(-32000.0, 32000.0).toInt().toShort() }
    return Aligner.speechMask(pcm, n, rate)
}
fun main() {
    // 1) هل ينهار الارتباط عند 25fps؟ (بدون بحث عن نسبة) وهل يصلحه البحث؟
    for (win in intArrayOf(60, 120)) {
        var plainOk = 0; var scaledOk = 0; var scaleOk = 0; val N = 30
        for (t in 0 until N) {
            val rnd = Random(300L + t * 11 + win); val cues = synth(rnd, 7_200_000)
            val s = 25.0 / 23.976; val pos = 900_000L + rnd.nextInt(4_000_000)
            val cap = capture(rnd, cues, pos, win, s, t % 3 == 0)
            val p = Aligner.locate(cap, cues, pos - 900_000, pos + 900_000)!!
            if (Math.abs(p.posMs - pos) <= 800) plainOk++
            val sc = Aligner.locateScaled(cap, cues, pos - 900_000, pos + 900_000)!!
            if (Math.abs(sc.best.posMs - pos) <= 800) scaledOk++
            if (Math.abs(sc.scale - s) < 1e-6) scaleOk++
        }
        println("نافذة $win ث بسرعة 25fps: بدون نسبة صحيح $plainOk/$N ، مع بحث النسب صحيح $scaledOk/$N (النسبة الصحيحة $scaleOk)")
    }
    // 2) معايرة العتبات على كل الفرضيات: صحيح بسرعة 1.0 أو 25fps، وخاطئ (محتوى مختلف)
    for (win in intArrayOf(60, 90, 120)) {
        val good = ArrayList<Pair<Double, Double>>(); val bad = ArrayList<Pair<Double, Double>>()
        for (t in 0 until 50) {
            val rnd = Random(900L + t * 17 + win); val mine = synth(rnd, 7_200_000); val other = synth(Random(5000L + t), 7_200_000)
            val s = if (t % 2 == 0) 1.0 else 25.0 / 23.976; val pos = 900_000L + rnd.nextInt(4_000_000); val music = t % 3 == 0
            val g = Aligner.locateScaled(capture(rnd, mine, pos, win, s, music), mine, pos - 900_000, pos + 900_000)!!
            if (Math.abs(g.best.posMs - pos) <= 800) good.add(g.best.z to g.best.gap)
            val b = Aligner.locateScaled(capture(rnd, other, pos, win, s, music), mine, pos - 900_000, pos + 900_000)!!
            bad.add(b.best.z to b.best.gap)
        }
        fun mm(l: List<Pair<Double, Double>>, f: (Pair<Double, Double>) -> Double) = l.map(f).sorted().let { "%.1f..%.1f".format(it.first(), it.last()) }
        println("win=$win good(n=${good.size}/50) z=${mm(good) { it.first }} gap=${mm(good) { it.second }} | bad z=${mm(bad) { it.first }} gap=${mm(bad) { it.second }}")
    }
}
