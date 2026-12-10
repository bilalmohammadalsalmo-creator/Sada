package app.sadasync.data

import app.sadasync.App
import app.sadasync.BuildConfig
import app.sadasync.util.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * التحديث التلقائي: يفحص update.json، ينزّل النسخة الأحدث، ويثبتها عبر ADB المحلي بدون أي ضغطة
 * عندما يكون التطبيق غير مستعمل. إن لم يتوفر ADB تظهر نافذة التثبيت عند فتح التطبيق.
 */
object AutoUpdater {
    private const val RETRY_MS = 5 * 60_000L
    private const val CHECK_MS = 60 * 60_000L
    private const val TMP = "/data/local/tmp/sada-update.apk"
    private const val LOG = "/data/local/tmp/sada-update.log"

    /** الشاشة الرئيسية ظاهرة: لا نغلق التطبيق في وجه المستخدم. */
    @Volatile
    var uiVisible = false

    /** نسخة منزّلة تعذّر تثبيتها بصمت: تعرضها الشاشة الرئيسية على المستخدم. */
    @Volatile
    private var manual: File? = null

    fun takeManualInstall(): File? = manual.also { manual = null }

    fun start(app: App) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var failedVersion = 0
            delay(30_000)
            while (true) {
                var wait = CHECK_MS
                try {
                    val info = UpdateChecker.check()
                    if (info != null && info.versionCode != failedVersion) {
                        val apk = download(app, info)
                        if (uiVisible || busy(app)) {
                            wait = RETRY_MS
                        } else {
                            // عند النجاح يقتل النظام التطبيق هنا ولا نعود
                            val out = install(app, apk)
                            AppLog.d("auto update ${info.versionCode}: ${out ?: "no adb"}")
                            failedVersion = info.versionCode
                            manual = apk
                        }
                    }
                } catch (e: Exception) {
                    AppLog.d("auto update: $e")
                    wait = RETRY_MS // غالبًا لا يوجد إنترنت بعد
                }
                delay(wait)
            }
        }
    }

    private fun busy(app: App) = app.player.ui.value.playing || app.autoSync.running

    private fun versionOf(app: App, apk: File): Long {
        val p = app.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return 0
        if (p.packageName != app.packageName) return 0
        @Suppress("DEPRECATION")
        return if (android.os.Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()
    }

    private fun download(app: App, info: UpdateInfo): File {
        val dir = app.getExternalFilesDir(null) ?: error("no storage")
        val dest = File(dir, "auto-update.apk")
        if (dest.exists() && versionOf(app, dest) >= info.versionCode) return dest
        val part = File(dir, "auto-update.part")
        val c = URL(info.apkUrl).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            check(c.responseCode == 200) { "HTTP ${c.responseCode}" }
            c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
        // ملف ناقص أو إصدار لم يُرفع بعد: لا نثبته
        check(versionOf(app, part) >= info.versionCode) { "downloaded apk is not version ${info.versionCode}" }
        dest.delete()
        check(part.renameTo(dest)) { "rename failed" }
        return dest
    }

    /** يعيد مخرجات pm عند الفشل، أو null إن تعذّر ADB. setsid: يكمل التثبيت ولو انقطع الاتصال. */
    private fun install(app: App, apk: File): String? = app.autoSync.control.adbShellOnce(
        "cp '${apk.path}' $TMP && { setsid sh -c 'pm install -r $TMP > $LOG 2>&1' < /dev/null > /dev/null 2>&1 & sleep 40; cat $LOG; }",
        60_000,
    )
}
