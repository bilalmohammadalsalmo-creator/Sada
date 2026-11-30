package app.sadasync.sync

import android.content.Context
import android.media.AudioManager
import app.sadasync.data.Prefs
import app.sadasync.util.AppLog
import java.io.File
import java.util.concurrent.Executors

/**
 * يكتم صوت القناة بينما يبقى التعليق (على مسار المنبّه) مسموعًا، بثلاث طرق معًا لأن صوت التونر على بعض
 * الريسيفرات لا يتبع مستوى الوسائط:
 *  1) إنزال صوت الوسائط (STREAM_MUSIC) إلى صفر.
 *  2) أمر كتم صوت التلفزيون في طبقة الصوت (hal_param_tv_mute).
 *  3) كتم Amlogic (TvControlManager.SetAmAudioPreMute) إن وُجد.
 * مستوى الصوت السابق وحالة كتم الجهاز تُحفظ لتُستعاد حتى لو أُغلق التطبيق وهو كاتم.
 */
class ChannelMute(ctx: Context, private val prefs: Prefs) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private companion object {
        const val REASSERT_NS = 2_000_000_000L
        val JARS = listOf(
            "/system/framework/droidlogic-tv.jar", "/vendor/framework/droidlogic-tv.jar",
            "/vendor/framework/droidlogic.tv.software.core.jar", "/system/framework/droidlogic.jar",
        )
    }

    /** خيط مستقل: نداء Amlogic قد يتعلّق على بعض الأجهزة، فلا نعلّق معه الواجهة. */
    private val vendor = Executors.newSingleThreadExecutor { r -> Thread(r, "sada-mute").apply { isDaemon = true } }

    @Volatile
    private var halState = "لم يُجرَّب"

    @Volatile
    private var amlState = "لم يُجرَّب"

    private var lastDeviceNs = 0L

    /** أي طرق الكتم قبلها الجهاز (للتشخيص). */
    val report: String
        get() = "مستوى الوسائط: ${if (volumeSilent()) "صفر" else "مرفوع"} · أمر الصوت: $halState · Amlogic: $amlState"

    private fun volumeSilent(): Boolean = try {
        val stream = AudioManager.STREAM_MUSIC
        am.isStreamMute(stream) || am.getStreamVolume(stream) == 0
    } catch (e: Exception) {
        false
    }

    /** هل صوت القناة مكتوم الآن (من التطبيق أو من زر النظام)؟ */
    fun isMuted(): Boolean = prefs.deviceMuted || volumeSilent()

    /** كتم النظام العادي (يفكّه زر الكتم حتى لو لم يكن التعليق يعمل). */
    fun systemMute(): Boolean = try {
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0)
        true
    } catch (e: Exception) {
        AppLog.d("system mute failed: $e")
        false
    }

    /** طلب صريح من المستخدم بإسماع القناة: يلغي كتم النظام أيضًا ولا يترك المستوى صفرًا. */
    fun forceAudible(): Boolean = try {
        val stream = AudioManager.STREAM_MUSIC
        set(false)
        am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
        if (am.getStreamVolume(stream) == 0) {
            am.setStreamVolume(stream, (am.getStreamMaxVolume(stream) / 2).coerceAtLeast(1), 0)
        }
        true
    } catch (e: Exception) {
        AppLog.d("unmute failed: $e")
        false
    }

    /** يعيد false إن لم يستطع الجهاز تنفيذ أي طريقة يمكن التأكد منها. */
    fun set(muted: Boolean): Boolean {
        setDevice(muted)
        return setVolume(muted)
    }

    /**
     * تُستدعى باستمرار ما دام المطلوب كتمًا: الريسيفر قد يعيد رفع الصوت أو يلغي أمر الكتم
     * (تغيير مسار الصوت، أزرار الصوت).
     */
    fun keepMuted() {
        if (!volumeSilent()) setVolume(true)
        if (System.nanoTime() - lastDeviceNs > REASSERT_NS) setDevice(true)
    }

    private fun setVolume(muted: Boolean): Boolean = try {
        val stream = AudioManager.STREAM_MUSIC
        if (muted) {
            if (am.isVolumeFixed) {
                false
            } else {
                val cur = am.getStreamVolume(stream)
                if (cur > 0) {
                    prefs.savedChannelVolume = cur
                    am.setStreamVolume(stream, 0, 0)
                }
                am.getStreamVolume(stream) == 0
            }
        } else {
            val saved = prefs.savedChannelVolume
            if (saved > 0) {
                if (am.getStreamVolume(stream) == 0) am.setStreamVolume(stream, saved, 0)
                prefs.savedChannelVolume = -1
            }
            true
        }
    } catch (e: Exception) {
        AppLog.d("channel mute failed: $e")
        false
    }

    /** كتم الجهاز نفسه. لا نلغيه إلا إذا كنا نحن من فعّله. */
    private fun setDevice(muted: Boolean) {
        if (!muted && !prefs.deviceMuted) return
        if (prefs.deviceMuted != muted) prefs.deviceMuted = muted
        lastDeviceNs = System.nanoTime()
        val v = if (muted) 1 else 0
        halState = try {
            am.setParameters("hal_param_tv_mute=$v")
            "أُرسل"
        } catch (e: Throwable) {
            AppLog.d("hal tv mute failed: $e")
            "رُفض"
        }
        vendor.execute { amlogicMute(v) }
    }

    private fun amlogicMute(v: Int) {
        amlState = try {
            val paths = JARS.filter { File(it).exists() }
            if (paths.isEmpty()) {
                "غير موجود"
            } else {
                val cls = dalvik.system.PathClassLoader(paths.joinToString(":"), ClassLoader.getSystemClassLoader())
                    .loadClass("com.droidlogic.app.tv.TvControlManager")
                val method = cls.methods.first {
                    it.name.equals("SetAmAudioPreMute", true) && it.parameterTypes.size == 1
                }
                val tv = cls.getMethod("getInstance").invoke(null)
                val arg: Any = if (method.parameterTypes[0] == java.lang.Boolean.TYPE) v == 1 else v
                method.invoke(tv, arg)
                "أُرسل"
            }
        } catch (e: Throwable) {
            AppLog.d("amlogic mute failed: $e")
            "غير متاح"
        }
    }
}
