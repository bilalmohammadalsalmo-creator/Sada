package app.sadasync.sync

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import app.sadasync.data.Prefs
import app.sadasync.util.AppLog
import java.util.concurrent.Executors

/**
 * يكتم صوت القناة وحده بمستوى صوت التلفزيون في طبقة الصوت (hal_param_dtv_audio_volume)، وهي الطريقة
 * التي ظهر في سجل الريسيفر أنها تكتم القناة فعلًا. تحتاج إذن MODIFY_AUDIO_SETTINGS، وبدونه يتجاهلها
 * النظام بصمت.
 *
 * لا نستعمل مستوى الوسائط (STREAM_MUSIC): على Android TV كل المستويات مربوطة به، فإنزاله يُسكت تعليقنا
 * ولا يمس صوت القناة.
 *
 * [systemVolume] تقرأ آخر مستوى أرسله النظام نفسه للقناة (عبر ADB) لنعيده كما كان.
 */
class ChannelMute(
    private val ctx: Context,
    private val prefs: Prefs,
    private val systemVolume: () -> Int?,
) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    companion object {
        private const val KEY = "hal_param_dtv_audio_volume"

        /** النظام يعيد رفع الصوت عند تغيير القناة أو ضغط أزرار الصوت، فنكرر الكتم. */
        private const val REASSERT_NS = 1_500_000_000L

        /** إن لم نعرف المستوى السابق. أي ضغطة على أزرار الصوت تعيد مستوى النظام. */
        private const val DEFAULT_VOLUME = 20

        private val REPLY = Regex("$KEY=(\\d+)")
        private val HISTORY = Regex("(\\d\\d-\\d\\d [\\d:.]+) +UID +(\\d+),.*$KEY=(\\d+)")

        fun parseVolume(reply: String?): Int? =
            REPLY.find(reply.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..100 }

        /**
         * من سجل أوامر الصوت في dumpsys media.audio_flinger: أحدث مستوى غير صفري أرسله النظام
         * (رقم مستخدم أقل من 10000، أي ليس تطبيقًا مثلنا).
         */
        fun lastSystemVolume(history: String): Int? = history.lineSequence()
            .mapNotNull { HISTORY.find(it) }
            .filter { (it.groupValues[2].toIntOrNull() ?: Int.MAX_VALUE) < 10_000 }
            .mapNotNull { m -> m.groupValues[3].toIntOrNull()?.takeIf { it in 1..100 }?.let { m.groupValues[1] to it } }
            .maxByOrNull { it.first }
            ?.second
    }

    /** قراءة مستوى النظام تمر عبر ADB: لا نعلّق معها الواجهة. */
    private val reader = Executors.newSingleThreadExecutor { r -> Thread(r, "sada-mute").apply { isDaemon = true } }

    @Volatile
    private var sendState = "لم يُجرَّب"

    private var lastSendNs = 0L

    init {
        restoreMediaVolume()
    }

    private fun allowed() =
        ctx.checkSelfPermission(Manifest.permission.MODIFY_AUDIO_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** حالة الكتم (للتشخيص). */
    val report: String
        get() = "إذن تعديل الصوت: ${if (allowed()) "موجود" else "مفقود"} · أمر القناة: $sendState · " +
            "المستوى المحفوظ: ${prefs.channelVolume.takeIf { it > 0 } ?: "—"}"

    private fun streamSilent(): Boolean = try {
        val stream = AudioManager.STREAM_MUSIC
        am.isStreamMute(stream) || am.getStreamVolume(stream) == 0
    } catch (e: Exception) {
        false
    }

    /** هل صوت القناة مكتوم الآن (من التطبيق أو من زر النظام)؟ */
    fun isMuted(): Boolean = prefs.deviceMuted || streamSilent()

    /** طلب صريح من المستخدم بإسماع القناة: يلغي كتم النظام أيضًا. */
    fun forceAudible(): Boolean {
        val ok = set(false)
        try {
            val stream = AudioManager.STREAM_MUSIC
            if (streamSilent()) {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
                if (am.getStreamVolume(stream) == 0) {
                    am.setStreamVolume(stream, (am.getStreamMaxVolume(stream) / 2).coerceAtLeast(1), 0)
                }
            }
        } catch (e: Exception) {
            AppLog.d("unmute failed: $e")
        }
        return ok
    }

    /** يعيد false إن لم يقبل الجهاز الأمر. لا نرفع صوت القناة إلا إذا كنا نحن من كتمه. */
    @Synchronized
    fun set(muted: Boolean): Boolean {
        if (muted) {
            if (!prefs.deviceMuted) {
                rememberVolume()
                prefs.deviceMuted = true
            }
            return send(0)
        }
        if (!prefs.deviceMuted) return true
        prefs.deviceMuted = false
        val level = prefs.channelVolume.takeIf { it > 0 } ?: DEFAULT_VOLUME
        val ok = send(level)
        // قد يكون المستخدم غيّر المستوى أثناء الكتم: نصححه بآخر ما أرسله النظام
        reader.execute { systemVolume()?.let { correct(it, level) } }
        return ok
    }

    /** تُستدعى باستمرار ما دام المطلوب كتمًا. */
    @Synchronized
    fun keepMuted() {
        if (prefs.deviceMuted && System.nanoTime() - lastSendNs >= REASSERT_NS) send(0)
    }

    private fun rememberVolume() {
        try {
            parseVolume(am.getParameters(KEY))?.let { prefs.channelVolume = it }
        } catch (e: Throwable) {
            AppLog.d("read channel volume failed: $e")
        }
        reader.execute { systemVolume()?.let { remember(it) } }
    }

    @Synchronized
    private fun remember(volume: Int) {
        prefs.channelVolume = volume
    }

    @Synchronized
    private fun correct(volume: Int, sent: Int) {
        prefs.channelVolume = volume
        if (!prefs.deviceMuted && volume != sent) send(volume)
    }

    private fun send(volume: Int): Boolean = try {
        lastSendNs = System.nanoTime()
        am.setParameters("$KEY=$volume")
        val ok = allowed()
        sendState = if (ok) "أُرسل ($volume)" else "مرفوض"
        ok
    } catch (e: Throwable) {
        AppLog.d("channel volume failed: $e")
        sendState = "فشل"
        false
    }

    /** النسخ السابقة كانت تنزل مستوى الوسائط إلى صفر؛ نعيده إن بقي كذلك. */
    private fun restoreMediaVolume() {
        val saved = prefs.savedChannelVolume
        if (saved <= 0) return
        try {
            val stream = AudioManager.STREAM_MUSIC
            if (am.getStreamVolume(stream) == 0) am.setStreamVolume(stream, saved, 0)
            prefs.savedChannelVolume = -1
        } catch (e: Exception) {
            AppLog.d("restore media volume failed: $e")
        }
    }
}
