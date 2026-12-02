package app.sadasync.control

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import app.sadasync.util.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * إشعار الريسيفر عن التايم شيفت / تأخير الصورة.
 *
 * من قراءة كود الريسيفر: بعد كل تغيير يرسل الواجهة بثًّا باسم [ACTION] فيه أعداد صحيحة
 * source وdisplay وtype وdisplayTime، وتخزّن displayTime كقيمة VideoDelayTime للقناة الحالية.
 * نحن نكتفي بالاستماع وتسجيل القيم الخام ولا نفترض معنى أي منها قبل التحقق على الجهاز.
 */
object ReceiverDelayReport {
    const val ACTION = "com.tms.message.in.action"

    class Report(
        val atMs: Long,
        val source: Int?,
        val display: Int?,
        val type: Int?,
        val displayTime: Int?,
        val raw: String,
    )

    private val _last = MutableStateFlow<Report?>(null)
    val last: StateFlow<Report?> = _last

    private val recent = ArrayDeque<String>()

    @Volatile
    private var registered = false

    fun register(ctx: Context) {
        if (registered) return
        try {
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    if (i == null || i.action != ACTION) return
                    val ex = i.extras
                    fun num(k: String): Int? = if (ex != null && ex.containsKey(k)) {
                        (ex.get(k) as? Number)?.toInt()
                    } else null
                    val raw = if (ex == null) "بلا قيم" else ex.keySet().sorted().joinToString("، ") { "$it=${ex.get(it)}" }
                    val rep = Report(System.currentTimeMillis(), num("source"), num("display"), num("type"), num("displayTime"), raw)
                    synchronized(recent) {
                        recent.addLast(raw)
                        while (recent.size > 8) recent.removeFirst()
                    }
                    _last.value = rep
                    AppLog.d("receiver delay report: $raw")
                }
            }
            ContextCompat.registerReceiver(
                ctx.applicationContext, r, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED,
            )
            registered = true
        } catch (e: Throwable) {
            AppLog.d("delay report register failed: $e")
        }
    }

    fun history(): List<String> = synchronized(recent) { recent.toList() }
}
