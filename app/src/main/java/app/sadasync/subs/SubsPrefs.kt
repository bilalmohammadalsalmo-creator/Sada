package app.sadasync.subs

import android.content.Context

/** إعدادات الترجمة. المفاتيح تبقى على الجهاز فقط ولا تدخل الـ APK. */
class SubsPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("sada_subs", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    var subdlKey: String
        get() = sp.getString("subdl", "") ?: ""
        set(v) = sp.edit().putString("subdl", v.trim()).apply()

    var geminiKey: String
        get() = sp.getString("gemini", "") ?: ""
        set(v) = sp.edit().putString("gemini", v.trim()).apply()

    /** «gemini-flash-latest» اسم مستعار يتبع أحدث Flash؛ غيّره من الإعدادات إن تغيّرت التسمية. */
    var geminiModel: String
        get() = sp.getString("gemini_model", "gemini-flash-latest") ?: "gemini-flash-latest"
        set(v) = sp.edit().putString("gemini_model", v.trim().ifEmpty { "gemini-flash-latest" }).apply()

    /** إزاحة يدوية فوق القفل التلقائي (موجب = الترجمة تظهر متأخرة أكثر). */
    var offsetMs: Int
        get() = sp.getInt("offset_ms", 0)
        set(v) = sp.edit().putInt("offset_ms", v.coerceIn(-30_000, 30_000)).apply()

    val ready: Boolean get() = subdlKey.isNotEmpty() && geminiKey.isNotEmpty()

    fun mask(k: String) = if (k.isEmpty()) "غير محفوظ" else "محفوظ ✓ (…${k.takeLast(4)})"
}
