package app.sadasync.guide

import org.json.JSONTokener
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * يقرأ صفحة live-feed.net/tv-guide كما يقدّمها الموقع للجميع: القائمة كاملة موجودة في وسم JSON داخل الصفحة،
 * فيها المباريات والمعلّقون والأقمار والترددات. أسماء القنوات يخفيها الموقع خلف تحقق بشري، فلا نقرؤها.
 * منطق صرف بلا أندرويد. أوقات الصفحة بتوقيت الرياض (GMT+3).
 */
object LiveFeedParser {
    const val BASE = "https://live-feed.net"

    private val INITIAL = Regex("""<script type="application/json" id="initial">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
    private val SPORT = Regex("""data-sport-section="([^"]*)"""")
    // الموقع يضيف أحيانًا فئة ثانية (sch-match sch-match-warm)، وبدونها كانت تضيع نحو ثلث المباريات
    private val ARTICLE = Regex("""<article class="sch-match[ "]""")
    private val LEAGUE_AR = Regex("""data-league-title-ar="([^"]*)"""")
    private val LEAGUE_EN = Regex("""data-league-title="([^"]*)"""")
    private val FULL = Regex("""data-full-channels="([^"]*)"""")
    private val DATE = Regex("""data-server-date="(\d{4})-(\d{2})-(\d{2})"""")
    private val TIME = Regex("""data-server-time="(\d{1,2}):(\d{2})"""")
    private val NEXT = Regex("""data-server-next-day="(\d)"""")
    private val TEAM = Regex("""<span class="sch-i18n-name" data-i18n-en="([^"]*)" data-i18n-ar="([^"]*)">""")
    private val LOGO = Regex("""<span class="sch-compact-team-logo"><img [^>]*?src="([^"]*)"""")
    private val ROW = "<div class=\"sch-ch-row\">"
    private val NAME = Regex("""<div class="sch-ch-name"><strong>(.*?)</strong></div>""", RegexOption.DOT_MATCHES_ALL)
    private val COMM = Regex("""sch-ch-commentator">([^<]*)<""")
    private val COUNTRY = Regex("""sch-row-icon-country"><img [^>]*?alt="([^"]*)"""")
    private const val COVER = "<div class=\"sch-ch-coverage\">"
    private val SAT = Regex("""sch-ch-sat-name">([^<]*)<""")
    private val TP = Regex("""sch-ch-tp">([^<]*)<""")
    private val GROUP = Regex("""sch-sat-group-label">([^<]*)<""")
    private val TAGS = Regex("<[^>]*>")
    private val MASK = Regex("•+")

    private val SPORT_AR = mapOf(
        "football" to "كرة القدم", "basketball" to "كرة السلة", "tennis" to "التنس",
        "volleyball" to "الكرة الطائرة", "other" to "رياضات أخرى",
    )

    fun parse(page: String): List<GuideMatch> {
        val raw = INITIAL.find(page)?.groupValues?.get(1)?.trim() ?: return emptyList()
        val html = try { JSONTokener(raw).nextValue() as? String } catch (e: Exception) { null } ?: return emptyList()

        val sports = SPORT.findAll(html).map { it.range.first to it.groupValues[1] }.toList()
        val starts = ARTICLE.findAll(html).map { it.range.first }.toList()
        val out = ArrayList<GuideMatch>()
        for ((i, s) in starts.withIndex()) {
            val a = html.substring(s, if (i + 1 < starts.size) starts[i + 1] else html.length)
            val d = DATE.find(a) ?: continue
            val t = TIME.find(a) ?: continue
            val teams = TEAM.findAll(a).take(2).toList()
            if (teams.size < 2) continue
            val logos = LOGO.findAll(a).take(2).map { logoUrl(it.groupValues[1]) }.toList()
            val sportKey = sports.lastOrNull { it.first < s }?.second ?: "other"
            // data-server-date هو تاريخ المباراة الفعلي بتوقيت الرياض؛ علامة next-day للعرض فقط ولا تُضاف عليه (كانت تدفع مباريات 20 إلى 21)
            val start = startMs(d.groupValues[1].toInt(), d.groupValues[2].toInt(), d.groupValues[3].toInt(), t.groupValues[1].toInt(), t.groupValues[2].toInt(), false)
            out.add(
                GuideMatch(
                    sport = SPORT_AR[sportKey] ?: sportKey,
                    league = unescape(LEAGUE_AR.find(a)?.groupValues?.get(1) ?: LEAGUE_EN.find(a)?.groupValues?.get(1) ?: ""),
                    home = unescape(teams[0].groupValues[2].ifEmpty { teams[0].groupValues[1] }),
                    away = unescape(teams[1].groupValues[2].ifEmpty { teams[1].groupValues[1] }),
                    homeEn = unescape(teams[0].groupValues[1]),
                    awayEn = unescape(teams[1].groupValues[1]),
                    homeLogo = logos.getOrElse(0) { "" },
                    awayLogo = logos.getOrElse(1) { "" },
                    startMs = start,
                    endMs = 0L,
                    channels = channels(a),
                )
            )
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun channels(a: String): List<GuideChannel> {
        val full = FULL.find(a)?.groupValues?.get(1)
        val h = if (full == null) a else (try { JSONTokener(unescape(full)).nextValue() as? String } catch (e: Exception) { null } ?: return emptyList())
        val labels = GROUP.findAll(h).map { it.range.first to unescape(it.groupValues[1].trim()) }.toList()
        val parts = h.split(ROW)
        val res = ArrayList<GuideChannel>()
        var pos = parts[0].length
        val seen = HashSet<String>()
        for (k in 1 until parts.size) {
            val r = parts[k]
            val at = pos
            pos += ROW.length + r.length
            val rawName = NAME.find(r)?.groupValues?.get(1)?.replace(TAGS, "")?.trim().orEmpty()
            val name = if (rawName.isEmpty() || MASK.matches(rawName)) "" else unescape(rawName)
            val comm = unescape(COMM.find(r)?.groupValues?.get(1).orEmpty().replace("🎤", "").trim())
            val country = unescape(COUNTRY.find(r)?.groupValues?.get(1).orEmpty())
            val label = labels.lastOrNull { it.first < at }?.second.orEmpty()
            val sig = ArrayList<String>()
            for (chunk in r.split(COVER).drop(1)) {
                val sat = SAT.find(chunk)?.groupValues?.get(1)?.trim().orEmpty().ifEmpty { label }
                val tp = TP.find(chunk)?.groupValues?.get(1)?.trim().orEmpty()
                val line = (sat + "  " + tp).trim()
                if (line.isNotEmpty() && line !in sig) sig.add(line)
            }
            if (sig.isEmpty() && r.contains("sch-online-badge")) sig.add("عبر الإنترنت")
            val key = name + "|" + comm + "|" + country + "|" + sig.joinToString(";")
            if (seen.add(key)) res.add(GuideChannel(name, comm, country, sig))
        }
        return res
    }

    /** شعار الموقع: المسار القديم يُستبدل بنسخة webp الأصغر التي تستعملها صفحته. */
    private fun logoUrl(src: String): String {
        val p = src.substringBefore('?')
        return if (p.startsWith("/static/schedule-icons/") && Regex("""\.(png|jpe?g|webp)$""", RegexOption.IGNORE_CASE).containsMatchIn(p)) {
            BASE + p.replace("/schedule-icons/", "/staging-design/icons17/") + ".webp"
        } else if (p.startsWith("/")) BASE + p else ""
    }

    private fun startMs(y: Int, mo: Int, d: Int, hh: Int, mm: Int, nextDay: Boolean): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+3"), Locale.US)
        cal.clear()
        cal.set(y, mo - 1, d, hh, mm, 0)
        if (nextDay) cal.add(Calendar.DAY_OF_MONTH, 1)
        return cal.timeInMillis
    }

    private fun unescape(s: String): String =
        s.replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
}
