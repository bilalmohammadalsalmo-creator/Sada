package app.sadasync.sync

import app.sadasync.App
import app.sadasync.data.AudioSource
import app.sadasync.epg.TvGuide
import app.sadasync.guide.GuideRepository
import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * المزامنة الذكية بلمسة واحدة: عنوان المباراة من شريط معلومات الريسيفر ← الصوتيات المناسبة ←
 * تشغيل أول صوتية تعمل (فوكس ثم أنيس) ثم بدء المزامنة.
 * الصوتيات تُختار بطريقتين: (1) قناة المباراة في جدول beIN، (2) اسم الصوتية نفسه إن كان يحوي اسمي الفريقين
 * (بالإنجليزية أو بالعربية، والعربية تُؤخذ من دليل المباريات).
 */
object SmartSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    private val AR_STOP = setOf("يونايتد", "سيتي", "نادي", "فريق", "ريال", "اتلتيك", "الرياضي", "سبورت", "سبورتينغ")
    private val AR_MARKS = Regex("[\\u064B-\\u065F\\u0640]")

    private fun arNorm(s: String): String = s.lowercase(Locale.ROOT).replace(AR_MARKS, "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ى', 'ي').replace('ة', 'ه')

    private fun arTokens(s: String): List<String> = arNorm(s).split(Regex("[^\\p{L}]+"))
        .map { if (it.startsWith("ال") && it.length > 4) it.substring(2) else it }
        .filter { it.length >= 3 && it !in AR_STOP }

    /** كلمات تدل على الفريق: الإنجليزية من العنوان + العربية من دليل المباريات بعد مطابقة الاسم الإنجليزي. */
    private fun keysFor(enTeam: String): Set<String> {
        val en = TvGuide.tokensOf(enTeam)
        val out = HashSet<String>(en)
        for (gm in GuideRepository.state.value.matches) {
            for ((e, a) in listOf(gm.homeEn to gm.home, gm.awayEn to gm.away)) {
                if (e.isNotEmpty() && TvGuide.simOf(en, TvGuide.tokensOf(e)) >= 0.5) out.addAll(arTokens(a))
            }
        }
        return out
    }

    private fun nameMatches(name: String, ka: Set<String>, kb: Set<String>): Boolean {
        val n = arNorm(name)
        fun has(k: Set<String>) = k.any { it.length >= 3 && n.contains(it) }
        return has(ka) && has(kb)
    }

    /** [say] يعرض رسالة قصيرة للمستخدم. */
    fun start(title: String, say: (String) -> Unit) {
        job?.cancel()
        job = scope.launch {
            val app = App.instance
            val teams = TvGuide.teamsOfTitle(title)
            if (teams == null) { say("لم أفهم عنوان المباراة «${title.take(40)}»"); return@launch }
            val m = TvGuide.findByTitle(title)
            val all = app.sources.all.value
            val byChannel: List<AudioSource> = m?.let { mm -> TvGuide.beinChannelOf(mm)?.let { TvGuide.audiosFor(it, all) } } ?: emptyList()
            val ka = keysFor(teams.first)
            val kb = keysFor(teams.second)
            val byName = all.filter { s -> byChannel.none { it.id == s.id } && nameMatches(s.name, ka, kb) }
            val list = byChannel + byName
            AppLog.d("smart sync: '$title' -> ${m?.home} vs ${m?.away}, channel=${m?.let { TvGuide.beinChannelOf(it) }}, candidates=${list.map { it.name }}")
            if (list.isEmpty()) {
                say(if (m == null) "لم أجد «${teams.first} - ${teams.second}» بجدول beIN ولا بأسماء الصوتيات"
                else "لا توجد صوتية لـ ${m.home} - ${m.away}")
                return@launch
            }
            for (src in list) {
                say("أشغّل ${src.name}…")
                app.player.play(src)
                var ok = false
                var t = 0
                while (t < 24) {
                    delay(500); t++
                    val st = app.player.ui.value
                    if (st.source?.id == src.id && st.status == "يعمل") { ok = true; break }
                    if (!st.playing) break
                }
                if (ok) {
                    if (app.autoSync.running) app.autoSync.resync() else app.autoSync.start()
                    say("بدأت المزامنة: ${src.name}")
                    return@launch
                }
            }
            say("لم تعمل أي صوتية لهذه المباراة")
        }
    }
}
