package app.sadasync.data

import android.content.Context
import android.view.KeyEvent
import java.util.UUID

class Prefs(ctx: Context) {
    companion object {
        const val CONTROL_AUTO = 0
        const val CONTROL_ROOT = 1
        const val CONTROL_ADB = 2
        const val CONTROL_MEDIA = 3

        const val DEF_OPEN_APP_KEY = 0 // معطّل حتى يختار المستخدم زرًا
        const val DEF_VOICE_MUTE_KEY = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        const val DEF_REFRESH_AUDIO_KEY = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
    }

    private val sp = ctx.getSharedPreferences("sada", Context.MODE_PRIVATE)

    /** الاشتراك فعّال؟ (يُحسب من الترخيص الموقّع؛ انظر LicenseManager). */
    val activated: Boolean get() = LicenseManager.isActive()

    var licensePayload: String
        get() = sp.getString("lic_payload", "") ?: ""
        set(v) = sp.edit().putString("lic_payload", v).apply()

    var licenseSig: String
        get() = sp.getString("lic_sig", "") ?: ""
        set(v) = sp.edit().putString("lic_sig", v).apply()

    /** فرق ساعة الخادم عن ساعة الجهاز عند آخر اتصال ناجح. */
    var licenseOffsetMs: Long
        get() = sp.getLong("lic_offset", 0L)
        set(v) = sp.edit().putLong("lic_offset", v).apply()

    /** أحدث وقت موثوق رآه التطبيق (حماية من إرجاع ساعة الجهاز). */
    var licenseSeenMs: Long
        get() = sp.getLong("lic_seen", 0L)
        set(v) = sp.edit().putLong("lic_seen", v).apply()

    val deviceId: String
        get() = sp.getString("device_id", null)
            ?: UUID.randomUUID().toString().also { sp.edit().putString("device_id", it).apply() }

    /** تأخير الصوت بالمللي ثانية. موجب = نؤخّر الصوت، سالب = نقدّمه (للمصادر القابلة للتقديم). */
    var delayMs: Int
        get() = sp.getInt("delay_ms", 0)
        set(v) = sp.edit().putInt("delay_ms", v).apply()

    var lastSourceId: String?
        get() = sp.getString("last_source", null)
        set(v) = sp.edit().putString("last_source", v).apply()

    /** الزر الذي يفتح اللوحة عند الضغط عليه مرتين. الافتراضي: الزر الأحمر. */
    var triggerKey: Int
        get() = sp.getInt("trigger_key", KeyEvent.KEYCODE_MEDIA_REWIND)
        set(v) = sp.edit().putInt("trigger_key", v).apply()

    var autoResyncOnChannelChange: Boolean
        get() = sp.getBoolean("auto_resync", true)
        set(v) = sp.edit().putBoolean("auto_resync", v).apply()

    /** ضغطة طويلة على Back (أثناء التعليق) توقف صدى كله وتصفّر تأخير الصورة. */
    var longBackStops: Boolean
        get() = sp.getBoolean("long_back_stops", true)
        set(v) = sp.edit().putBoolean("long_back_stops", v).apply()

    /** بعد تغيير القناة وفشل المطابقة: نكتم التعليق ونعيد المحاولة بدل أن يستمر فوق مباراة ثانية. */
    var holdVoiceAfterChannelChange: Boolean
        get() = sp.getBoolean("hold_voice_after_channel", true)
        set(v) = sp.edit().putBoolean("hold_voice_after_channel", v).apply()

    /** رمز اشتراك صوتيات أنيس: يُكتب مرة واحدة ويبقى على الجهاز فقط (لا يُدمج في التطبيق). */
    var foxToken: String
        get() = sp.getString("fox_token", "") ?: ""
        set(v) = sp.edit().putString("fox_token", v.trim()).apply()

    var anisToken: String
        get() = sp.getString("anis_token", "") ?: ""
        set(v) = sp.edit().putString("anis_token", v.trim()).apply()

    /** مجموعات صوتيات أخفاها المستخدم (لا يُحذف شيء فعليًا؛ يمكن إظهارها من المكتبة). */
    var hiddenGroups: Set<String>
        get() = (sp.getString("hidden_groups", "") ?: "").split("|").filter { it.isNotEmpty() }.toSet()
        set(v) = sp.edit().putString("hidden_groups", v.joinToString("|")).apply()

    var userSourcesJson: String
        get() = sp.getString("user_sources", "[]") ?: "[]"
        set(v) = sp.edit().putString("user_sources", v).apply()

    var officialCacheJson: String
        get() = sp.getString("official_cache", "[]") ?: "[]"
        set(v) = sp.edit().putString("official_cache", v).apply()

    /** المزامنة التلقائية المستمرة مفعّلة (تبدأ مع تشغيل صوتك وتعمل حتى تُطفأ). */
    var autoSyncEnabled: Boolean
        get() = sp.getBoolean("auto_sync", true)
        set(v) = sp.edit().putBoolean("auto_sync", v).apply()

    /** طريقة التحكم بالريسيفر: CONTROL_AUTO / ROOT / ADB / MEDIA. */
    var controlMode: Int
        get() = sp.getInt("control_mode", CONTROL_AUTO)
        set(v) = sp.edit().putInt("control_mode", v).apply()

    /** عنوان ومنفذ ADB اللذان نجح الوصول إليهما (يُحفظان بعد «طلب وصول الريسيفر»). */
    var adbHost: String
        get() = sp.getString("adb_host", "127.0.0.1") ?: "127.0.0.1"
        set(v) = sp.edit().putString("adb_host", v).apply()
    var adbPortFound: Int
        get() = sp.getInt("adb_port_found", 0)
        set(v) = sp.edit().putInt("adb_port_found", v).apply()

    /** تأخير الصورة عبر قائمة الريسيفر (Audio مرتين ← الأحمر) بدل الإيقاف المؤقت. */
    var videoDelayViaMenu: Boolean
        get() = sp.getBoolean("vd_menu", true)
        set(v) = sp.edit().putBoolean("vd_menu", v).apply()

    /** آخر تأخير صورة طبّقه التطبيق في الريسيفر (م.ث). الخطوة 500 م.ث. */
    var videoDelayMs: Int
        get() = sp.getInt("vd_ms", 0)
        set(v) = sp.edit().putInt("vd_ms", v).apply()

    /** التطبيق فعّل كتم صوت القناة على مستوى الجهاز (يُلغى عند التشغيل التالي إن أُغلق وهو كاتم). */
    var deviceMuted: Boolean
        get() = sp.getBoolean("device_muted", false)
        set(v) = sp.edit().putBoolean("device_muted", v).apply()

    /** زر الإيقاف المؤقت والاستئناف المرسلان للريسيفر. الافتراضي: تشغيل/إيقاف (يعمل كمبدّل). */
    var pauseKey: Int
        get() = sp.getInt("pause_key", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        set(v) = sp.edit().putInt("pause_key", v).apply()

    var resumeKey: Int
        get() = sp.getInt("resume_key", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        set(v) = sp.edit().putInt("resume_key", v).apply()

    /** معايرة ثابتة (م.ث) تُضاف للفرق المقاس: لتعويض تأخر خرج الصوت عن التقاطه. */
    var calibMs: Int
        get() = sp.getInt("calib_ms", 0)
        set(v) = sp.edit().putInt("calib_ms", v).apply()

    /** مستوى صوت التعليق 0..100 (يتحكم به زرا الصوت + و-). */
    var myVolumePct: Int
        get() = sp.getInt("my_volume_pct", 100)
        set(v) = sp.edit().putInt("my_volume_pct", v).apply()

    /** زرا Vol +/- في الريموت يتحكمان بصوت التطبيق (التعليق) أثناء تشغيله. */
    var volKeysForApp: Boolean
        get() = sp.getBoolean("vol_keys_app", true)
        set(v) = sp.edit().putBoolean("vol_keys_app", v).apply()

    /** زر فتح التطبيق من أي مكان (0 = معطّل). الافتراضي: زر الترجيع للخلف في الريموت. */
    var openAppKey: Int
        get() = sp.getInt("open_app_key", DEF_OPEN_APP_KEY)
        set(v) = sp.edit().putInt("open_app_key", v).apply()

    /** زر يكتم/يُسمع التعليق الخارجي وحده (0 = معطّل). الافتراضي: زر التقديم للأمام. */
    var voiceMuteKey: Int
        get() = sp.getInt("voice_mute_key", DEF_VOICE_MUTE_KEY)
        set(v) = sp.edit().putInt("voice_mute_key", v).apply()

    /** زر المزامنة الذكية بلمسة واحدة: يقرأ المباراة من شريط الريسيفر ويختار الصوتية المناسبة (0 = معطّل، يحدده المستخدم). */
    var smartSyncKey: Int
        get() = sp.getInt("smart_sync_key", 0)
        set(v) = sp.edit().putInt("smart_sync_key", v).apply()

    /**
     * ترتيب عائلات الصوتيات للمزامنة الذكية (5 خانات، كلمة أول اسم الصوتية بحروف صغيرة، فارغة = غير مستعملة).
     * الافتراضي: فوكس ثم أنيس، وثلاث خانات فارغة لصوتيات إضافية.
     */
    var smartOrder: List<String>
        get() {
            val l = (sp.getString("smart_order", "fox,anis,,,") ?: "fox,anis,,,").split(",").toMutableList()
            while (l.size < 5) l.add("")
            return l.take(5)
        }
        set(v) = sp.edit().putString("smart_order", v.take(5).joinToString(",")).apply()

    /** زر يحدّث الصوتية الشغّالة (0 = معطّل). الافتراضي: تشغيل/إيقاف. */
    var refreshAudioKey: Int
        get() = sp.getInt("refresh_audio_key", DEF_REFRESH_AUDIO_KEY)
        set(v) = sp.edit().putInt("refresh_audio_key", v).apply()

    /** اللوحة العائمة معتمة دائمًا (100%). */
    val panelOpacity: Int get() = 100

    /** ثواني الخمول التي تختفي بعدها اللوحة العائمة (0 = لا تختفي وحدها). */
    var panelIdleSec: Int
        get() = sp.getInt("panel_idle_sec", 20)
        set(v) = sp.edit().putInt("panel_idle_sec", v).apply()

    /** ملخص الزاوية: 0 = حتى تمام المزامنة، 1 = مدة محددة من بدء المزامنة، 2 = دائم. */
    var badgeMode: Int
        get() = sp.getInt("badge_mode", 0)
        set(v) = sp.edit().putInt("badge_mode", v).apply()

    var badgeSeconds: Int
        get() = sp.getInt("badge_seconds", 60)
        set(v) = sp.edit().putInt("badge_seconds", v).apply()

    /** يعيد أزرار الريموت الأربعة إلى قيمها الافتراضية. */
    fun resetKeys() {
        sp.edit().remove("trigger_key").remove("open_app_key").remove("voice_mute_key").remove("refresh_audio_key").apply()
    }

    /** التقاط صوت القناة عبر Echo (يتطلب وصول الريسيفر). */
    var captureEcho: Boolean
        get() = sp.getBoolean("capture_echo", true)
        set(v) = sp.edit().putBoolean("capture_echo", v).apply()

    /** تأخر خرج التعليق المقاس تلقائيًا (م.ث)، يُستعمل إن تعذّرت المعايرة. */
    var outputLatencyMs: Int
        get() = sp.getInt("output_latency", 0)
        set(v) = sp.edit().putInt("output_latency", v).apply()

    /** قناة الأوامر المباشرة إلى برنامج البث (تُحدَّد بالاختبار): المنفذ المحلي وصيغة الوحدة. */
    var directPort: Int
        get() = sp.getInt("direct_port", 0)
        set(v) = sp.edit().putInt("direct_port", v).apply()

    var directModule: String
        get() = sp.getString("direct_module", "Play") ?: "Play"
        set(v) = sp.edit().putString("direct_module", v).apply()

    /**
     * الريسيفر ينفّذ أمر التأخير المباشر بأقل من المطلوب بقدر ثابت تقريبًا (قيس ≈ 3 ث: أمر 4000 يعطي نحو 1000، وأمر 7000 يعطي 4000)،
     * فنضيفه إلى كل أمر ونصحّحه تلقائيًا من الباقي بعد أول تعديل.
     */
    var directBiasMs: Int
        get() = sp.getInt("direct_bias", 3000)
        set(v) = sp.edit().putInt("direct_bias", v.coerceIn(0, 8000)).apply()

    /** وحدة أمر التأخير المباشر بالميلي ثانية (1000 أو 500) بعد المعايرة، 0 = غير معروفة. */
    var directUnitMs: Int
        get() = sp.getInt("direct_unit", 0)
        set(v) = sp.edit().putInt("direct_unit", v).apply()

    /** نجحت المعايرة على هذا الجهاز، فيُستعمل الأمر المباشر بدل القائمة. */
    var directDelayOk: Boolean
        get() = sp.getBoolean("direct_ok", false)
        set(v) = sp.edit().putBoolean("direct_ok", v).apply()

    /** مستوى صوت القناة (0 إلى 100) قبل أن نكتمها. */
    var channelVolume: Int
        get() = sp.getInt("channel_vol", -1)
        set(v) = sp.edit().putInt("channel_vol", v).apply()

    /** أثر من النسخ السابقة: مستوى الوسائط الذي أنزلناه إلى صفر ويجب إعادته (-1 = لا شيء). */
    var savedChannelVolume: Int
        get() = sp.getInt("saved_channel_vol", -1)
        set(v) = sp.edit().putInt("saved_channel_vol", v).apply()

    /** مصدر التقاط صوت القناة: false = صوت النظام (MediaProjection)، true = الميكروفون. */
    var captureFromMic: Boolean
        get() = sp.getBoolean("capture_mic", false)
        set(v) = sp.edit().putBoolean("capture_mic", v).apply()
}
