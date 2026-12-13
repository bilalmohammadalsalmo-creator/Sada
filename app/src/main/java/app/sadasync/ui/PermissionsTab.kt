package app.sadasync.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.sadasync.App
import app.sadasync.sync.CaptureHolder
import app.sadasync.sync.CaptureProjectionActivity

/** قراءة إعداد نظام (Settings.Global) كقيمة صح/خطأ؛ false إن لم يسمح الجهاز بقراءته. */
private fun globalOn(ctx: Context, name: String): Boolean =
    try { Settings.Global.getInt(ctx.contentResolver, name, 0) == 1 } catch (_: Exception) { false }

/** بطاقة إذن واحدة: أيقونة الحالة + العنوان + شرح + أزرار الإجراء. */
@Composable
private fun PermCard(
    title: String,
    state: String,
    ok: Boolean,
    desc: String,
    content: @Composable () -> Unit = {},
) {
    val c = if (ok) Good else Bad
    SadaCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(56.dp).background(c.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { SIcon(if (ok) SadaIcon.Check else SadaIcon.Cross, tint = c, iconSize = 32.dp) }
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                Text(state, color = c, fontSize = 18.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Text(desc, color = Muted, fontSize = 17.sp)
        Spacer(Modifier.height(12.dp))
        content()
    }
}

/** صفحة الأذونات: كل ما يحتاجه التطبيق ليعمل، مع حالة كل إذن وزر يفتح شاشته. */
@Composable
fun PermissionsTab() {
    val ctx = LocalContext.current
    val app = App.instance
    val prefs = app.prefs
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    val captureOn by CaptureHolder.active.collectAsState()
    val granting by app.autoSync.control.granting.collectAsState()
    val grantRes by app.autoSync.control.grantResult.collectAsState()

    val a11yOn = remember(tick) { isAccessibilityEnabled(ctx) }
    val micOn = remember(tick) {
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    val installOn = remember(tick) { ctx.packageManager.canRequestPackageInstalls() }
    val devOn = remember(tick) { globalOn(ctx, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED) }
    val usbOn = remember(tick) { globalOn(ctx, Settings.Global.ADB_ENABLED) }
    val wifiOn = remember(tick) { globalOn(ctx, "adb_wifi_enabled") }
    // تتغيّر بعد «طلب وصول الريسيفر»
    val receiverOk = remember(tick, grantRes, granting) { prefs.adbPortFound > 0 }
    val echoReady = prefs.captureEcho && receiverOk
    val captureOk = captureOn || echoReady

    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    var devMsg by remember { mutableStateOf("") }

    val all = listOf(a11yOn, micOn, captureOk || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q, receiverOk, devOn && (usbOn || wifiOn), installOn)
    val done = all.count { it }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader(SadaIcon.Shield, "الأذونات", "كل ما يحتاجه صدى ليعمل ($done من ${all.size} جاهز)")

        PermCard(
            "إمكانية الوصول (لوحة التحكم فوق القناة)",
            if (a11yOn) "مفعّلة" else "غير مفعّلة",
            a11yOn,
            "تسمح بظهور اللوحة فوق القناة والتقاط أزرار الريموت. فعّل «صدى» من قائمة خدمات الوصول.",
        ) {
            TvButton("فتح إعدادات الوصول", primary = !a11yOn, icon = SadaIcon.Settings) {
                if (!openFirst(ctx, listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))) devMsg = "تعذّر فتح إعدادات الوصول من التطبيق"
            }
        }

        PermCard(
            "تسجيل الصوت",
            if (micOn) "ممنوح" else "غير ممنوح",
            micOn,
            "يلزم لالتقاط صوت القناة ومطابقته مع التعليق.",
        ) {
            if (!micOn) TvButton("السماح", primary = true, icon = SadaIcon.Check) {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            PermCard(
                "التقاط صوت القناة",
                if (captureOn) "يعمل" else if (echoReady) "جاهز (عبر وصول الريسيفر)" else "غير جاهز",
                captureOk,
                "الطريقة الأولى عبر وصول الريسيفر (أدناه) ولا تحتاج نافذة. إن لم يتوفر فاسمح بالتقاط الصوت من هنا.",
            ) {
                if (!captureOk) TvButton("السماح بالتقاط الصوت", primary = true, icon = SadaIcon.Pulse) {
                    ctx.startActivity(Intent(ctx, CaptureProjectionActivity::class.java))
                }
            }
        }

        PermCard(
            "وصول الريسيفر (تأخير الصورة)",
            if (receiverOk) "جاهز (المنفذ ${prefs.adbPortFound})" else "غير مفعّل",
            receiverOk,
            "يبحث تلقائيًا عن منفذ التصحيح ويطلب موافقتك. عند ظهور نافذة على الشاشة اختر «السماح دائمًا». يحتاج خيارات المطوّر أدناه.",
        ) {
            TvButton(if (granting) "جارٍ البحث…" else "طلب وصول الريسيفر", primary = !receiverOk, icon = SadaIcon.Settings) {
                app.autoSync.control.startGrant()
            }
            if (grantRes.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(grantRes, color = Muted, fontSize = 16.sp)
            }
        }

        PermCard(
            "خيارات المطوّر",
            if (devOn) "مفعّلة" else "غير مفعّلة",
            devOn && (usbOn || wifiOn),
            "1) اضغط «فتح حول الجهاز» ثم اضغط 7 مرات متتالية على «رقم البناء / Build number» حتى تظهر رسالة «أنت الآن مطوّر».\n" +
                "2) ارجع واضغط «فتح خيارات المطوّر» ثم فعّل «تصحيح USB» و«التصحيح اللاسلكي».",
        ) {
            StatusRow("خيارات المطوّر", devOn)
            StatusRow("تصحيح USB", usbOn)
            StatusRow("التصحيح اللاسلكي", wifiOn)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton("فتح حول الجهاز", icon = SadaIcon.Settings) {
                    devMsg = if (openFirst(ctx, aboutIntents())) "" else "تعذّر فتح الإعدادات من التطبيق. افتحها من الريسيفر يدويًا"
                }
                TvButton("فتح خيارات المطوّر", primary = !devOn, icon = SadaIcon.Settings) {
                    devMsg = if (openFirst(ctx, developerIntents())) ""
                    else "خيارات المطوّر غير مفعّلة بعد (نفّذ الخطوة 1) أو لا تدعمها واجهة الريسيفر"
                }
            }
        }

        PermCard(
            "تثبيت التحديثات",
            if (installOn) "مسموح" else "غير مسموح",
            installOn,
            "يسمح لصدى بتثبيت نسخته الجديدة بعد تنزيلها من زر «التحقق من التحديث».",
        ) {
            if (!installOn) TvButton("السماح بالتثبيت", primary = true, icon = SadaIcon.Download) {
                val ok = openFirst(
                    ctx,
                    listOf(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")),
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                        Intent(Settings.ACTION_SECURITY_SETTINGS),
                    ),
                )
                if (!ok) devMsg = "تعذّر فتح الإعداد من التطبيق. افتحه من إعدادات الريسيفر ← الأمان ← مصادر غير معروفة"
            }
        }

        if (devMsg.isNotEmpty()) Text(devMsg, color = Gold, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
    }
}
