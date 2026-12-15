package app.sadasync.epg

import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * جدول المباريات من صفحة live-feed.net/tv-guide: لكل مباراة الفريقان ووقت البداية والقنوات الناقلة.
 * يُحمَّل دوريًا، ويُستعمل لعرض اسم المباراة الجارية لكل صوتية (مربوطة بقناتها مثل Bein Sport 1).
 */
object TvGuide {
    data class Match(val league: String, val home: String, val away: String, val startMs: Long, val channels: Set<String>, val endMs: Long = 0L)

    private const val URL_GUIDE = "https://live-feed.net/tv-guide"
    private const val URL_BEIN = "https://www.beinsports.com/ar-mena/%D8%AC%D8%AF%D9%88%D9%84-%D8%A7%D9%84%D8%A8%D8%AB"
    private const val REFRESH_MS = 30 * 60 * 1000L
    private const val BEFORE_MS = 15 * 60 * 1000L    // نعرض المباراة قبل بدايتها بربع ساعة
    private const val DURING_MS = 135 * 60 * 1000L   // وبعدها حتى ساعتين وربع
    private const val UPCOMING_MS = 6 * 60 * 60 * 1000L

    val matches = MutableStateFlow<List<Match>>(emptyList())
    val status = MutableStateFlow("لم يُحدَّث الجدول بعد")
    /** يتغيّر كل دقيقة ليعيد واجهة المكتبة حساب المباراة الجارية. */
    val tick = MutableStateFlow(0)

    private var started = false

    fun start(scope: CoroutineScope) {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            var lastOkMs = 0L
            var lastTryMs = 0L
            while (true) {
                val now = System.currentTimeMillis()
                val due = if (lastOkMs > 0) now - lastOkMs >= REFRESH_MS else now - lastTryMs >= 5 * 60 * 1000L
                if (due) {
                    lastTryMs = now
                    try {
                        var list = emptyList<Match>()
                        var src = ""
                        try {
                            list = parseBein(download(URL_BEIN, "ar"))
                            src = "beIN"
                        } catch (e: Exception) {
                            AppLog.d("bein guide failed: $e")
                        }
                        if (list.isEmpty()) {
                            // صفحة beIN لا تحوي الجدول (تُبنى بجافاسكربت) أو تعذّر تحميلها: المصدر القديم احتياطيًا
                            list = parse(download(URL_GUIDE, "en"))
                            src = "live-feed"
                        }
                        if (list.isNotEmpty()) {
                            matches.value = list
                            lastOkMs = now
                            status.value = "حُدِّث الجدول من $src: ${list.size} مباراة"
                        } else {
                            status.value = "الجدول فارغ (ربما تغيّر شكل الصفحة)"
                        }
                    } catch (e: Exception) {
                        status.value = "تعذّر تحميل الجدول: ${e.message}"
                    }
                }
                tick.value = tick.value + 1
                delay(60_000)
            }
        }
    }

    private fun download(url: String, lang: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) SadaApp")
            c.setRequestProperty("Accept-Language", lang)
            if (c.responseCode >= 400) throw java.io.IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader(Charsets.UTF_8).use { r -> r.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun unescape(s: String): String {
        var t = s
        repeat(2) {
            t = t.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'").replace("&amp;", "&")
        }
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            if (i + 5 < t.length + 0 && t[i] == '\\' && t[i + 1] == 'u') {
                val hex = t.substring(i + 2, i + 6)
                val code = hex.toIntOrNull(16)
                if (code != null) { sb.append(code.toChar()); i += 6; continue }
            }
            sb.append(t[i]); i++
        }
        return sb.toString()
    }

    private val chanRx = Regex("<div class=\\\\?\"sch-ch-name\\\\?\"><strong>(.*?)</strong>")
    private val dateRx = Regex("data-server-date=\"([^\"]*)\" data-server-time=\"([^\"]*)\" data-server-next-day=\"(\\d)\"")

    /** يحلّل صفحة الجدول؛ وقت الصفحة بتوقيت GMT+3. */
    fun parse(html: String): List<Match> {
        val out = ArrayList<Match>()
        val parts = html.split("<article class=\"sch-match")
        for (i in 1 until parts.size) {
            val a = parts[i].substringBefore("</article>")
            val league = Regex("data-league-title=\"([^\"]*)\"").find(a)?.groupValues?.get(1) ?: ""
            val d = dateRx.find(a) ?: continue
            val teams = Regex("data-i18n-en=\"([^\"]*)\"").findAll(a).map { it.groupValues[1] }.toList()
            if (teams.size < 2) continue
            val full = Regex("data-full-channels=\"(.*?)\" data-server-date", RegexOption.DOT_MATCHES_ALL).find(a)?.groupValues?.get(1)
            val chans = LinkedHashSet<String>()
            if (full != null) chanRx.findAll(unescape(full)).forEach { chans.add(it.groupValues[1].trim()) }
            Regex("<div class=\"sch-ch-name\"><strong>(.*?)</strong>").findAll(a.substringAfter("data-server-date")).forEach { chans.add(it.groupValues[1].trim()) }
            val ymd = d.groupValues[1].split("-")
            val hm = d.groupValues[2].split(":")
            if (ymd.size != 3 || hm.size < 2) continue
            val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+3"), Locale.US)
            cal.clear()
            cal.set(ymd[0].toInt(), ymd[1].toInt() - 1, ymd[2].toInt(), hm[0].toInt(), hm[1].toInt(), 0)
            if (d.groupValues[3] == "1") cal.add(Calendar.DAY_OF_MONTH, 1)
            out.add(Match(league, teams[0], teams[1], cal.timeInMillis, chans))
        }
        return out
    }

    // ------------------------------------------------------------ جدول beIN (صفحة جدول البث الرسمية)

    private val timeTok = Regex("^\\d{1,2}:\\d{2}$")
    private val chanTok = Regex("^beIN SPORTS (\\d+)$", RegexOption.IGNORE_CASE)

    private fun tokens(html: String): List<String> {
        val body = html.substringAfter("<body", html)
            .replace(Regex("<script.*?</script>|<style.*?</style>", RegexOption.DOT_MATCHES_ALL), "")
        return Regex(">([^<>]+)<").findAll(body).map { unescape(it.groupValues[1]).replace("&nbsp;", " ").trim() }
            .filter { it.isNotEmpty() }.toList()
    }

    private class Raw(val ch: String, val league: String, val title: String, val sh: Int, val sm: Int, val eh: Int, val em: Int, val live: Boolean)

    private fun rawItems(tok: List<String>): List<Raw> {
        val out = ArrayList<Raw>()
        var ch: String? = null
        var i = 0
        while (i < tok.size) {
            val t = tok[i]
            val cm = chanTok.find(t)
            if (cm != null) { ch = "bein sport " + cm.groupValues[1]; i++; continue }
            if (ch != null && i >= 1 && i + 1 < tok.size && timeTok.matches(t) && timeTok.matches(tok[i + 1]) && !timeTok.matches(tok[i - 1])) {
                val title = tok[i - 1]
                val live = i >= 2 && tok[i - 2] == "مباشر"
                val lg = if (live) tok.getOrNull(i - 3) ?: "" else tok.getOrNull(i - 2) ?: ""
                val s = t.split(":"); val e = tok[i + 1].split(":")
                out.add(Raw(ch, lg, title, s[0].toInt(), s[1].toInt(), e[0].toInt(), e[1].toInt(), live))
                i += 2; continue
            }
            i++
        }
        return out
    }

    private fun build(raw: List<Raw>, tz: TimeZone, nowMs: Long): List<Match> {
        val out = ArrayList<Match>()
        val lastMin = HashMap<String, Int>()
        val day = HashMap<String, Int>()
        for (r in raw) {
            val startMin = r.sh * 60 + r.sm
            val prev = lastMin[r.ch]
            var d = day[r.ch] ?: 0
            if (prev != null && startMin < prev) d++
            lastMin[r.ch] = startMin
            day[r.ch] = d
            val cal = Calendar.getInstance(tz, Locale.US)
            cal.timeInMillis = nowMs
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            cal.set(Calendar.HOUR_OF_DAY, r.sh); cal.set(Calendar.MINUTE, r.sm)
            cal.add(Calendar.DAY_OF_MONTH, d)
            // أول عنصر يسبق الآن بكثير: هو في الغد لا اليوم؛ ويبعد عنه بأكثر من 12 ساعة قبل الآن: أمس
            if (prev == null) {
                if (cal.timeInMillis - nowMs > 12 * 3_600_000L) { cal.add(Calendar.DAY_OF_MONTH, -1); day[r.ch] = -1 }
            }
            val start = cal.timeInMillis
            var end = start + ((r.eh * 60 + r.em) - startMin).let { if (it <= 0) it + 1440 else it } * 60_000L
            val teams = r.title.substringBefore(" - ").split(" vs ")
            if (teams.size != 2) continue
            out.add(Match(r.league, teams[0].trim(), teams[1].trim(), start, setOf(r.ch), end))
        }
        return out
    }

    /**
     * يحلّل صفحة جدول beIN الرسمية: لكل قناة beIN SPORTS N قائمة برامجها بأوقات البداية والنهاية.
     * منطقة التوقيت غير معلومة، فنختارها بحيث يقع الوقت الحالي داخل البرامج الأولى (الجارية) لأغلب القنوات.
     */
    fun parseBein(html: String, nowMs: Long = System.currentTimeMillis()): List<Match> {
        val raw = rawItems(tokens(html))
        if (raw.isEmpty()) return emptyList()
        // الصفحة تبدأ لكل قناة بالبرنامج الجاري الآن: نختار المنطقة الزمنية التي يقع فيها الآن داخل أغلب هذه البرامج الأولى
        val firsts = raw.groupBy { it.ch }.values.map { it.first() }
        val offsets = intArrayOf(3, 0, 2, 1, 4, 5, 6, -4, -5)
        var chosen = TimeZone.getTimeZone("GMT+3")
        var bestHits = -1
        for (h in offsets) {
            val tz = TimeZone.getTimeZone(if (h >= 0) "GMT+$h" else "GMT$h")
            val hits = build(firsts, tz, nowMs).count { nowMs >= it.startMs && nowMs <= it.endMs }
            if (hits > bestHits) { bestHits = hits; chosen = tz }
        }
        return build(raw, chosen, nowMs)
    }

    private fun norm(s: String) = s.lowercase(Locale.US).replace(Regex("\\s+"), " ").trim()

    /** قناة الجدول المقابلة للصوتية: «Anis Sport 3» ← «Bein Sport 3». */
    fun channelFor(audioName: String): String? {
        val m = Regex("sport\\s*(\\d+)", RegexOption.IGNORE_CASE).find(audioName) ?: return null
        return "bein sport ${m.groupValues[1]}"
    }

    /** نص المباراة الجارية (أو القادمة قريبًا) لهذه الصوتية، أو فارغ إن لم يوجد. */
    fun textFor(audioName: String?, nowMs: Long = System.currentTimeMillis()): String {
        if (audioName == null) return ""
        val ch = channelFor(audioName)
        if (ch == null) return ""
        val mine = matches.value.filter { m -> m.channels.any { c -> norm(c) == ch } }
        val live = mine.firstOrNull { m -> nowMs >= m.startMs - BEFORE_MS && nowMs <= (if (m.endMs > 0) m.endMs else m.startMs + DURING_MS) }
        if (live != null) return live.home + " vs " + live.away
        val next = mine.filter { m -> m.startMs > nowMs && m.startMs - nowMs <= UPCOMING_MS }.minByOrNull { m -> m.startMs }
        if (next == null) return ""
        val cal = Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply { timeInMillis = next.startMs }
        return String.format(Locale.US, "%02d:%02d  %s vs %s", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), next.home, next.away)
    }
}
