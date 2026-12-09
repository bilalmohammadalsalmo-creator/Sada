package app.sadasync.subs

data class Guess(val name: String, val year: Int?, val season: Int?, val episode: Int?) {
    val isSeries: Boolean get() = season != null || episode != null
    val hasLatin: Boolean get() = name.any { it in 'A'..'Z' || it in 'a'..'z' }

    /** مفتاح تخزين ثابت لنفس العنوان. */
    fun key(): String = (name.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "_") +
        (year?.let { "_$it" } ?: "") + (season?.let { "_s$it" } ?: "") + (episode?.let { "_e$it" } ?: "")).take(80)
}

/** يستخرج اسم الفيلم/المسلسل والموسم والحلقة من عنوان البرنامج كما يظهر في الـ EPG. */
object TitleGuess {
    private val sxe = Regex("[Ss](\\d{1,2})\\s*[Ee](\\d{1,3})")
    private val arSeason = Regex("(?:الموسم|موسم)\\s*(\\d{1,2})")
    private val arEp = Regex("(?:الحلقة|حلقة|ح)\\s*[:.]?\\s*(\\d{1,3})")
    private val enEp = Regex("(?:\\bEp(?:isode)?\\.?\\s*|\\bE)(\\d{1,3})\\b", RegexOption.IGNORE_CASE)
    private val enSeason = Regex("\\bSeason\\s*(\\d{1,2})\\b", RegexOption.IGNORE_CASE)
    private val yearParen = Regex("[\\(\\[]\\s*((?:19|20)\\d{2})\\s*[\\)\\]]")
    private val yearTail = Regex("\\s((?:19|20)\\d{2})\\s*$")
    private val junk = Regex("[\\(\\[]\\s*(?:HD|FHD|UHD|4K|SD|مترجم|مدبلج|جديد|حصري|اعادة|إعادة|\\+1[0-9])\\s*[\\)\\]]|\\b(?:HD|FHD|UHD|4K)\\b", RegexOption.IGNORE_CASE)
    private val prefix = Regex("^\\s*(?:فيلم|مسلسل|الفيلم|المسلسل|سهرة|Movie|Film|Series)\\s*[:\\-–]?\\s*", RegexOption.IGNORE_CASE)

    private fun digits(s: String): String {
        // أرقام عربية-هندية إلى لاتينية
        val sb = StringBuilder()
        for (c in s) sb.append(if (c in '٠'..'٩') ('0' + (c - '٠')) else if (c in '۰'..'۹') ('0' + (c - '۰')) else c)
        return sb.toString()
    }

    fun parse(raw: String): Guess {
        var t = digits(raw).trim()
        var season: Int? = null
        var ep: Int? = null
        sxe.find(t)?.let { season = it.groupValues[1].toInt(); ep = it.groupValues[2].toInt(); t = t.replace(it.value, " ") }
        if (season == null) arSeason.find(t)?.let { season = it.groupValues[1].toInt(); t = t.replace(it.value, " ") }
        if (season == null) enSeason.find(t)?.let { season = it.groupValues[1].toInt(); t = t.replace(it.value, " ") }
        if (ep == null) arEp.find(t)?.let { ep = it.groupValues[1].toInt(); t = t.replace(it.value, " ") }
        if (ep == null) enEp.find(t)?.let { ep = it.groupValues[1].toInt(); t = t.replace(it.value, " ") }
        var year: Int? = null
        yearParen.find(t)?.let { year = it.groupValues[1].toInt(); t = t.replace(it.value, " ") }
        if (year == null) yearTail.find(t)?.let { year = it.groupValues[1].toInt(); t = t.removeRange(it.range) }
        t = junk.replace(t, " ")
        t = prefix.replace(t, "")
        t = t.replace(Regex("[\\-–:|/]+\\s*$"), "").replace(Regex("\\s+"), " ").trim()
        // مسلسل بلا موسم صريح: نعتبره الموسم 1 ليصح البحث
        if (ep != null && season == null) season = 1
        return Guess(t, year, season, ep)
    }
}
