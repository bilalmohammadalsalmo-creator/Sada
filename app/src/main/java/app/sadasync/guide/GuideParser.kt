package app.sadasync.guide

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * يحلّل صفحة live-feed.net/tv-guide كما تصل من الخادم (القائمة فقط: البطولات والمباريات والقناة الرئيسية والمعلّق).
 * منطق صرف بلا أندرويد. أوقات الصفحة بتوقيت الرياض (GMT+3).
 */
object GuideParser {
    private val DAY_BTN = Regex("""<button[^>]*data-day="(\d{4}-\d{2}-\d{2})"[^>]*aria-pressed="(true|false)"[^>]*>""")
    private val HEADER = Regex("""<span>([^<]*)</span><h2>([^<]*)</h2>""")
    private val COUNT = Regex("""data-channel-count="(\d+)"""")
    private val CLUB = Regex("""<span class="club">.*?<bdi>(.*?)</bdi>""", RegexOption.DOT_MATCHES_ALL)
    private val TIME = Regex("""<time[^>]*>\s*(\d{1,2}):(\d{2})\s*</time>""")
    private val STATION = Regex("""<span class="station">.*?<bdi>(.*?)</bdi>""", RegexOption.DOT_MATCHES_ALL)
    private val VOICE = Regex("""<span class="voice">\s*<bdi>(.*?)</bdi>""", RegexOption.DOT_MATCHES_ALL)

    fun parse(html: String, nowMs: Long = System.currentTimeMillis()): GuideData {
        val dayIds = ArrayList<String>()
        var active: String? = null
        DAY_BTN.findAll(html).forEach {
            val id = it.groupValues[1]
            if (id !in dayIds) dayIds.add(id)
            if (it.groupValues[2] == "true" && active == null) active = id
        }
        val day = active ?: dayIds.firstOrNull() ?: ""

        val out = ArrayList<GuideMatch>()
        val groups = html.split("<section class=\"competition-group\"")
        for (gi in 1 until groups.size) {
            val g = groups[gi]
            val h = HEADER.find(g)
            val sc = unescape(h?.groupValues?.get(1) ?: "").split("·").map { it.trim() }
            val sport = sc.getOrElse(0) { "" }
            val country = sc.getOrElse(1) { "" }
            val league = unescape(h?.groupValues?.get(2) ?: "").trim()
            val fixtures = g.split("<li class=\"fixture\">")
            for (fi in 1 until fixtures.size) {
                val f = fixtures[fi].substringBefore("</li>")
                val clubs = CLUB.findAll(f).map { unescape(it.groupValues[1]).trim() }.toList()
                if (clubs.size < 2) continue
                val t = TIME.find(f) ?: continue
                val hh = t.groupValues[1].toInt()
                val mm = t.groupValues[2].toInt()
                out.add(
                    GuideMatch(
                        day = day,
                        sport = sport,
                        country = country,
                        league = league,
                        home = clubs[0],
                        away = clubs[1],
                        time = String.format(Locale.US, "%02d:%02d", hh, mm),
                        startMs = startMs(day, hh, mm),
                        channel = unescape(STATION.find(f)?.groupValues?.get(1) ?: "").trim(),
                        commentator = unescape(VOICE.find(f)?.groupValues?.get(1) ?: "").trim(),
                        channelCount = COUNT.find(f)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
                    )
                )
            }
        }
        out.sortBy { it.startMs }
        return GuideData(dayIds.map { GuideDay(it) }, out, nowMs)
    }

    private fun startMs(day: String, hh: Int, mm: Int): Long {
        val p = day.split("-")
        if (p.size != 3) return 0L
        val y = p[0].toIntOrNull() ?: return 0L
        val mo = p[1].toIntOrNull() ?: return 0L
        val d = p[2].toIntOrNull() ?: return 0L
        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+3"), Locale.US)
        cal.clear()
        cal.set(y, mo - 1, d, hh, mm, 0)
        return cal.timeInMillis
    }

    private fun unescape(s: String): String =
        s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}
