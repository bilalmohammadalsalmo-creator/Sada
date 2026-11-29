package app.sadasync.sync

import android.content.Context
import android.media.AudioManager
import app.sadasync.data.Prefs
import app.sadasync.util.AppLog

/**
 * يكتم صوت القناة بإنزال صوت الوسائط (STREAM_MUSIC) إلى صفر، بينما يعمل التعليق على مسار المنبّه
 * فيبقى مسموعًا. مستوى الصوت السابق يُحفظ ليُستعاد حتى لو أُغلق التطبيق وهو كاتم.
 */
class ChannelMute(ctx: Context, private val prefs: Prefs) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** هل صوت القناة مكتوم فعليًا الآن (من التطبيق أو من زر النظام)؟ */
    fun isMuted(): Boolean = try {
        val stream = AudioManager.STREAM_MUSIC
        am.isStreamMute(stream) || am.getStreamVolume(stream) == 0
    } catch (e: Exception) {
        false
    }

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

    /** يعيد false إن لم يستطع الجهاز تنفيذ الطلب. */
    fun set(muted: Boolean): Boolean = try {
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
}
