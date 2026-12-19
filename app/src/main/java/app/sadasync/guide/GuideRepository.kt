package app.sadasync.guide

import app.sadasync.App
import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

/**
 * دليل المباريات: يقرأ الكاش من القرص فورًا، ويحدّث من الإنترنت مرة كل 6 ساعات وعند تغيّر اليوم،
 * ويعمل كله على خيط الشبكة. منفصل تمامًا عن TvGuide (دليل الصوتيات).
 */
object GuideRepository {
    data class State(val data: GuideData? = null, val loading: Boolean = false, val message: String = "")

    const val PAGE_URL = "https://live-feed.net/tv-guide"
    private const val STALE_MS = 6 * 3_600_000L
    private const val OPEN_STALE_MS = 3_600_000L
    private const val CHECK_MS = 30 * 60_000L

    val state = MutableStateFlow(State())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var started = false

    private fun cacheFile() = File(App.instance.filesDir, "guide_cache.html")

    fun start() {
        if (started) return
        started = true
        scope.launch {
            loadCache()
            delay(20_000)
            while (true) {
                if (due(STALE_MS)) refresh()
                delay(CHECK_MS)
            }
        }
    }

    /** عند فتح التبويب: يحدّث إن مضت ساعة على آخر تحديث. */
    fun ensureFresh() {
        scope.launch {
            if (state.value.data == null) loadCache()
            if (due(OPEN_STALE_MS)) refresh()
        }
    }

    fun refreshNow() {
        scope.launch { refresh() }
    }

    fun todayId(): String {
        val c = Calendar.getInstance()
        return String.format("%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
    }

    private fun due(maxAgeMs: Long): Boolean {
        val d = state.value.data ?: return true
        val now = System.currentTimeMillis()
        if (now - d.fetchedMs >= maxAgeMs) return true
        return dayOf(now) != dayOf(d.fetchedMs)
    }

    private fun dayOf(ms: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }

    private fun loadCache() {
        try {
            val f = cacheFile()
            if (!f.exists()) return
            val d = GuideParser.parse(f.readText(Charsets.UTF_8), f.lastModified())
            if (d.matches.isNotEmpty()) state.value = State(data = d)
        } catch (e: Exception) {
            AppLog.d("guide cache failed: $e")
        }
    }

    private fun refresh() {
        if (!lock.tryLock()) return
        try {
            state.value = state.value.copy(loading = true)
            val raw = fetch(PAGE_URL)
            if (raw.code >= 400) {
                state.value = state.value.copy(loading = false, message = "الموقع رفض الطلب (${raw.code})")
                return
            }
            val d = GuideParser.parse(raw.body)
            if (d.matches.isEmpty()) {
                state.value = state.value.copy(loading = false, message = "وصلت الصفحة بلا مباريات")
                return
            }
            runCatching { cacheFile().writeText(raw.body, Charsets.UTF_8) }
            state.value = State(data = d)
        } catch (e: Exception) {
            AppLog.d("guide refresh failed: $e")
            state.value = state.value.copy(loading = false, message = "تعذّر التحديث")
        } finally {
            lock.unlock()
        }
    }

    class Raw(val code: Int, val contentType: String, val body: String)

    /** تحميل خام لا يرمي عند أخطاء HTTP، كي نرى صفحة الحجب إن وُجدت. */
    fun fetch(url: String): Raw {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36")
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json,*/*")
            c.setRequestProperty("Accept-Language", "en")
            c.setRequestProperty("Referer", PAGE_URL)
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Raw(code, c.contentType ?: "", body)
        } finally {
            c.disconnect()
        }
    }
}
