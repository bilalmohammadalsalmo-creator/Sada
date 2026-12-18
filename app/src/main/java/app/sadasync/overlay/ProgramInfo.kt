package app.sadasync.overlay

import kotlinx.coroutines.flow.MutableStateFlow

/** البرنامج الجاري على القناة (اسم المباراة) كما يعرضه شريط معلومات الريسيفر. */
object ProgramInfo {
    val current = MutableStateFlow("")
    val channel = MutableStateFlow("")
    /** متى قرأنا العنوان الحالي من شريط الريسيفر (uptime بالميلي ثانية). */
    @Volatile var stampMs = 0L

    /** المباراة لهذه الصوتية: من جدول المباريات إن وُجدت، وإلا ما قرأناه من شريط الريسيفر. */
    fun textFor(audioName: String?): String =
        app.sadasync.epg.TvGuide.textFor(audioName).ifEmpty { current.value }

    private val range = Regex("^(\\d{1,2}):(\\d{2})\\s*-\\s*(\\d{1,2}):(\\d{2})$")
    private val clock = Regex("^(\\d{1,2}):(\\d{2})$")
    private val date = Regex("^\\d{4}/\\d{2}/\\d{2}$")
    private val num = Regex("^\\d{3,4}$")

    /** يحلّل نصوص شريط المعلومات: رقم القناة واسمها، ثم (وقت البرنامج، عنوانه) لكل برنامج. */
    fun parse(lines: List<String>) {
        var nowMin = -1
        for (i in 0 until lines.size - 1) {
            if (date.matches(lines[i])) {
                clock.matchEntire(lines[i + 1])?.let { nowMin = it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
                break
            }
        }
        for (i in 0 until lines.size - 1) {
            if (num.matches(lines[i]) && !range.matches(lines[i + 1]) && !clock.matches(lines[i + 1])) {
                channel.value = lines[i + 1]
                break
            }
        }
        var first: String? = null
        for (i in 0 until lines.size - 1) {
            val m = range.matchEntire(lines[i]) ?: continue
            val title = lines[i + 1]
            if (range.matches(title) || clock.matches(title) || title.length < 3) continue
            val a = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
            val b = m.groupValues[3].toInt() * 60 + m.groupValues[4].toInt()
            if (first == null) first = title
            if (nowMin in minOf(a, b)..maxOf(a, b)) {
                current.value = title
                stampMs = android.os.SystemClock.uptimeMillis()
                return
            }
        }
        first?.let { current.value = it; stampMs = android.os.SystemClock.uptimeMillis() }
    }
}
