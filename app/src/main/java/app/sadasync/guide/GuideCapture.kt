package app.sadasync.guide

import app.sadasync.study.StudyShare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.net.NetworkInterface
import java.net.URL
import java.security.SecureRandom

/**
 * يحفظ الصفحة الأصلية لدليل live-feed مع ملفات الـscripts التابعة لها (فيها عنوان مصدر البيانات)،
 * ويقدّمها كملف واحد على صفحة تنزيل مؤقتة بنفس طريقة فحص التطبيقات. للتشخيص فقط.
 */
object GuideCapture {
    data class State(val busy: Boolean = false, val url: String? = null, val message: String = "")

    val state = MutableStateFlow(State())

    private const val FILE = "live-feed-capture.txt"
    private const val SHARE_MS = 20 * 60_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val SCRIPT = Regex("""<script[^>]+src=["']([^"']+)["']""")
    private var share: StudyShare? = null
    private var timer: Job? = null

    fun run() {
        if (state.value.busy) return
        if (share != null) {
            close()
            return
        }
        scope.launch {
            state.value = State(busy = true, message = "جارٍ حفظ الصفحة…")
            try {
                val page = GuideRepository.fetch(GuideRepository.PAGE_URL)
                val sb = StringBuilder()
                sb.append("### PAGE ").append(GuideRepository.PAGE_URL).append('\n')
                sb.append("### STATUS ").append(page.code).append(' ').append(page.contentType).append(" length=").append(page.body.length).append('\n')
                sb.append(page.body)
                val scripts = SCRIPT.findAll(page.body).map { resolve(it.groupValues[1]) }
                    .filter { it.startsWith("https://live-feed.net/") }.distinct().take(8).toList()
                for (s in scripts) {
                    try {
                        val r = GuideRepository.fetch(s)
                        sb.append("\n\n### SCRIPT ").append(s).append(" status=").append(r.code).append('\n')
                        sb.append(r.body.take(1_500_000))
                    } catch (e: Exception) {
                        sb.append("\n\n### SCRIPT ").append(s).append(" failed: ").append(e.message).append('\n')
                    }
                }
                val bytes = sb.toString().toByteArray(Charsets.UTF_8)
                val ip = localIp() ?: error("الريسيفر غير متصل بشبكة المنزل")
                val code = (1000 + SecureRandom().nextInt(9000)).toString()
                val server = StudyShare(code, listOf(StudyShare.File(FILE, bytes.size.toLong())), { _, out -> out.write(bytes) })
                server.start()
                share = server
                timer = scope.launch {
                    delay(SHARE_MS)
                    close()
                }
                state.value = State(url = "http://$ip:${server.port}/$code", message = "الحالة ${page.code}. افتح الرابط على الموبايل")
            } catch (e: Exception) {
                state.value = State(message = "فشل الحفظ: ${e.message}")
            }
        }
    }

    fun close() {
        timer?.cancel()
        share?.close()
        share = null
        state.value = State()
    }

    private fun resolve(src: String): String = try {
        URL(URL(GuideRepository.PAGE_URL), src).toString()
    } catch (e: Exception) {
        src
    }

    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("eth")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.address.size == 4 }
            ?.hostAddress
    } catch (e: Exception) {
        null
    }
}
