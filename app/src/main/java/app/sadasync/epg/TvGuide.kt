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
    private const val API_BASE = "https://www.beinsports.com/api/opta/tv-event"
    private const val URL_JSON = "https://raw.githubusercontent.com/bilalmohammadalsalmo-creator/Sada/main/epg/Bien.json"
    private const val REFRESH_MS = 15 * 60 * 1000L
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
                        var why = ""
                        // 1) واجهة beIN الرسمية مباشرة: النافذة تُحسب من الوقت الحالي (من قبل 6 ساعات إلى بعد 3 أيام)
                        try {
                            val api = parseJson(download(beinApiUrl(now), "ar", browser = true))
                            if (api.isNotEmpty()) { list = api; src = "beIN (مباشر)" }
                            else { why = "الرابط المباشر رجّع 0 مباراة"; AppLog.d("bein api: no matches") }
                        } catch (e: Exception) {
                            why = "الرابط المباشر فشل: ${e.message}"
                            AppLog.d("bein api failed: $e")
                        }
                        // 2) ملف Bien.json على GitHub أو المضمّن في التطبيق
                        if (list.isEmpty()) {
                            try {
                                val remote = parseJson(download(URL_JSON, "en"))
                                val bundled = bundled()
                                list = if ((remote.maxOfOrNull { it.endMs } ?: 0L) >= (bundled.maxOfOrNull { it.endMs } ?: 0L)) remote else bundled
                                src = if (list === remote) "ملف الجدول (الإنترنت)" else "ملف الجدول (المضمّن)"
                            } catch (e: Exception) {
                                AppLog.d("epg json failed: $e")
                                try { list = bundled(); src = "ملف الجدول (المضمّن)" } catch (_: Exception) {}
                            }
                        }
                        if (list.none { it.endMs > now }) {
                            // ملف الجدول انتهت صلاحيته: المصدر القديم احتياطيًا
                            try {
                                val old = parse(download(URL_GUIDE, "en"))
                                if (old.isNotEmpty()) { list = old; src = "live-feed" }
                            } catch (e: Exception) { AppLog.d("live-feed failed: $e") }
                        }
                        if (list.isNotEmpty()) {
                            buildIndex(list)
                            matches.value = list
                            lastOkMs = now
                            status.value = "حُدِّث الجدول من $src: ${list.size} مباراة" + (if (why.isNotEmpty()) "\n($why)" else "")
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

    private val BEIN_CHANNEL_IDS = listOf(
        "7836FEA9-6B39-4A1A-8352-DC5FCB97A16C",
        "FD1DD7DD-1E7B-4AA2-8682-BFA17338E653",
        "8AEA2426-D451-4BA5-BF48-114A1F04B1A8",
        "DB9361E8-B3EB-4D6F-9A82-75B5F09E2F92",
        "964E6246-CA95-410B-82C4-EA75DD979435",
        "E24D9C11-A8B4-4C7F-AD3E-B3364FB6D5A2",
        "A892063B-A5D9-4199-95AC-6A214515FA6B",
        "0F8D20A4-D46C-4B18-9242-8E7B3E978FF8",
        "5C08D9D3-C713-4F1F-947E-87C761428B9B",
        "7B558284-F996-4123-9584-1E5D01844270",
        "84F7E0C1-D47A-4444-BBA8-C50BB8D2C5A8",
        "67DD49E9-E3A2-4B3A-94B8-88C620A4DFB1",
        "E3B37FA0-E582-45B2-BB8E-516E1A714EF6",
        "27E67022-B943-4913-9AF3-AFD3DAC9854B",
        "CDF1A4C8-26DD-4C33-A239-F729A3B09295",
        "7A8040D9-7BAF-477E-B9F7-8BAB88F677E8",
        "51D28C47-7B79-4007-81A3-BFDF9BC65A3B",
        "9ABD32F9-C6D9-4DD5-B936-2C7E6546292E",
        "1752F091-A114-4629-BED4-46E0BB488A24",
        "CD634732-20D1-4137-94E7-939DE93D056D",
        "522050CE-EBD3-43EA-B636-42B034FDC05C",
        "8C1EC4FC-35E6-4866-A75D-37FCFAE18839",
        "846C79D6-18F8-4A4D-ACFA-2C18DCCB6398",
        "93000494-0DF8-4107-AF0E-1C99D3DBB2EC",
        "9B969275-E59C-4DD1-8FCA-8B01EAE04909",
        "2FB43094-3598-43C1-A3BA-44BFB40092E0",
        "008F0EA9-FCD9-4E8C-849A-913979E7450A",
        "7783DC02-4527-4094-9EE3-CDA8E093E4EB",
        "5B15611A-5F9D-4EF0-89A6-677C9CA2BD5D",
        "F7215920-CCF9-4DBB-8B9D-152E232FA549",
        "DC04009D-7E18-4D1C-BA7F-7269B8F8D065"
    )

    private fun isoUtc(ms: Long): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date(ms))
    }

    /** رابط واجهة beIN للأحداث: من قبل الآن بـ6 ساعات حتى بعد الآن بـ72 ساعة. */
    private fun beinApiUrl(nowMs: Long): String {
        val sb = StringBuilder("https://www.beinsports.com/api/opta/tv-event?searchKey=")
        sb.append("&startBefore=").append(java.net.URLEncoder.encode(isoUtc(nowMs + 72 * 3_600_000L), "UTF-8"))
        sb.append("&endAfter=").append(java.net.URLEncoder.encode(isoUtc(nowMs - 6 * 3_600_000L), "UTF-8"))
        sb.append("&limit=3000")
        BEIN_CHANNEL_IDS.forEach { sb.append("&channelIds=").append(it) }
        return sb.toString()
    }

    private fun download(url: String, lang: String, browser: Boolean = false): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            if (browser) {
                // الموقع قد يرفض الطلبات التي لا تشبه المتصفح: نرسل ترويسات متصفح عادية
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
                c.setRequestProperty("Accept", "application/json, text/plain, */*")
                c.setRequestProperty("Referer", "https://www.beinsports.com/ar-mena/")
                c.setRequestProperty("Origin", "https://www.beinsports.com")
            } else {
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) SadaApp")
            }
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

    private val WS = Regex("\\s+")
    private val SKIP_RE = Regex("kass|live|shahid|shasha|thm8h|italy|\\bde\\b")
    private val EN_RE = Regex("\\ben\\b")
    private val FR_RE = Regex("\\bfr\\b")
    private val FM_RE = Regex("\\bfm\\s*\\d")
    private val NUM_RE = Regex("\\d+")

    private fun canon(s: String) = s.lowercase(Locale.US).replace("sports", "sport").replace(WS, " ").trim()

    private val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    private fun isoMs(s: String): Long = synchronized(isoFmt) { isoFmt.parse(s.substring(0, 19))?.time ?: 0L }

    /** يقبل الصيغة الكاملة لملف Bien.json (rows[].data...) والصيغة المختصرة المضمّنة. الأوقات من startDate/endDate (UTC). */
    fun parseJson(text: String): List<Match> {
        val t = text.trim()
        val arr = if (t.startsWith("[")) org.json.JSONArray(t) else org.json.JSONObject(t).optJSONArray("rows") ?: return emptyList()
        val out = ArrayList<Match>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val d = r.optJSONObject("data")
            val title = r.optString("title").ifEmpty { d?.optJSONObject("Title")?.optString("English") ?: "" }
            val chObj = r.optJSONObject("channel")
            val chan = (if (chObj != null) chObj.optJSONObject("data")?.optString("Name") ?: "" else r.optString("channel"))
                .ifEmpty { d?.optString("ChannelName") ?: "" }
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
        if (SKIP_RE.containsMatchIn(n)) return null
        // قنوات الماكس: بلا جدول مباريات
        if (n.contains("max")) return null
        val num = NUM_RE.find(n)?.value ?: return null
        return when {
            n.contains("xtra") -> "bein sport xtra $num"
            EN_RE.containsMatchIn(n) -> "bein sport en $num"
            FR_RE.containsMatchIn(n) -> "bein sport fr $num"
            n.contains("sport") || FM_RE.containsMatchIn(n) -> "bein sport $num"
            else -> null
        }
    }

    private fun label(m: Match) = if (m.away.isEmpty()) m.home else m.home + " vs " + m.away

    private fun fmt(ms: Long): String {
        val cal = Calendar.getInstance(TimeZone.getDefault(), Locale.US).apply { timeInMillis = ms }
        return String.format(Locale.US, "%02d:%02d", cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    // ذاكرة مؤقتة: كان الحساب يُعاد لكل صفّ في كل إعادة رسم على الخيط الرئيسي فيعلّق التطبيق
    private var cacheList: List<Match>? = null
    private var cacheMin = -1L
    private val cache = HashMap<String, Match?>()

    private fun current(audioName: String?, nowMs: Long): Match? {
        if (audioName == null) return null
        val list = matches.value
        val min = nowMs / 60_000L
        synchronized(cache) {
            if (cacheList !== list || cacheMin != min) { cache.clear(); cacheList = list; cacheMin = min }
            if (cache.containsKey(audioName)) return cache[audioName]
            val r = computeCurrent(audioName, nowMs, list)
            cache[audioName] = r
            return r
        }
    }

    // فهرس جاهز: قناة ← مبارياتها مرتبة. يُبنى مرة واحدة لكل تحميل (على خيط الشبكة) بدل الفلترة بالـregex لكل صف
    private var indexFor: List<Match>? = null
    private var indexMap: Map<String, List<Match>> = emptyMap()

    private fun buildIndex(all: List<Match>): Map<String, List<Match>> {
        val m = HashMap<String, ArrayList<Match>>()
        for (x in all) for (c in x.channels) m.getOrPut(canon(c)) { ArrayList() }.add(x)
        m.values.forEach { it.sortBy { x -> x.startMs } }
        synchronized(this) { indexFor = all; indexMap = m }
        return m
    }

    private fun computeCurrent(audioName: String, nowMs: Long, all: List<Match>): Match? {
        val ch = channelFor(audioName) ?: return null
        val idx = synchronized(this) { if (indexFor === all) indexMap else null } ?: buildIndex(all)
        val mine = idx[ch] ?: return null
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

    // ------------------------------------------------------------ مطابقة المباراة بعنوان شريط الريسيفر

    private val TEAM_SPLIT = Regex("\\s+(?:–|—|-|vs\\.?|v|x)\\s+", RegexOption.IGNORE_CASE)
    private val BEIN_NUM = Regex("bein sport \\d+")
    private val STOP = setOf("fc", "cf", "sc", "ac", "as", "afc", "club", "the", "and", "city", "united", "real", "de", "del", "la", "el", "sv", "fk", "bk")

    /** فريقا العنوان («FC Bayern – Werder» أو «Leeds-Fulham» أو «Match: A vs B»)، أو null. */
    fun teamsOfTitle(title: String): Pair<String, String>? = teamsOf(title)

    private fun teamsOf(title: String): Pair<String, String>? {
        var t = title
        val mi = t.indexOf("match:", ignoreCase = true)
        if (mi >= 0) t = t.substring(mi + 6)
        t = t.trim()
        var parts = t.split(TEAM_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
        // الريسيفر يكتب أحيانًا بلا مسافات: «Leeds-Fulham»
        if (parts.size < 2) parts = t.split(Regex("\\s*[–—-]\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val a = parts[parts.size - 2].substringAfterLast(':').trim()
        val b = parts[parts.size - 1].substringBefore(':').trim()
        return if (a.isEmpty() || b.isEmpty()) null else a to b
    }

    fun tokensOf(s: String): Set<String> = tokens(s)
    fun simOf(a: Set<String>, b: Set<String>): Double = sim(a, b)

    private fun tokens(s: String): Set<String> {
        val n = java.text.Normalizer.normalize(s.lowercase(Locale.US), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace("munchen", "munich").replace("muenchen", "munich")
        return n.split(Regex("[^a-z]+")).filter { it.length >= 3 && it !in STOP }.toSet()
    }

    private fun sim(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val hit = a.count { x -> b.any { y -> x == y || (x.length >= 4 && y.length >= 4 && (x.startsWith(y) || y.startsWith(x))) } }
        return hit.toDouble() / minOf(a.size, b.size)
    }

    /**
     * يبحث في جدول beIN عن المباراة المكتوبة في شريط الريسيفر (أي قناة، حتى لو كانت غير beIN).
     * يعيد المباراة الجارية الآن (أو التي توشك) بأفضل تطابق للفريقين، أو null.
     */
    fun findByTitle(title: String, nowMs: Long = System.currentTimeMillis()): Match? {
        val (ta, tb) = teamsOf(title) ?: return null
        val a = tokens(ta); val b = tokens(tb)
        var best: Match? = null
        var bestScore = 0.0
        for (m in matches.value) {
            if (m.channels.none { BEIN_NUM.matches(canon(it)) }) continue
            val end = if (m.endMs > 0) m.endMs else m.startMs + DURING_MS
            if (nowMs < m.startMs - 20 * 60_000L || nowMs > end + 10 * 60_000L) continue
            val h = tokens(m.home); val w = tokens(m.away)
            val s1 = minOf(sim(a, h), sim(b, w))
            val s2 = minOf(sim(a, w), sim(b, h))
            val sc = maxOf(s1, s2)
            if (sc > bestScore) { bestScore = sc; best = m }
        }
        return if (bestScore >= 0.5) best else null
    }

    /** رقم قناة beIN للمباراة («bein sport 3»). */
    fun beinChannelOf(m: Match): String? = m.channels.map { canon(it) }.firstOrNull { BEIN_NUM.matches(it) }

    /** كل صوتية مقابلة لقناة معيّنة، مرتبة: فوكس أولًا ثم أنيس ثم الباقي. */
    fun audiosFor(channel: String, all: List<app.sadasync.data.AudioSource>): List<app.sadasync.data.AudioSource> {
        val mine = all.filter { channelFor(it.name) == channel }
        fun rank(n: String): Int { val l = n.lowercase(Locale.US); return if (l.contains("fox")) 0 else if (l.contains("anis") || n.contains("أنيس")) 1 else 2 }
        return mine.sortedBy { rank(it.name) }
    }
}
