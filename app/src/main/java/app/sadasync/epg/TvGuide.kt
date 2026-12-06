package app.sadasync.epg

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
    data class Match(val league: String, val home: String, val away: String, val startMs: Long, val channels: Set<String>)

    private const val URL_GUIDE = "https://live-feed.net/tv-guide"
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
                        val list = parse(download())
                        if (list.isNotEmpty()) {
                            matches.value = list
                            lastOkMs = now
                            status.value = "حُدِّث الجدول: ${list.size} مباراة"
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

    private fun download(): String {
        val c = URL(URL_GUIDE).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) SadaApp")
            c.setRequestProperty("Accept-Language", "en")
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
        val live = mine.firstOrNull { m -> nowMs >= m.startMs - BEFORE_MS && nowMs <= m.startMs + DURING_MS }
        if (live != null) return live.home + " vs " + live.away
        val next = mine.filter { m -> m.startMs > nowMs && m.startMs - nowMs <= UPCOMING_MS }.minByOrNull { m -> m.startMs }
        if (next == null) return ""
        val cal = Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply { timeInMillis = next.startMs }
        return String.format(Locale.US, "%02d:%02d  %s vs %s", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), next.home, next.away)
    }
}
