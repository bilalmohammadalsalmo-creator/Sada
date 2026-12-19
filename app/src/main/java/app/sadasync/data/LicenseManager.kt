package app.sadasync.data

import android.content.Context
import android.os.Build
import android.provider.Settings
import app.sadasync.BuildConfig
import app.sadasync.util.AppLog
import app.sadasync.util.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * اشتراك الجهاز: سيريال من معرّف الجهاز، وترخيص موقّع من الخادم (تجربة أو مدة مدفوعة).
 *
 * - الخادم غير مضبوط (API_BASE ما زال example.com أو لا مفتاح عام): التطبيق يعمل كما كان بلا قيود.
 * - LICENSE_ENFORCE = false: يسأل الخادم ويسجّل الحالة ويعرضها في تبويب الدعم لكن لا يمنع شيئًا (وضع تجريبي).
 * - LICENSE_ENFORCE = true: من لا اشتراك فعّال له يرى شاشة الاشتراك بدل التطبيق.
 */
object LicenseManager {
    data class UiState(
        val serial: String,
        val status: LicStatus,
        val checking: Boolean = false,
        val error: String? = null,
    )

    private const val NET_EVERY_MS = 6L * 3600 * 1000
    private const val SEEN_SAVE_EVERY_MS = 60_000L

    private lateinit var prefs: Prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val _state = MutableStateFlow(UiState("", LicStatus.Unknown))
    val state: StateFlow<UiState> = _state

    private var serial = ""
    private var lic: LicenseData? = null
    private var lastNetMs = 0L
    private var lastSeenSavedMs = 0L

    /** هل الخادم مضبوط في هذه النسخة؟ */
    val configured: Boolean
        get() = !BuildConfig.API_BASE.contains("example.com") && BuildConfig.LICENSE_PUBKEY.isNotBlank()

    /** هل نمنع الاستخدام عند غياب الاشتراك؟ */
    val enforcing: Boolean get() = configured && BuildConfig.LICENSE_ENFORCE

    fun init(ctx: Context, prefs: Prefs) {
        this.prefs = prefs
        serial = deriveSerial(ctx, prefs)
        lic = loadStored()
        reevaluate()
        if (configured) {
            scope.launch {
                while (true) {
                    val now = System.currentTimeMillis()
                    if (now - lastNetMs > NET_EVERY_MS) refresh()
                    reevaluate()
                    delay(30_000)
                }
            }
        }
    }

    /** رخيصة: تُستدعى مع كل ضغطة زر في خدمة الوصول. */
    fun isActive(): Boolean {
        if (!enforcing) return true
        return _state.value.status is LicStatus.Active
    }

    suspend fun refresh(): Boolean {
        if (!configured) return false
        return mutex.withLock { doRefresh() }
    }

    private suspend fun doRefresh(): Boolean {
        _state.value = _state.value.copy(checking = true)
        try {
            val body = JSONObject()
                .put("serial", serial)
                .put("model", Build.MODEL ?: "")
                .put("manufacturer", Build.MANUFACTURER ?: "")
                .put("appVer", BuildConfig.VERSION_CODE)
                .put("android", Build.VERSION.SDK_INT)
                .toString()
            val res = JSONObject(Http.postJson("${BuildConfig.API_BASE}/license", body, 10_000))
            check(res.optBoolean("ok")) { "رد غير صالح" }
            val payload = res.getString("payload")
            val sig = res.getString("sig")
            check(LicenseCore.verify(BuildConfig.LICENSE_PUBKEY, payload, sig)) { "توقيع الترخيص غير صالح" }
            val parsed = checkNotNull(LicenseCore.parse(payload, serial)) { "ترخيص لا يخص هذا الجهاز" }
            val nowClient = System.currentTimeMillis()
            prefs.licensePayload = payload
            prefs.licenseSig = sig
            prefs.licenseOffsetMs = parsed.serverNowMs - nowClient
            prefs.licenseSeenMs = parsed.serverNowMs
            lastSeenSavedMs = nowClient
            lic = parsed
            lastNetMs = nowClient
            _state.value = UiState(serial, evaluate(parsed), checking = false, error = null)
            return true
        } catch (e: Exception) {
            AppLog.d("license refresh failed: $e")
            lastNetMs = System.currentTimeMillis() - NET_EVERY_MS + 10 * 60_000L // أعد المحاولة بعد 10 دقائق
            val msg = if (e is IllegalStateException || e is NullPointerException) e.message else "تعذّر الاتصال بالخادم"
            _state.value = UiState(serial, evaluate(lic), checking = false, error = msg)
            return false
        }
    }

    private fun reevaluate() {
        _state.value = _state.value.copy(serial = serial, status = evaluate(lic))
    }

    private fun evaluate(l: LicenseData?): LicStatus {
        val now = System.currentTimeMillis()
        val trusted = LicenseCore.trustedNow(now, prefs.licenseOffsetMs, prefs.licenseSeenMs)
        if (trusted > prefs.licenseSeenMs && now - lastSeenSavedMs > SEEN_SAVE_EVERY_MS) {
            prefs.licenseSeenMs = trusted
            lastSeenSavedMs = now
        }
        return LicenseCore.evaluate(l, trusted)
    }

    /** يقرأ الترخيص المحفوظ ويتحقق من توقيعه من جديد (لا نثق بما في SharedPreferences دون توقيع). */
    private fun loadStored(): LicenseData? {
        val p = prefs.licensePayload
        val s = prefs.licenseSig
        if (p.isBlank() || s.isBlank() || !configured) return null
        if (!LicenseCore.verify(BuildConfig.LICENSE_PUBKEY, p, s)) return null
        return LicenseCore.parse(p, serial)
    }

    private fun deriveSerial(ctx: Context, prefs: Prefs): String {
        val androidId = try {
            Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
        } catch (e: Exception) {
            null
        }
        // 9774d56d682e549c قيمة معروفة تتكرر في أجهزة سيئة؛ نتجاهلها
        val raw = if (androidId.isNullOrBlank() || androidId == "9774d56d682e549c") prefs.deviceId else androidId
        return LicenseCore.serialFrom(raw)
    }

    /** نص الحالة لتبويب الدعم. */
    fun describe(s: UiState): String = when {
        !configured -> "الاشتراك: الخادم غير مضبوط في هذه النسخة"
        else -> when (val st = s.status) {
            is LicStatus.Active -> {
                val what = if (st.plan == Plan.TRIAL) "تجربة مجانية" else "مفعّل"
                "الاشتراك: $what — باقي ${st.daysLeft} يوم"
            }
            LicStatus.Expired -> "الاشتراك: منتهٍ"
            LicStatus.Revoked -> "الاشتراك: الجهاز موقوف"
            LicStatus.NeedsCheck -> "الاشتراك: يحتاج اتصالًا بالإنترنت للتحقق"
            LicStatus.Unknown -> "الاشتراك: قيد التحقق"
        } + if (!BuildConfig.LICENSE_ENFORCE) " (وضع تجريبي: لا يمنع الاستخدام)" else ""
    }
}
