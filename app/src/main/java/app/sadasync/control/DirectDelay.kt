package app.sadasync.control

import app.sadasync.data.Prefs
import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * محاولة إرسال أمر تأخير الصورة مباشرة إلى برنامج البث في الريسيفر (dvbstack) بدل أزرار القائمة.
 *
 * ما استنتجناه من كود الريسيفر ومن التسجيلات (وليس مجرَّبًا بعد على الجهاز):
 *  - الواجهة ترسل أوامرها بصيغة نصية «الوحدة\nرقم الأمر بأربع خانات\nالمحتوى»، واسم الوحدة نص وليس رقمًا:
 *    من كود واجهة الريسيفر (DvbCmdHandle وDVBConstants.AC_MODULE) وحدة التشغيل اسمها Play، فأمر الصوت «Play 0006 القيمة»
 *    وأمر تأخير الصورة (ExtChannelPlayer.forceDelayVideo) «Play 0118 القيمة».
 *  - أمر الصوت هو الرقم 6 (ويظهر في السجل CMD_SET_VOLUME)، وأمر تأخير الصورة هو 118 ومحتواه رقم.
 *  - برنامج البث يقرأ الأوامر من منفذ UDP محلي ظهر 51021 في كل التسجيلات.
 * لذلك نتحقق أولًا بأمر الصوت بنفس قيمته الحالية (لا يغيّر شيئًا) ونراقب السجل، ثم نجرّب التأخير.
 */
class DirectDelay(
    private val prefs: Prefs,
    private val shell: (String, Long) -> String?,
    private val channelVolume: () -> Int?,
) {
    private val _text = MutableStateFlow("لم يُجرَّب بعد")
    val text: StateFlow<String> = _text

    @Volatile
    private var busy = false

    /** نسخة من كل رسالة تُرسل إلى بطاقة «فحص الريسيفر» في التشخيص كي تظهر النتيجة دائمًا. */
    @Volatile
    var onText: ((String) -> Unit)? = null

    private fun say(s: String) {
        _text.value = s
        AppLog.d("direct delay: " + s.take(300))
        onText?.invoke(s)
    }

    /** ملخص قصير يُعرض فوق القناة (الاختبار يبدأ من اللوحة العائمة والتطبيق مغلق). */
    @Volatile
    var onResult: ((String) -> Unit)? = null

    // نطاق خاص: الاختبار يكمل حتى لو خرج المستخدم من شاشة التشخيص
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun startProbeChannel() {
        say("بدأ اختبار قناة الأوامر… انتظر حوالي 20 ثانية.")
        onResult?.invoke("قناة الأوامر: بدأ الاختبار…")
        scope.launch { probeChannel() }
    }

    fun startTry(value: Int, calibrate: Boolean, startAfterSec: Int) {
        scope.launch { trySet(value, calibrate, startAfterSec) }
    }

    private fun send(port: Int, module: String, cmd: Int, content: String) {
        val payload = "$module\n${"%04d".format(cmd)}\n$content".toByteArray()
        DatagramSocket().use { s ->
            s.send(DatagramPacket(payload, payload.size, InetAddress.getByName("127.0.0.1"), port))
        }
    }

    /** كل منافذ UDP المحلية المفتوحة مع صاحبها (رقم المستخدم). */
    private fun udpPorts(): Map<Int, Int> {
        val out = shell("cat /proc/net/udp /proc/net/udp6 2>/dev/null", 8_000) ?: return emptyMap()
        val m = LinkedHashMap<Int, Int>()
        for (line in out.lines()) {
            val f = line.trim().split(Regex("\\s+"))
            if (f.size < 8 || !f[0].endsWith(":")) continue
            val local = f[1].substringAfterLast(':').toIntOrNull(16) ?: continue
            val uid = f[7].toIntOrNull() ?: continue
            if (local in 1024..65535) m[local] = uid
        }
        return m
    }

    private fun countLines(pattern: String): Int =
        shell("logcat -d 2>/dev/null | grep -a -c '$pattern'", 12_000)?.trim()?.toIntOrNull() ?: -1

    /** اختبار قناة الأوامر بأمر الصوت: لا يغيّر الصوت لأنه يرسل المستوى الحالي نفسه. */
    suspend fun probeChannel() = guarded {
        val vol = channelVolume()
        if (vol == null) { say("تعذّرت قراءة مستوى صوت القناة الحالي. نفّذ «طلب وصول الريسيفر» وجرّب ثانية.")
            onResult?.invoke("قناة الأوامر: تعذّرت قراءة الصوت (نفّذ طلب وصول الريسيفر)")
            return@guarded }
        say("جارٍ فحص منافذ الريسيفر…")
        val open = udpPorts()
        val sb = StringBuilder()
        sb.appendLine("المستوى الحالي $vol. المنفذ 51021: " + (open[51021]?.let { "مفتوح (المالك $it)" } ?: "غير ظاهر في القائمة"))
        sb.appendLine("منافذ UDP الظاهرة: " + open.entries.joinToString { "${it.key}/${it.value}" }.ifEmpty { "لا شيء (القراءة ممنوعة؟)" })
        // 51021 أولًا بكل الصيغ، ثم باقي منافذ الجذر والنظام بالصيغة الأرجح فقط
        val plan = ArrayList<Pair<Int, String>>()
        for (m in listOf("Play", "4", "0")) plan.add(51021 to m)
        for ((p, uid) in open) if (p != 51021 && (uid == 0 || uid == 1000)) plan.add(p to "Play")
        val extra = ArrayList<String>()
        for ((p, m) in plan.take(24)) {
            val before = countLines("dvbstack: dvb_cmd_task recv cmd")
            if (before < 0) { say(sb.append("تعذّر قراءة سجل الريسيفر.").toString()); return@guarded }
            val dgBefore = countLines("dvb_cmd_task")
            try { send(p, m, 6, vol.toString()) } catch (e: Exception) { sb.appendLine("المنفذ $p: تعذّر الإرسال (${e.message})"); continue }
            delay(900)
            val after = countLines("dvbstack: dvb_cmd_task recv cmd")
            if (after > before) {
                prefs.directPort = p
                prefs.directModule = m
                say(sb.append("نجح: وصل أمر الصوت عبر المنفذ $p بصيغة الوحدة «$m». القناة جاهزة لتجربة التأخير.").toString())
                onResult?.invoke("قناة الأوامر: نجحت ✓")
                return@guarded
            }
            if (countLines("dvb_cmd_task") > dgBefore) extra.add("$p/$m")
        }
        sb.appendLine("لم يصل أي أمر إلى برنامج البث. هذا لا يضر: سيبقى التطبيق يستخدم القائمة كما هو.")
        if (extra.isNotEmpty()) sb.appendLine("تغيّر سجل dvb_cmd_task عند: " + extra.joinToString())
        say(sb.toString().trim())
        onResult?.invoke("قناة الأوامر: لم يصل أمر (التفاصيل في التشخيص)")
    }

    /**
     * يرسل أمر تأخير الصورة بالرقم [value] ويراقب: إشعار الريسيفر، وسطر «buffer time» في سجل البث.
     * من نسبتهما إلى [value] نعرف وحدة الأمر (ثانية أو نصف ثانية).
     */
    suspend fun trySet(value: Int, calibrate: Boolean, startAfterSec: Int = 0) = guarded {
        // إن لم ينجح اختبار الصوت نجرّب الأمر نفسه مباشرة على 51021 بالصيغة التي تستعملها واجهة الريسيفر
        val port = if (prefs.directPort > 0) prefs.directPort else 51021
        if (prefs.directPort <= 0) prefs.directModule = "Play"
        for (left in startAfterSec downTo 1) {
            say("سيُرسل الأمر بعد $left ثانية. اخرج الآن إلى القناة وانتظر.")
            delay(1_000)
        }
        var buf = -1
        var rep: ReceiverDelayReport.Report? = null
        var sent = value
        // المحاولة الأولى بالقيمة المطلوبة. من سجل أوامر الريسيفر (displayTime=8000 مع buffer time=8000) يبدو أن الوحدة
        // ميلي ثانية، فإن لم يبدأ تخزين جديد (قيمة صغيرة جدًا بهذه الوحدة) نجرّب 3000 مرة واحدة.
        val tries = if (calibrate && value in 1..99) listOf(value, 3000) else listOf(value)
        for (v in tries) {
            sent = v
            val before = countLines("need start play")
            val since = System.currentTimeMillis()
            try { send(port, prefs.directModule, 118, v.toString()) }
            catch (e: Exception) { say("تعذّر الإرسال: ${e.message}"); return@guarded }
            say("أُرسل الأمر ($v). جارٍ انتظار استجابة الريسيفر…")
            val waitMs = 12_000L + (if (v < 100) v * 1_000L else v.toLong()).coerceAtMost(60_000L)
            val t0 = System.currentTimeMillis()
            while (System.currentTimeMillis() - t0 < waitMs) {
                delay(1_000)
                rep = ReceiverDelayReport.last.value?.takeIf { it.atMs >= since } ?: rep
                if (countLines("need start play") > before) {
                    val l = shell("logcat -d 2>/dev/null | grep -a 'need start play' | tail -n 1", 12_000).orEmpty()
                    buf = Regex("buffer time=(\\d+)").find(l)?.groupValues?.get(1)?.toIntOrNull() ?: -1
                    break
                }
            }
            if (buf > 0) break
        }
        val sb = StringBuilder()
        sb.appendLine(if (rep != null) "وصل إشعار الريسيفر: ${rep.raw}" else "لم يصل إشعار من الريسيفر.")
        sb.appendLine(if (buf >= 0) "الريسيفر بدأ التخزين بمدة ${buf} م.ث." else "لم يظهر في السجل بدء تخزين جديد.")
        if (calibrate && sent > 0 && buf > 0) {
            prefs.directPort = port
            prefs.directPort = port
            val unit = buf.toDouble() / sent
            val u = when {
                unit in 0.8..1.25 -> 1
                unit in 800.0..1250.0 -> 1000
                unit in 400.0..600.0 -> 500
                else -> 0
            }
            if (u > 0) {
                prefs.directUnitMs = u
                prefs.directDelayOk = true
                sb.appendLine("تأكدت الوحدة: كل 1 = $u م.ث. صار التطبيق يستعمل الأمر المباشر لتأخير الصورة، ويعود للقائمة إن فشل.")
            } else {
                prefs.directDelayOk = false
                sb.appendLine("النسبة غير مفهومة ($unit م.ث لكل وحدة). لن يُستعمل الأمر المباشر.")
            }
        } else if (calibrate) {
            sb.appendLine("لم تكتمل المعايرة؛ لن يُستعمل الأمر المباشر.")
            prefs.directDelayOk = false
        }
        say(sb.toString().trim())
        onResult?.invoke(if (!calibrate) "أُرسل أمر التصفير (التفاصيل في التشخيص)" else if (prefs.directDelayOk) "التأخير المباشر: نجح ✓" else "التأخير المباشر: لم ينجح (التفاصيل في التشخيص)")
    }

    /** سبب عدم استعمال الأمر المباشر في آخر ضبط (فارغ إن استُعمل). يظهر في إشعار المزامنة. */
    @Volatile
    var lastReason = ""

    private var autoTriedAtMs = 0L

    /**
     * معايرة تلقائية: إن لم تنجح معايرة سابقة نجرّب مرة (وتُعاد كل نصف ساعة إن فشلت) قبل أول ضبط لتأخير الصورة،
     * فلا يحتاج المستخدم لزر التجربة. تبقى القيمة المرسلة (10 أو 3000) إلى أن يضبط المحرك قيمته الحقيقية بعدها مباشرة.
     */
    suspend fun autoCalibrate() {
        if (prefs.directDelayOk && prefs.directUnitMs > 0 && prefs.directPort > 0) return
        val now = System.currentTimeMillis()
        if (autoTriedAtMs != 0L && now - autoTriedAtMs < 30 * 60_000L) return
        autoTriedAtMs = now
        say("معايرة تلقائية لأمر تأخير الصورة…")
        trySet(10, calibrate = true)
    }

    /** يرسل التأخير بالوحدات المعايَرة. يعيد التأخير المطبَّق بالميلي ثانية، أو null إن لم يكن الأمر المباشر جاهزًا. */
    suspend fun applyMs(totalMs: Int): Int? = withContext(Dispatchers.IO) {
        val unit = prefs.directUnitMs
        val port = prefs.directPort
        if (!prefs.directDelayOk || unit <= 0 || port <= 0) {
            lastReason = "المعايرة لم تنجح على هذا الجهاز بعد"
            return@withContext null
        }
        lastReason = ""
        // الأمر ينفَّذ بأقل من المطلوب بمقدار ثابت تقريبًا [Prefs.directBiasMs]، فنزيده (الصفر يبقى صفرًا)
        // القياسات: الريسيفر ينقص ≈3 ث عند البدء من صفر أو عند تقليل التأخير، ولا ينقص عند الزيادة فوق تأخير موجود
        val cur = prefs.videoDelayMs
        val bias = if (totalMs <= 0) 0 else if (cur > 0 && totalMs > cur) 0 else 3000
        val units = (((totalMs + bias) + unit - 1) / unit).coerceIn(0, 60_000 / unit)
        try {
            send(port, prefs.directModule, 118, units.toString())
            AppLog.d("direct delay sent: $units x ${unit}ms (wanted $totalMs, bias $bias)")
            (units * unit - bias).coerceAtLeast(0)
        } catch (e: Exception) {
            AppLog.d("direct delay failed: $e")
            lastReason = "فشل الإرسال: ${e.message}"
            null
        }
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        if (busy) { say("اختبار سابق ما زال يعمل، انتظر دقيقة وأعد المحاولة."); return }
        busy = true
        try { withContext(Dispatchers.IO) { block() } }
        catch (e: Throwable) { say("خطأ: ${e.message}") }
        finally { busy = false }
    }
}
