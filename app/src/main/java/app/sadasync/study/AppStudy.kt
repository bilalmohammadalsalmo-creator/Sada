package app.sadasync.study

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import app.sadasync.App
import app.sadasync.control.AdbClient
import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.NetworkInterface
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

/**
 * دراسة تطبيق آخر على الريسيفر نفسه (مثل ZHE أو Ben10) لمعرفة أوامر الجهاز التي يستعملها:
 *  - نسخ ملف التطبيق إلى Download/Sada.
 *  - تسجيل سجل النظام وحالة الصوت أثناء عمله (سكربت assets/study.sh يعمل بصلاحية shell عبر ADB المحلي،
 *    ويستمر حتى لو أغلق النظام تطبيقنا).
 *  - تنزيل النتائج على الموبايل من صفحة على شبكة المنزل.
 */
class AppStudy(private val app: App) {

    class Target(val pkg: String, val label: String, val likely: Boolean)

    data class State(
        val busy: Boolean = false,
        /** ثواني التسجيل الجاري، أو null إن لم يكن هناك تسجيل. */
        val recordingSec: Int? = null,
        val message: String = "",
        /** رابط صفحة التنزيل وهي مفتوحة. */
        val url: String? = null,
    )

    private val adb = AdbClient(File(app.filesDir, "adbkey"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sp = app.getSharedPreferences("study", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var watcher: Job? = null
    private var share: StudyShare? = null
    private var shareTimer: Job? = null

    /** تسجيل جارٍ: لا نلتقط أزرار الريموت كي تصل كلها إلى التطبيق المدروس. */
    val active: Boolean get() = System.currentTimeMillis() < sp.getLong("until", 0L)

    /** التطبيقات التي لها أيقونة تشغيل، والمرشحة للدراسة أولًا. */
    fun apps(): List<Target> {
        val pm = app.packageManager
        val found = LinkedHashMap<String, Pair<Target, Boolean>>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            for (r in pm.queryIntentActivities(intent, 0)) {
                val info = r.activityInfo?.applicationInfo ?: continue
                val pkg = info.packageName
                if (pkg == app.packageName || pkg in found) continue
                val label = pm.getApplicationLabel(info).toString()
                val system = info.flags and ApplicationInfo.FLAG_SYSTEM != 0
                found[pkg] = Target(pkg, label, LIKELY.containsMatchIn("$label $pkg")) to system
            }
        }
        return found.values
            .sortedWith(compareBy({ !it.first.likely }, { it.second }, { it.first.label.lowercase(Locale.ROOT) }))
            .map { it.first }
    }

    private fun say(text: String) = _state.update { it.copy(message = text) }

    /** ينفّذ مهمة واحدة في كل مرة، ويعرض سبب الفشل. */
    private fun task(starting: String, block: suspend () -> Unit) {
        synchronized(this) {
            if (_state.value.busy) return
            _state.update { it.copy(busy = true, message = starting) }
        }
        scope.launch {
            try {
                block()
            } catch (e: Exception) {
                AppLog.d("study failed: $e")
                say("✘ ${e.message ?: e.javaClass.simpleName}")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }

    private suspend fun connect(): AdbClient.Connection {
        check(app.autoSync.control.ensureAdbPort()) { "نفّذ «طلب وصول الريسيفر» أولًا" }
        val c = adb.connect(host = app.prefs.adbHost, port = app.prefs.adbPortFound, authWaitMs = 15_000)
        c.setTimeout(60_000)
        return c
    }

    fun copyApk(target: Target) = task("جارٍ نسخ ملف ${target.label}…") {
        val pkg = checkedPackage(target.pkg)
        connect().use { c ->
            val paths = c.shell("pm path $pkg").lines()
                .map { it.trim().removePrefix("package:") }
                .filter { APK_PATH.matches(it) }
            check(paths.isNotEmpty()) { "لم أجد ملف التطبيق" }
            c.shell("mkdir -p $DIR")
            val done = StringBuilder()
            for (path in paths) {
                val name = "$pkg--${path.substringAfterLast('/')}"
                val size = c.shell("cp '$path' '$DIR/$name' && stat -c %s '$DIR/$name'").trim()
                val bytes = size.toLongOrNull() ?: error("تعذّر النسخ: ${size.takeLast(100)}")
                done.append("\n$name (${bytes / 1_048_576} MB)")
            }
            say("✔ نُسخ ملف التطبيق إلى مجلد Download/Sada:$done\nاضغط «تنزيل على الموبايل».")
        }
    }

    /** ينسخ كود تطبيقات الريسيفر نفسه (بلا بيانات) لمعرفة الأمر الذي يؤخّر به الصورة. */
    fun copyReceiverCode() = task("جارٍ نسخ ملفات الريسيفر (قد يأخذ دقيقة)…") {
        val name = "receiver-" + SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date()) + ".tar.gz"
        connect().use { c ->
            c.setTimeout(180_000)
            c.shell("mkdir -p $WORK")
            pushScript(c, "receiver.sh", "receiver.sh")
            val last = c.shell("sh $WORK/receiver.sh $name 2>&1").trim().lines().last().trim()
            check(last.startsWith("done ")) { last.removePrefix("error").trim().takeLast(200).ifEmpty { "تعذّر النسخ" } }
            val mb = (last.substringAfterLast(' ').toLongOrNull() ?: 0L) / 1_048_576.0
            say("✔ جاهز: $name (${"%.1f".format(Locale.US, mb)} MB)\nاضغط «تنزيل على الموبايل».")
        }
    }

    /** ينقل سكربتًا من ملفات التطبيق إلى مجلد العمل على الريسيفر. */
    private fun pushScript(c: AdbClient.Connection, asset: String, name: String) {
        val script = app.assets.open(asset).use { it.readBytes() }
        c.shell("rm -f $WORK/$name.b64")
        // على دفعات: أوامر ADB الطويلة جدًا يرفضها بعض الأجهزة
        for (part in Base64.getEncoder().encodeToString(script).chunked(2000)) {
            c.shell("echo $part >> $WORK/$name.b64")
        }
        c.shell("base64 -d $WORK/$name.b64 > $WORK/$name")
        val size = c.shell("stat -c %s $WORK/$name").trim()
        check(size == script.size.toString()) { "تعذّر نقل السكربت ($size)" }
    }

    fun startRecording(target: Target) = task("جارٍ تجهيز التسجيل…") {
        val pkg = checkedPackage(target.pkg)
        // نوقف صدى كليًا كي لا يتدخل في صوت القناة أو التقاطه أثناء عمل التطبيق الآخر
        app.player.stop()
        delay(500)
        app.autoSync.releaseForStudy()
        val name = "study-$pkg-" + SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date())
        connect().use { c ->
            check(!c.shell(STATUS).contains(ALIVE)) { "يوجد تسجيل يعمل. اضغط «أوقف التسجيل» أولًا" }
            c.shell("mkdir -p $WORK && rm -f $WORK/state")
            pushScript(c, "study.sh", "run.sh")
            // setsid يفصل التسجيل عن الاتصال فيستمر بعد إغلاقه؛ sleep يمهله لينفصل قبل أن ينتهي الأمر
            c.shell("setsid sh $WORK/run.sh $pkg $MAX_SEC $name > $WORK/run.log 2>&1 < /dev/null & sleep 1")
            delay(2_500)
            val status = c.shell(STATUS)
            check(status.contains("recording") && status.contains(ALIVE)) {
                "لم يبدأ التسجيل: " + (status + c.shell("tail -c 200 $WORK/run.log")).trim()
            }
        }
        sp.edit().putLong("until", System.currentTimeMillis() + (MAX_SEC + 60) * 1000L).apply()
        _state.update { it.copy(recordingSec = 0) }
        watch()
        say(
            "● بدأ التسجيل. شغّل المزامنة في ${target.label} ثم ارجع إلى صدى واضغط «أوقف التسجيل» " +
                "(يتوقف وحده بعد ${MAX_SEC / 60} دقائق)."
        )
        val pm = app.packageManager
        val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            try {
                app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                AppLog.d("cannot open $pkg: $e")
            }
        }
    }

    fun stopRecording() = task("جارٍ إيقاف التسجيل وتجهيز النتيجة (قد يأخذ دقيقة)…") {
        connect().use { it.shell("touch $WORK/stop") }
        watch()
    }

    /** عند فتح الشاشة: قد يكون هناك تسجيل بدأ قبل إغلاق التطبيق. */
    fun refresh() {
        if (active) watch()
    }

    private fun watch() {
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            var failures = 0
            while (isActive) {
                try {
                    val status = connect().use { it.shell(STATUS) }
                    failures = 0
                    val line = status.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it != ALIVE }.orEmpty()
                    val alive = status.contains(ALIVE)
                    when {
                        line.startsWith("done ") -> {
                            finished("✔ التسجيل جاهز: ${line.split(' ').getOrElse(1) { "" }}\nاضغط «تنزيل على الموبايل».")
                            break
                        }
                        line.startsWith("error") -> {
                            finished("✘ " + line.removePrefix("error").trim())
                            break
                        }
                        !alive -> {
                            finished("✘ توقف التسجيل قبل أن يكتمل (ربما أُعيد تشغيل الريسيفر). ابدأ من جديد.")
                            break
                        }
                        line == "packing" -> say("جارٍ تجهيز النتيجة…")
                        line.startsWith("recording ") ->
                            _state.update { it.copy(recordingSec = line.substringAfter(' ').toIntOrNull() ?: 0) }
                    }
                } catch (e: Exception) {
                    if (++failures >= 10) {
                        say("✘ انقطع الاتصال بالريسيفر: ${e.message}")
                        break
                    }
                }
                // ليس أسرع من هذا: اتصالاتنا تظهر في السجل الذي ندرسه
                delay(6_000)
            }
        }
    }

    private fun finished(text: String) {
        sp.edit().putLong("until", 0L).apply()
        _state.update { it.copy(recordingSec = null, message = text) }
    }

    /** يفتح صفحة التنزيل أو يغلقها. */
    fun toggleShare() {
        if (share != null) {
            closeShare()
            say("أُغلقت صفحة التنزيل")
            return
        }
        task("جارٍ فتح صفحة التنزيل…") {
            val files = connect().use { c ->
                c.shell("cd $DIR 2>/dev/null && stat -c '%s %n' *").lines().mapNotNull { line ->
                    val size = line.substringBefore(' ').toLongOrNull() ?: return@mapNotNull null
                    val name = line.substringAfter(' ').trim()
                    if (FILE_NAME.matches(name)) StudyShare.File(name, size) else null
                }
            }
            check(files.isNotEmpty()) { "لا توجد ملفات بعد. انسخ ملف التطبيق أو سجّل عمله أولًا" }
            val ip = localIp() ?: error("الريسيفر غير متصل بشبكة المنزل")
            val code = (1000 + SecureRandom().nextInt(9000)).toString()
            val server = StudyShare(code, files, { name, out ->
                // الملف يمرّ من الريسيفر إلى الموبايل مباشرة: تطبيقنا لا يملك صلاحية قراءة المجلد
                adb.connect(host = app.prefs.adbHost, port = app.prefs.adbPortFound).use { c ->
                    c.setTimeout(60_000)
                    c.exec("cat '$DIR/$name'", out)
                }
            })
            server.start()
            share = server
            shareTimer = scope.launch {
                delay(SHARE_MS)
                closeShare()
            }
            _state.update { it.copy(url = "http://$ip:${server.port}/$code") }
            say("اكتب الرابط في متصفح الموبايل (على نفس شبكة الواي فاي). تُغلق الصفحة وحدها بعد 20 دقيقة.")
        }
    }

    private fun closeShare() {
        shareTimer?.cancel()
        share?.close()
        share = null
        _state.update { it.copy(url = null) }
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

    private fun checkedPackage(pkg: String): String {
        require(PACKAGE.matches(pkg)) { "اسم حزمة غير متوقع" }
        return pkg
    }

    private companion object {
        const val DIR = "/sdcard/Download/Sada"
        const val WORK = "/data/local/tmp/sada_study"
        const val MAX_SEC = 600
        const val SHARE_MS = 20 * 60_000L
        const val ALIVE = "sada-alive"

        /**
         * [ALIVE] إن كان السكربت يعمل، ثم سطر الحالة. نفحص العملية أولًا: لو انتهت بين الأمرين نكون
         * قرأنا حالتها النهائية.
         */
        const val STATUS = "P=\$(cat $WORK/pid 2>/dev/null); [ -n \"\$P\" ] && kill -0 \$P 2>/dev/null && " +
            "echo sada-alive; cat $WORK/state 2>/dev/null"

        val LIKELY = Regex("zhe|ben ?10|tiger|time ?shift|auto ?sync", RegexOption.IGNORE_CASE)
        val PACKAGE = Regex("[A-Za-z0-9_.]+")
        val APK_PATH = Regex("/[A-Za-z0-9._~=/+-]+\\.apk")
        val FILE_NAME = Regex("[A-Za-z0-9._=+~-]+")
    }
}
