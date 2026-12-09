import app.sadasync.subs.*
import java.util.Random
fun synth(rnd: Random, totalMs: Long): List<Cue> { val o = ArrayList<Cue>(); var t = 20_000L; while (t < totalMs) { val d = 800L + rnd.nextInt(3200); o.add(Cue(t, t + d, "x")); t += d + 300 + rnd.nextInt(7000) }; return o }
fun capFor(rnd: Random, cuesForAudio: List<Cue>, pos: Long, winSec: Int, music: Boolean): BooleanArray {
    val rate = 16000; val n = winSec * rate; val pcm = ShortArray(n)
    val real = cuesForAudio.map { Cue(it.startMs + rnd.nextInt(500) - 250, it.endMs + rnd.nextInt(500) - 250, "") }.filter { it.endMs > it.startMs }
    val mask = Aligner.cueMask(real, pos, pos + winSec * 1000L)
    for (i in 0 until n) { val f = (i * 10L / rate).toInt().coerceAtMost(mask.size - 1)
        val v = rnd.nextGaussian() * 250 + (if (mask[f]) rnd.nextGaussian() * 6000 else 0.0) + (if (music) Math.sin(i * 0.05) * 2500 else 0.0)
        pcm[i] = v.coerceIn(-32000.0, 32000.0).toInt().toShort() }
    return Aligner.speechMask(pcm, n, rate)
}
fun main() {
    for (win in intArrayOf(30, 45, 60, 90, 120)) {
        val good = ArrayList<Pair<Double, Double>>(); val bad = ArrayList<Pair<Double, Double>>()
        for (t in 0 until 60) {
            val rnd = Random(77L + t * 13 + win)
            val mine = synth(rnd, 7_200_000); val other = synth(Random(999L + t), 7_200_000)
            val pos = 600_000L + rnd.nextInt(5_000_000); val music = t % 3 == 0
            val c1 = capFor(rnd, mine, pos, win, music)
            val r1 = Aligner.locate(c1, mine, pos - 600_000, pos + 600_000)!!
            if (Math.abs(r1.posMs - pos) <= 500) good.add(r1.z to (r1.score - r1.second))
            // قناة/فيلم آخر: الصوت من «other» والترجمة «mine»
            val c2 = capFor(rnd, other, pos, win, music)
            val r2 = Aligner.locate(c2, mine, pos - 600_000, pos + 600_000)!!
            bad.add(r2.z to (r2.score - r2.second))
        }
        fun mm(l: List<Pair<Double, Double>>, f: (Pair<Double, Double>) -> Double) = l.map(f).let { "%.1f..%.1f".format(it.min(), it.max()) }
        println("win=$win good(n=${good.size}) z=${mm(good) { it.first }} gap=${mm(good) { it.second }}  | bad z=${mm(bad) { it.first }} gap=${mm(bad) { it.second }}")
    }
}
