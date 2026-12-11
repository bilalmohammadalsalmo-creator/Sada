import app.sadasync.subs.*
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

var fails = 0
fun check(n: String, ok: Boolean, x: String = "") { println((if (ok) "PASS " else "FAIL ") + n + (if (x.isNotEmpty()) "  [$x]" else "")); if (!ok) fails++ }

fun main() {
    val ch = "Row: 0 _id=12, display_name=MBC 4, display_number=104\nRow: 1 _id=13, display_name=Rotana Cinema, display_number=105\nRow: 2 _id=14, display_name=beIN Movies 1 HD, display_number=\n"
    val m = EpgReader.parseChannels(ch)
    check("channels", m["rotana cinema"] == 13L && m["mbc 4"] == 12L && m["bein movies 1 hd"] == 14L, m.toString())
    val now = 1_700_000_000_000L
    val pr = "Row: 0 title=News, at 8, start_time_utc_millis=${now - 7200_000}, end_time_utc_millis=${now - 3600_000}, season_display_number=NULL, episode_display_number=NULL, episode_title=NULL\n" +
        "Row: 1 title=Breaking Bad, Part 2, start_time_utc_millis=${now - 1000}, end_time_utc_millis=${now + 3600_000}, season_display_number=2, episode_display_number=5, episode_title=Breakage\n"
    val p = EpgReader.parsePrograms(pr, now)
    check("programs", p != null && p.title == "Breaking Bad, Part 2" && p.season == 2 && p.episode == 5 && p.startMs == now - 1000, p.toString())
    check("programs none", EpgReader.parsePrograms(pr, now + 99_999_999) == null)

    val dir = File(System.getProperty("java.io.tmpdir"), "substest" + System.nanoTime()).apply { mkdirs() }
    val st = SubStore(dir)
    val cues = (0 until 5).map { Cue(it * 3000L, it * 3000L + 2000, "line $it") }
    st.saveOriginal("k", "en", cues)
    st.appendTranslated("k", 0, listOf("سطر 0", "سطر\nمزدوج"))
    st.appendTranslated("k", 3, listOf("سطر 3"))
    val e = st.load("k")!!
    check("store partial", e.lang == "en" && !e.done && e.translated[1] == "سطر\nمزدوج" && e.translated[2] == null && e.translated[3] == "سطر 3" && e.cues.size == 5)
    st.markDone("k", "en")
    check("store done", st.load("k")!!.done)

    // titleCache
    val gk = app.sadasync.subs.Guess("Any Human Heart", 2010, 1, null)
    check("title cache miss", st.loadTitle("x") == null)
    st.saveTitle("عنوان\tعربي", Guess("Central Intelligence", 2016, null, null))
    st.saveTitle("k2", gk)
    st.saveTitle("k2", gk.copy(year = 2011))
    check("title cache hit", st.loadTitle("k2")?.let { it.name == "Any Human Heart" && it.year == 2011 && it.season == 1 && it.episode == null } == true, st.loadTitle("k2").toString())

    var saved: Map<String, String>? = null
    val srv = ConfigServer("abc123", { mapOf("subdl" to "محفوظ") }, { saved = it }, 0)
    srv.start()
    fun http(path: String, method: String = "GET", body: String? = null): Pair<Int, String> {
        val c = URL("http://127.0.0.1:${srv.port}$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body.toByteArray()) } }
        val code = c.responseCode
        val txt = (if (code < 400) c.inputStream else c.errorStream).readBytes().toString(Charsets.UTF_8)
        return code to txt
    }
    val g = http("/abc123")
    check("cfg get", g.first == 200 && g.second.contains("مفتاح SubDL") && g.second.contains("محفوظ"))
    check("cfg wrong code", http("/zzz").first == 404)
    val pst = http("/abc123", "POST", "subdl=KEY%2B1&gemini=&model=gemini-x")
    check("cfg post", pst.first == 200 && saved?.get("subdl") == "KEY+1" && saved?.get("gemini") == "" && saved?.get("model") == "gemini-x", saved.toString())
    srv.close()
    println(if (fails == 0) "ALL OK" else "FAILS=$fails")
}
