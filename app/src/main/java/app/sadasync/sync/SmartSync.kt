package app.sadasync.sync

import app.sadasync.App
import app.sadasync.util.AppLog
import app.sadasync.epg.TvGuide
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * المزامنة الذكية بلمسة واحدة: عنوان المباراة من شريط معلومات الريسيفر ← مباراة beIN نفسها في الجدول ←
 * قناتها ← الصوتيات المقابلة (فوكس أولًا ثم أنيس) ← تشغيل أول صوتية تعمل ثم بدء المزامنة.
 */
object SmartSync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** [say] يعرض رسالة قصيرة للمستخدم. */
    fun start(title: String, say: (String) -> Unit) {
        job?.cancel()
        job = scope.launch {
            val app = App.instance
            val m = TvGuide.findByTitle(title)
            if (m == null) {
                say("لم أجد «${title.take(40)}» في جدول beIN")
                return@launch
            }
            val ch = TvGuide.beinChannelOf(m)
            if (ch == null) { say("لم أعرف قناة المباراة"); return@launch }
            val list = TvGuide.audiosFor(ch, app.sources.all.value)
            if (list.isEmpty()) { say("لا توجد صوتية لـ ${m.home} - ${m.away} (${ch.removePrefix("bein sport ")})"); return@launch }
            AppLog.d("smart sync: '$title' -> ${m.home} vs ${m.away} on $ch, candidates=${list.map { it.name }}")
            for (src in list) {
                say("أشغّل ${src.name}…")
                app.player.play(src)
                // ننتظر حتى 12 ثانية ليعمل الرابط
                var ok = false
                var t = 0
                while (t < 24) {
                    delay(500); t++
                    val st = app.player.ui.value
                    if (st.source?.id == src.id && st.status == "يعمل") { ok = true; break }
                    if (!st.playing) break // تعذّر التشغيل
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
