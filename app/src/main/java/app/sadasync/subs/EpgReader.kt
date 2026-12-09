package app.sadasync.subs

import app.sadasync.overlay.ProgramInfo

/**
 * البرنامج الجاري على القناة. الطريقة الأولى: قاعدة برامج أندرويد TV عبر ADB (فيها وقت البداية والنهاية).
 * الاحتياطي: اسم البرنامج من شريط معلومات الريسيفر (بلا أوقات).
 * لم تُجرَّب على جهاز: تعتمد على أن واجهة الريسيفر تملأ content://android.media.tv.
 */
class EpgReader(private val shell: (String, Long) -> String?) {
    data class Now(
        val title: String, val channel: String, val startMs: Long?, val endMs: Long?,
        val season: Int?, val episode: Int?, val source: String,
    )

    private var chanCacheAt = 0L
    private var chanIds: Map<String, Long> = emptyMap()

    companion object {
        private val chanRx = Regex("_id=(\\d+), display_name=(.*?)(?:, display_number=.*)?$")
        private val progRx = Regex(
            "title=(.*?), start_time_utc_millis=(\\d+), end_time_utc_millis=(\\d+), " +
                "season_display_number=(.*?), episode_display_number=(.*?), episode_title=(.*)$",
        )

        fun parseChannels(out: String): Map<String, Long> {
            val m = LinkedHashMap<String, Long>()
            for (ln in out.lineSequence()) {
                val r = chanRx.find(ln.trim()) ?: continue
                m[r.groupValues[2].trim().lowercase()] = r.groupValues[1].toLong()
            }
            return m
        }

        fun parsePrograms(out: String, now: Long): Now? {
            for (ln in out.lineSequence()) {
                val r = progRx.find(ln.trim()) ?: continue
                val s = r.groupValues[2].toLong()
                val e = r.groupValues[3].toLong()
                if (now !in s..e) continue
                fun num(x: String) = x.trim().toIntOrNull()
                return Now(r.groupValues[1].trim(), "", s, e, num(r.groupValues[4]), num(r.groupValues[5]), "EPG")
            }
            return null
        }
    }

    fun now(nowMs: Long = System.currentTimeMillis()): Now? {
        val chName = ProgramInfo.channel.value.trim()
        if (chName.isNotEmpty()) {
            if (nowMs - chanCacheAt > 10 * 60_000L || chanIds.isEmpty()) {
                val out = shell("content query --uri content://android.media.tv/channel --projection _id:display_name:display_number 2>&1 | head -n 3000", 15_000)
                if (out != null) { chanIds = parseChannels(out); chanCacheAt = nowMs }
            }
            val id = chanIds[chName.lowercase()]
            if (id != null) {
                val out = shell(
                    "content query --uri content://android.media.tv/program --where 'channel_id=$id' " +
                        "--projection title:start_time_utc_millis:end_time_utc_millis:season_display_number:episode_display_number:episode_title 2>&1 | head -n 400",
                    15_000,
                )
                val p = out?.let { parsePrograms(it, nowMs) }
                if (p != null) return p.copy(channel = chName)
            }
        }
        val banner = ProgramInfo.current.value.trim()
        if (banner.isNotEmpty()) return Now(banner, chName, null, null, null, null, "الشريط")
        return null
    }
}
