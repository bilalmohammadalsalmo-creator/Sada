package app.sadasync.guide

import app.sadasync.epg.TvGuide
import java.util.Locale

/** مباراة واحدة مجمّعة من جدول beIN: القنوات العربية الناقلة لها مجموعة في صف واحد. */
data class GuideMatch(
    val league: String,
    val home: String,
    val away: String,
    val startMs: Long,
    val endMs: Long,
    val channels: List<String>,
)

/** يبني قائمة الدليل من جدول TvGuide الموجود (بلا أي اتصال جديد بالشبكة). */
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
            val key = m.startMs.toString() + "|" + m.home.lowercase(Locale.US)
            groups.getOrPut(key) { Acc(m) }.nums.addAll(nums)
        }
        return groups.values.map {
            GuideMatch(
                league = if (it.m.league.trim().lowercase(Locale.US) in GENERIC) "" else it.m.league.trim(),
                home = it.m.home,
                away = it.m.away,
                startMs = it.m.startMs,
                endMs = it.m.endMs,
                channels = it.nums.map { n -> "beIN Sport $n" },
            )
        }.sortedBy { it.startMs }
    }
}
