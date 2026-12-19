package app.sadasync.guide

/** مباراة واحدة من دليل live-feed. الوقت المعروض بتوقيت الرياض كما في الموقع، و[startMs] هو اللحظة الفعلية. */
data class GuideMatch(
    val day: String,
    val sport: String,
    val country: String,
    val league: String,
    val home: String,
    val away: String,
    val time: String,
    val startMs: Long,
    val channel: String,
    val commentator: String,
    val channelCount: Int,
)

data class GuideDay(val id: String)

data class GuideData(
    val days: List<GuideDay>,
    val matches: List<GuideMatch>,
    val fetchedMs: Long,
)
