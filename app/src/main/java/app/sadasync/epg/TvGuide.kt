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
    private const val URL_JSON = "https://raw.githubusercontent.com/bilalmohammadalsalmo-creator/Sada/main/epg/Bien.json"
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
                            val remote = parseJson(download(URL_JSON, "en"))
                            val bundled = bundled()
                            list = if ((remote.maxOfOrNull { it.endMs } ?: 0L) >= (bundled.maxOfOrNull { it.endMs } ?: 0L)) remote else bundled
                            src = if (list === remote) "ملف الجدول (الإنترنت)" else "ملف الجدول (المضمّن)"
                        } catch (e: Exception) {
                            AppLog.d("epg json failed: $e")
                            try { list = bundled(); src = "ملف الجدول (المضمّن)" } catch (_: Exception) {}
                        }
                        if (list.none { it.endMs > now }) {
                            // ملف الجدول انتهت صلاحيته: المصدر القديم احتياطيًا
                            try {
                                val old = parse(download(URL_GUIDE, "en"))
                                if (old.isNotEmpty()) { list = old; src = "live-feed" }
                            } catch (e: Exception) { AppLog.d("live-feed failed: $e") }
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

    // ------------------------------------------------------------ جدول beIN من ملف Bien.json

    private fun bundled(): List<Match> =
        app.sadasync.App.instance.assets.open("bein_epg.json").bufferedReader(Charsets.UTF_8).use { parseJson(it.readText()) }

    private fun canon(s: String) = s.lowercase(Locale.US).replace("sports", "sport").replace(Regex("\\s+"), " ").trim()

    private fun isoMs(s: String): Long {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.parse(s.substring(0, 19))?.time ?: 0L
    }

    /** يقبل الصيغة الكاملة لملف Bien.json (rows[].data...) والصيغة المختصرة المضمّنة. الأوقات من startDate/endDate (UTC). */
    fun parseJson(text: String): List<Match> {
        val t = text.trim()
        val arr = if (t.startsWith("[")) org.json.JSONArray(t) else org.json.JSONObject(t).optJSONArray("rows") ?: return emptyList()
        val out = ArrayList<Match>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val d = r.optJSONObject("data")
            val title = r.optString("title").ifEmpty { d?.optJSONObject("Title")?.optString("English") ?: "" }
            val chan = r.optString("channel").ifEmpty { d?.optString("ChannelName") ?: "" }
            val cat = r.optString("category").ifEmpty { d?.optJSONObject("Category")?.optString("English") ?: "" }
            val sd = r.optString("startDate"); val ed = r.optString("endDate")
            if (title.isEmpty() || chan.isEmpty() || sd.length < 19 || ed.length < 19) continue
            val s = try { isoMs(sd) } catch (_: Exception) { continue }
            val e = try { isoMs(ed) } catch (_: Exception) { continue }
            if (e <= s) continue
            val name = title.substringBefore(" - ").trim()
            val teams = name.split(" vs ", " @ ")
            val (home, away) = if (teams.size == 2) teams[0].trim() to teams[1].trim() else name to ""
            out.add(Match(cat, home, away, s, setOf(canon(chan)), e))
        }
        return out
    }

    /** قناة الجدول المقابلة للصوتية: «Anis Sport 3» و«FoX FM 3» ← «bein sport 3»، «Anis Max 2» ← «bein sport max 2». */
    fun channelFor(audioName: String): String? {
        val n = audioName.lowercase(Locale.US)
        if (Regex("kass|live|shahid|shasha|thm8h|italy|\\bde\\b").containsMatchIn(n)) return null
        val num = Regex("\\d+").find(n)?.value ?: return null
        return when {
            n.contains("max") -> "bein sport max $num"
            n.contains("xtra") -> "bein sport xtra $num"
            Regex("\\ben\\b").containsMatchIn(n) -> "bein sport en $num"
            Regex("\\bfr\\b").containsMatchIn(n) -> "bein sport fr $num"
            n.contains("sport") || Regex("\\bfm\\s*\\d").containsMatchIn(n) -> "bein sport $num"
            else -> null
        }
    }

    private fun label(m: Match) = if (m.away.isEmpty()) m.home else m.home + " vs " + m.away

    private fun fmt(ms: Long): String {
        val cal = Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply { timeInMillis = ms }
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    private fun current(audioName: String?, nowMs: Long): Match? {
        if (audioName == null) return null
        val ch = channelFor(audioName) ?: return null
        val mine = matches.value.filter { m -> m.channels.any { c -> canon(c) == ch } }.sortedBy { it.startMs }
        fun end(m: Match) = if (m.endMs > 0) m.endMs else m.startMs + DURING_MS
        return mine.firstOrNull { nowMs >= it.startMs && nowMs <= end(it) }
            ?: mine.firstOrNull { it.startMs > nowMs && it.startMs - nowMs <= BEFORE_MS }
            ?: mine.firstOrNull { it.startMs > nowMs && it.startMs - nowMs <= UPCOMING_MS }
    }

    /** اسم المباراة الجارية (أو القادمة قريبًا) لهذه الصوتية، أو فارغ إن لم يوجد. */
    fun titleFor(audioName: String?, nowMs: Long = System.currentTimeMillis()): String =
        current(audioName, nowMs)?.let { label(it) } ?: ""

    /** وقت البداية والنهاية «HH:mm - HH:mm» بتوقيت الجهاز، أو فارغ. */
    fun timeFor(audioName: String?, nowMs: Long = System.currentTimeMillis()): String =
        current(audioName, nowMs)?.let { if (it.endMs > 0) fmt(it.startMs) + " - " + fmt(it.endMs) else fmt(it.startMs) } ?: ""

    /** نص واحد (الوقت ثم المباراة) للشريط والشارة. */
    fun textFor(audioName: String?, nowMs: Long = System.currentTimeMillis()): String {
        val m = current(audioName, nowMs) ?: return ""
        val tm = if (m.endMs > 0) fmt(m.startMs) + "-" + fmt(m.endMs) else fmt(m.startMs)
        return tm + "  " + label(m)
    }
}
