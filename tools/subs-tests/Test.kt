import app.sadasync.subs.*
import app.sadasync.subs.MiniJson.obj
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

var fails = 0
fun check(name: String, ok: Boolean, extra: String = "") { println((if (ok) "PASS " else "FAIL ") + name + (if (extra.isNotEmpty()) "  [$extra]" else "")); if (!ok) fails++ }

fun synthCues(rnd: Random, totalMs: Long): List<Cue> {
    val out = ArrayList<Cue>(); var t = 20_000L
    while (t < totalMs) { val d = 800L + rnd.nextInt(3200); out.add(Cue(t, t + d, "x")); t += d + 300 + rnd.nextInt(7000) }
    return out
}

fun main() {
    // MiniJson
    val j = MiniJson.parse("""{"a":[1,2.5,"x\nا"],"b":{"c":true,"d":null}}""").obj()!!
    check("json", (j["a"] as List<*>)[2] == "x\nا" && (j["b"] as Map<*, *>)["c"] == true)

    // Srt
    val srt = "﻿1\r\n00:00:01,000 --> 00:00:03,500\r\n<i>Hello</i>\r\nworld\r\n\r\n2\r\n00:01:00.250 --> 00:01:02,000\r\n{\\an8}Second\r\n\r\n3\r\n00:02:00,000 --> 00:02:01,000\r\n\r\n"
    val cues = Srt.parse(srt)
    check("srt parse", cues.size == 2 && cues[0].text == "Hello\nworld" && cues[1].startMs == 60_250L && cues[1].text == "Second", cues.toString())
    check("srt roundtrip", Srt.parse(Srt.write(cues)) == cues)
    check("cueAt", Srt.cueAt(cues, 2000) == 0 && Srt.cueAt(cues, 4000) == -1 && Srt.cueAt(cues, 61000) == 1)
    val ar = "مرحبا بالعالم".toByteArray(charset("windows-1256"))
    check("decode cp1256", Srt.decode(ar, "ar") == "مرحبا بالعالم")
    check("decode utf8", Srt.decode("مرحبا".toByteArray(), "ar") == "مرحبا")

    // TitleGuess
    fun g(s: String) = TitleGuess.parse(s)
    check("title movie year", g("The Dark Knight (2008)").let { it.name == "The Dark Knight" && it.year == 2008 && !it.isSeries }, g("The Dark Knight (2008)").toString())
    check("title SxE", g("Breaking Bad S02E05 HD").let { it.name == "Breaking Bad" && it.season == 2 && it.episode == 5 }, g("Breaking Bad S02E05 HD").toString())
    check("title ar series", g("مسلسل: التأسيس عثمان الموسم 3 الحلقة ١٢").let { it.season == 3 && it.episode == 12 && it.name == "التأسيس عثمان" }, g("مسلسل: التأسيس عثمان الموسم 3 الحلقة ١٢").toString())
    check("title ar movie prefix", g("فيلم: الجزيرة (2007)").let { it.name == "الجزيرة" && it.year == 2007 }, g("فيلم: الجزيرة (2007)").toString())
    check("title ep only", g("Friends Ep 7").let { it.season == 1 && it.episode == 7 && it.name == "Friends" }, g("Friends Ep 7").toString())
    check("title key stable", g("Inception 2010").key() == g("Inception (2010)").key())

    // SubDL
    val url = SubDl.searchUrl("K", Guess("Fight Club", 1999, null, null), "AR,EN")
    check("subdl url", url.contains("film_name=Fight+Club") && url.contains("type=movie") && url.contains("year=1999") && url.contains("languages=AR%2CEN"), url)
    val resp = """{"status":true,"results":[],"subtitles":[{"release_name":"Fight.Club.1999.1080p","name":"SUBDL::x","lang":"EN","url":"/subtitle/1-2.zip","season":0,"episode":0},{"release_name":"Fight.Club.BluRay","lang":"AR","url":"/subtitle/3-4.zip"}]}"""
    val hits = SubDl.parseHits(resp)
    check("subdl parse", hits.size == 2 && hits[1].lang == "ar")
    check("pick arabic first", HitPicker.pick(hits, Guess("Fight Club", 1999, null, null))?.lang == "ar")
    // رد حقيقي من SubDL (المفتاح مستبدل بـ KEY)
    val real = SubDl.parseHits(java.io.File("fixtures/subdl_fightclub.json").readText())
    check("real parse", real.size == 10 && real.all { it.lang == "ar" } && real.none { it.url.isEmpty() }, real.map { it.lang }.toString())
    check("real pick human", HitPicker.pick(real, Guess("Fight Club", 1999, null, null))?.author != "SUBDL AI", HitPicker.pick(real, Guess("Fight Club", 1999, null, null))?.author ?: "")
    check("normLang", listOf("Turkish", "TR", "spanish", "German", "arabic", "EN").map { SubDl.normLang(it) } == listOf("tr", "tr", "es", "de", "ar", "en"))
    val zb = ByteArrayOutputStream(); ZipOutputStream(zb).use { z -> z.putNextEntry(ZipEntry("a.nfo")); z.write(1); z.closeEntry(); z.putNextEntry(ZipEntry("Movie.srt")); z.write(srt.toByteArray()); z.closeEntry() }
    check("unzip srt", Srt.parse(SubDl("k").unzipSrt(zb.toByteArray(), "en")).size == 2)

    // Gemini
    val reply = """{"candidates":[{"content":{"parts":[{"text":"[\"مرحبا\",\"وداعا\"]"}]}}]}"""
    check("gemini reply", Gemini.parseArray(Gemini.replyText(reply)) == listOf("مرحبا", "وداعا"))
    check("gemini fenced", Gemini.parseArray("```json\n[\"a\"]\n```") == listOf("a"))
    check("gemini title", Gemini.parseTitle("""{"title":"The Island","year":2005,"type":"movie","season":null,"episode":null}""", g("الجزيرة"))?.name == "The Island")
    check("gemini title other", Gemini.parseTitle("""{"title":"News","type":"other"}""", g("نشرة")) == null)
    check("prompt count", Gemini.translatePrompt("Arabic", emptyList(), listOf("a", "b")).contains("exactly 2 items"))

    // Aligner: صوت اصطناعي كامل (PCM) -> قناع كلام -> تحديد الموضع
    val rate = 16000
    for (winSec in intArrayOf(30, 60, 120)) {
        var ok = 0; var tooFar = 0; val trials = 40
        var zOk = 0.0; var zBad = 0.0
        for (trial in 0 until trials) {
            val rnd = Random(1000L + trial * 7 + winSec)
            val total = 2L * 3600_000
            val all = synthCues(rnd, total)
            val truePos = 600_000L + rnd.nextInt(5_000_000)
            val n = winSec * rate
            val pcm = ShortArray(n)
            // الكلام الحقيقي = الأسطر مع انحراف عشوائي ±250ms لكل سطر + 6% كلام بلا ترجمة
            val dur = winSec * 1000L
            val real = ArrayList<Cue>()
            for (c in all) { val a = c.startMs + rnd.nextInt(500) - 250; val b = c.endMs + rnd.nextInt(500) - 250; if (b > a) real.add(Cue(a, b, "")) }
            val mask = Aligner.cueMask(real, truePos, truePos + dur)
            val music = rnd.nextInt(3) == 0 // ثلث التجارب فيها موسيقى خلفية مستمرة
            for (i in 0 until n) {
                val f = (i * 1000L / rate / Aligner.RES_MS).toInt().coerceAtMost(mask.size - 1)
                val base = rnd.nextGaussian() * 250
                val sp = if (mask[f]) rnd.nextGaussian() * 6000 else 0.0
                val mu = if (music) Math.sin(i * 0.05) * 2500 else 0.0
                pcm[i] = (base + sp + mu).coerceIn(-32000.0, 32000.0).toInt().toShort()
            }
            val cap = Aligner.speechMask(pcm, n, rate)
            val r = Aligner.locate(cap, all, truePos - 600_000, truePos + 600_000)
            if (r != null) {
                val err = Math.abs(r.posMs - truePos)
                if (err <= 500) { ok++; zOk += r.z } else { tooFar++; zBad += r.z }
            }
        }
        println("نافذة ${winSec}s: صحيح ضمن 0.5s = $ok/$trials ، خطأ = $tooFar ، z وسطي للصحيح=${"%.1f".format(if (ok > 0) zOk / ok else 0.0)} وللخاطئ=${"%.1f".format(if (tooFar > 0) zBad / tooFar else 0.0)}")
    }
    // عدم وجود ارتباط: صوت لا علاقة له
    run {
        val rnd = Random(5); val all = synthCues(rnd, 7_200_000)
        val cap = BooleanArray(600) { rnd.nextInt(10) < 6 }
        val r = Aligner.locate(cap, all, 0, 3_000_000)!!
        println("عشوائي: z=${"%.1f".format(r.z)}")
    }
    println(if (fails == 0) "ALL OK" else "FAILS=$fails")
}
