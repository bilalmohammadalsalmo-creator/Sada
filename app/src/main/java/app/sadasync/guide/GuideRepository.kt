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
 * دليل المباريات من live-feed (بموافقة صاحب الموقع): طلب واحد للصفحة كل 6 ساعات على الأكثر أو عند تغيّر اليوم
 * أو عند فتح التبويب بعد 3 ساعات، يُخزَّن على القرص فيفتح الدليل فورًا. كله على خيط الشبكة.
 */
object GuideRepository {
    data class State(val matches: List<GuideMatch> = emptyList(), val fetchedMs: Long = 0L, val message: String = "")

    private const val PAGE_URL = "https://live-feed.net/tv-guide"
    private const val STALE_MS = 6 * 3_600_000L
    private const val OPEN_STALE_MS = 3 * 3_600_000L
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

    fun ensureFresh() {
        scope.launch {
            if (state.value.matches.isEmpty()) loadCache()
            if (due(OPEN_STALE_MS)) refresh()
        }
    }

    private fun due(maxAgeMs: Long): Boolean {
        val s = state.value
        if (s.fetchedMs == 0L) return true
        val now = System.currentTimeMillis()
        return now - s.fetchedMs >= maxAgeMs || dayOf(now) != dayOf(s.fetchedMs)
    }

    private fun dayOf(ms: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        return c.get(Calendar.YEAR) * 1000 + c.get(Calendar.DAY_OF_YEAR)
    }

    private fun loadCache() {
        try {
            val f = cacheFile()
            if (!f.exists()) return
            val list = LiveFeedParser.parse(f.readText(Charsets.UTF_8))
            if (list.isNotEmpty()) state.value = State(list, f.lastModified())
        } catch (e: Exception) {
            AppLog.d("guide cache failed: $e")
        }
    }

    private fun refresh() {
        if (!lock.tryLock()) return
        try {
            val c = URL(PAGE_URL).openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 15_000
                c.readTimeout = 25_000
                c.instanceFollowRedirects = true
                c.setRequestProperty("User-Agent", "SadaApp/1.0 (personal app, used with the site owner's permission)")
                c.setRequestProperty("Accept", "text/html")
                val code = c.responseCode
                if (code >= 400) {
                    state.value = state.value.copy(message = "رفض الموقع الطلب ($code)")
                    return
                }
                val body = c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val list = LiveFeedParser.parse(body)
                if (list.isEmpty()) {
                    state.value = state.value.copy(message = "تغيّر شكل الصفحة")
                    return
                }
                runCatching { cacheFile().writeText(body, Charsets.UTF_8) }
                state.value = State(list, System.currentTimeMillis())
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            AppLog.d("guide refresh failed: $e")
            state.value = state.value.copy(message = "تعذّر التحديث")
        } finally {
            lock.unlock()
        }
    }
}
