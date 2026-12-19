package app.sadasync.guide

import app.sadasync.epg.TvGuide
import java.util.Locale

/** قناة ناقلة: الاسم قد يكون فارغًا (الموقع يخفيه خلف تحقق بشري)، وتبقى البلد والمعلّق والأقمار والترددات. */
data class GuideChannel(
    val name: String,
    val commentator: String,
    val country: String,
    val signals: List<String>,
)

data class GuideMatch(
    val sport: String,
    val league: String,
    val home: String,
    val away: String,
    val homeEn: String,
    val awayEn: String,
    val homeLogo: String,
    val awayLogo: String,
    val startMs: Long,
    val endMs: Long,
    val channels: List<GuideChannel>,
)

/** احتياطي: يبني القائمة من جدول beIN الموجود في TvGuide (بلا اتصال جديد) إن تعذّر الدليل الرئيسي. */
object GuideBuilder {
    private val BEIN_NUM = Regex("bein sport (\\d+)")
    private val GENERIC = setOf("", "sports general", "football", "sports news", "entertainment")

    fun build(all: List<TvGuide.Match>): List<GuideMatch> {
        class Acc(val m: TvGuide.Match, val nums: java.util.TreeSet<Int> = java.util.TreeSet())
        val groups = LinkedHashMap<String, Acc>()
        for (m in all) {
            if (m.away.isEmpty()) continue
            val nums = m.channels.mapNotNull { BEIN_NUM.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }
            if (nums.isEmpty()) continue
            groups.getOrPut(m.startMs.toString() + "|" + m.home.lowercase(Locale.US)) { Acc(m) }.nums.addAll(nums)
        }
        return groups.values.map {
            GuideMatch(
                sport = "",
                league = if (it.m.league.trim().lowercase(Locale.US) in GENERIC) "" else it.m.league.trim(),
                home = it.m.home, away = it.m.away, homeEn = it.m.home, awayEn = it.m.away,
                homeLogo = "", awayLogo = "",
                startMs = it.m.startMs, endMs = it.m.endMs,
                channels = it.nums.map { n -> GuideChannel("beIN Sport $n", "", "", emptyList()) },
            )
        }.sortedBy { it.startMs }
    }
}
