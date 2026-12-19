package app.sadasync.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import app.sadasync.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.sadasync.App
import app.sadasync.overlay.SourceLogo
import app.sadasync.BuildConfig
import app.sadasync.sync.SmartSync
import app.sadasync.data.SupportReporter
import app.sadasync.epg.TvGuide
import app.sadasync.data.SourceGroups
import app.sadasync.overlay.PanelAccessibilityService
import app.sadasync.data.AutoUpdater
import app.sadasync.data.UpdateChecker
import app.sadasync.data.UpdateInfo
import app.sadasync.sync.CaptureHolder
import app.sadasync.data.Prefs
import app.sadasync.sync.CaptureProjectionActivity
import app.sadasync.sync.EngineUi
import app.sadasync.sync.EnvelopeStore
import app.sadasync.sync.SyncBrain
import app.sadasync.util.AppLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private data class NavItem(val label: String, val icon: SadaIcon)

private val TABS = listOf(
    NavItem("الرئيسية", SadaIcon.Home),
    NavItem("المكتبة", SadaIcon.Library),
    NavItem("الدليل", SadaIcon.Guide),
    NavItem("الإعدادات", SadaIcon.Settings),
    NavItem("الأذونات", SadaIcon.Shield),
    NavItem("التشخيص", SadaIcon.Pulse),
    NavItem("الدعم", SadaIcon.Support),
)

/**
 * التصميم مبني لشاشة الريسيفر (نحو 960×540 dp). على الجوال (الجانب الأقصر أقل من 600 dp) نصغّر كل شيء بنسبة ثابتة
 * فيتّسع المحتوى كما في التلفاز؛ والتابلت والتلفاز يبقيان بحجمهما.
 */
@Composable
fun AdaptiveScale(content: @Composable () -> Unit) {
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val d = androidx.compose.ui.platform.LocalDensity.current
    val short = minOf(cfg.screenWidthDp, cfg.screenHeightDp)
    val k = if (short < 600) 0.62f else 1f
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * k, d.fontScale),
    ) { content() }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MainScreen() {
    var tab by rememberSaveable { mutableStateOf(0) }
    val navReqs = remember { List(TABS.size) { FocusRequester() } }

    LaunchedEffect(Unit) {
        delay(150)
        runCatching { navReqs[0].requestFocus() }
    }

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    if (maxWidth < 700.dp) {
        // شاشة ضيقة (جوال عمودي): الصفحة بكامل العرض والتنقل بشريط سفلي
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp)) {
                when (tab) {
                    0 -> HomeTab()
                    1 -> LibraryTab()
                    2 -> GuideTab()
                    3 -> SettingsTab()
                    4 -> PermissionsTab()
                    5 -> DiagnosticsTab()
                    else -> SupportTab()
                }
            }
            Row(Modifier.fillMaxWidth().background(Surf1).padding(horizontal = 6.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TABS.forEachIndexed { i, t ->
                    FocusBox(
                        onClick = { tab = i },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp),
                        color = if (i == tab) Accent.copy(alpha = 0.22f) else Color.Transparent,
                        focusedColor = Surf3,
                    ) {
                        Column(Modifier.padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            SIcon(t.icon, tint = if (i == tab) Accent else TextMain, iconSize = 28.dp)
                            Text(t.label, fontSize = 13.sp, maxLines = 1, color = if (i == tab) AccentHi else Muted)
                        }
                    }
                }
            }
        }
    } else
    Row(Modifier.fillMaxSize()) {
        // القائمة الجانبية: ضغطة واحدة لأعلى/أسفل = تبويب واحد بالضبط
        val lastNavNs = remember { longArrayOf(0L) }
        Column(
            Modifier
                .fillMaxHeight()
                .width(280.dp)
                // ضغطة واحدة = حركة واحدة: نتجاهل تكرار المفتاح وأي ضغطة أسرع من 350 مللي ثانية
                .onPreviewKeyEvent { e ->
                    if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionUp || e.key == Key.DirectionDown)) {
                        val now = System.nanoTime()
                        if (e.nativeKeyEvent.repeatCount > 0 || now - lastNavNs[0] < 350_000_000L) {
                            true
                        } else {
                            lastNavNs[0] = now
                            false
                        }
                    } else {
                        false
                    }
                }
                .background(Surf1.copy(alpha = 0.85f))
                .padding(horizontal = 18.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.padding(start = 8.dp, bottom = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Image(
                    painter = painterResource(R.drawable.app_logo),
                    contentDescription = null,
                    modifier = Modifier.size(56.dp),
                )
                Text("صدى", fontSize = 38.sp, fontWeight = FontWeight.Bold, color = TextMain)
            }
            TABS.forEachIndexed { i, t ->
                FocusBox(
                    onClick = { tab = i },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(navReqs[i])
                        .focusProperties {
                            up = if (i > 0) navReqs[i - 1] else FocusRequester.Cancel
                            down = if (i < TABS.size - 1) navReqs[i + 1] else FocusRequester.Cancel
                        },
                    shape = RoundedCornerShape(18.dp),
                    color = if (i == tab) Accent.copy(alpha = 0.22f) else Color.Transparent,
                    focusedColor = Surf3,
                ) { focused ->
                    // الصفحة تتبدّل عند الوقوف على التبويب (بعد لحظة قصيرة حتى لا تُثقل الحركة السريعة)
                    LaunchedEffect(focused) {
                        if (focused) {
                            delay(220)
                            tab = i
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        SIcon(t.icon, tint = if (i == tab) Accent else TextMain, iconSize = 36.dp)
                        Text(
                            t.label,
                            fontSize = 23.sp,
                            fontWeight = if (i == tab) FontWeight.Bold else FontWeight.Medium,
                            color = if (i == tab) AccentHi else TextMain,
                        )
                    }
                }
            }
        }
        // الصفحة: التنقل داخلها عادي، وللرجوع إلى القائمة اضغط السهم نحو اليمين
        Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 40.dp, vertical = 28.dp)) {
            when (tab) {
                0 -> HomeTab()
                1 -> LibraryTab()
                2 -> GuideTab()
                3 -> SettingsTab()
                4 -> PermissionsTab()
                5 -> DiagnosticsTab()
                else -> SupportTab()
            }
        }
    }
    }
}

// ---------------------------------------------------------------- الرئيسية

internal fun isAccessibilityEnabled(ctx: Context): Boolean {
    val cn = ComponentName(ctx, PanelAccessibilityService::class.java)
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        ?: return false
    return enabled.split(':').any {
        it.equals(cn.flattenToString(), true) || it.equals(cn.flattenToShortString(), true)
    }
}

private val reservedKeys = setOf(
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
)

private fun keyName(code: Int) = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")

/** اسم الزر الفعلي كما هو على الريموت (MEDIA_REWIND، MEDIA_FAST_FORWARD، MEDIA_PLAY_PAUSE …). */
private fun keyLabel(code: Int) = if (code == 0) "معطّل" else keyName(code)

private fun fmtDelay(ms: Int) = String.format(Locale.US, "%+.1f", ms / 1000.0)

/** بلاطة حالة: أيقونة ملوّنة + عنوان + وصف قصير + زر إجراء عند الحاجة. */
@Composable
private fun StatusTile(
    icon: SadaIcon,
    title: String,
    state: String,
    ok: Boolean?,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    val c = when (ok) {
        true -> Good
        false -> Bad
        null -> Muted
    }
    SadaCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(60.dp).background(c.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { SIcon(icon, tint = c, iconSize = 34.dp) }
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 21.sp)
                Text(state, color = c, fontSize = 17.sp)
            }
        }
        if (action != null) {
            Spacer(Modifier.height(14.dp))
            action()
        }
    }
}

@Composable
internal fun StatusRow(label: String, ok: Boolean, action: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SIcon(if (ok) SadaIcon.Check else SadaIcon.Cross, tint = if (ok) Good else Bad, iconSize = 28.dp)
        Text(label, Modifier.weight(1f), fontSize = 19.sp)
        if (!ok) action?.invoke()
    }
}

@Composable
private fun HomeTab() {
    val ctx = LocalContext.current
    val app = App.instance
    val ui by app.player.ui.collectAsState()
    val captureOn by CaptureHolder.active.collectAsState()
    val eng by app.autoSync.ui.collectAsState()
    val echoReady = app.prefs.captureEcho && app.prefs.adbPortFound > 0
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val a11yOn = remember(tick) { isAccessibilityEnabled(ctx) }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        PageHeader(SadaIcon.Home, "الرئيسية", "تعليق عربي متزامن تلقائيًا مع صورة القناة")

        // بطاقة المزامنة الرئيسية
        SyncCard()

        // حالة الأذونات والتحكم
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StatusTile(
                SadaIcon.Settings, "لوحة التحكم فوق القناة",
                if (a11yOn) "مفعّلة" else "غير مفعّلة", a11yOn, Modifier.weight(1f),
            ) {
                if (!a11yOn) TvButton("فتح إعدادات الوصول", primary = true) {
                    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                StatusTile(
                    SadaIcon.Pulse, "التقاط صوت القناة",
                    if (captureOn || eng.capturing) "يعمل" else if (echoReady) "يبدأ مع المزامنة" else "يحتاج إذنًا",
                    captureOn || eng.capturing || echoReady, Modifier.weight(1f),
                ) {
                    if (!captureOn && !eng.capturing && !echoReady) TvButton("السماح", primary = true) {
                        ctx.startActivity(Intent(ctx, CaptureProjectionActivity::class.java))
                    }
                }
            }
            StatusTile(
                SadaIcon.Sync, "التحكم بالريسيفر",
                eng.control, null, Modifier.weight(1f),
            )
        }

        // التشغيل الآن
        SadaCard(Modifier.fillMaxWidth()) {
            Text("التشغيل الآن", style = MaterialTheme.typography.titleMedium, color = Muted)
            Spacer(Modifier.height(6.dp))
            Text(
                ui.source?.name ?: "لم تختر مصدرًا بعد (من المكتبة)",
                style = MaterialTheme.typography.titleLarge,
            )
            if (ui.status.isNotEmpty()) Text(ui.status, color = Muted)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(
                    if (ui.playing) "إيقاف" else "تشغيل",
                    primary = true,
                    icon = if (ui.playing) SadaIcon.Stop else SadaIcon.Play,
                ) { app.player.toggle() }
                TvButton("0.5", icon = SadaIcon.Minus) { app.player.nudgeDelay(-500) }
                Pill("تأخير صوتك ${fmtDelay(ui.delayMs)} ث", Accent)
                TvButton("0.5", icon = SadaIcon.Plus) { app.player.nudgeDelay(500) }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "لإظهار اللوحة فوق القناة اضغط زر ${keyName(app.prefs.triggerKey)} في الريموت مرتين.",
                color = Muted, fontSize = 17.sp,
            )
        }
    }
}

private fun phaseLabel(e: EngineUi): String = when {
    !e.enabled -> "المزامنة متوقفة"
    e.brain.chanSilent || e.brain.extSilent -> "لا يوجد صوت"
    e.brain.phase == SyncBrain.Phase.LOCKED -> "متزامن"
    e.brain.phase == SyncBrain.Phase.APPLYING -> "جارٍ التطبيق"
    e.brain.phase == SyncBrain.Phase.SEARCHING -> "جارٍ المطابقة"
    else -> "يستمع للقناة"
}

private fun phaseColor(e: EngineUi): Color = when {
    !e.enabled -> Muted
    e.brain.chanSilent || e.brain.extSilent -> Bad
    e.brain.phase == SyncBrain.Phase.LOCKED -> Good
    else -> Gold
}

/** بطاقة حالة المزامنة التلقائية المستمرة. */
@Composable
private fun SyncCard() {
    val app = App.instance
    val eng by app.autoSync.ui.collectAsState()
    val info = eng.brain
    val c = phaseColor(eng)
    SadaCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Box(
                Modifier.size(110.dp).background(c.copy(alpha = 0.16f), CircleShape).border(3.dp, c, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                SIcon(
                    if (eng.brain.phase == SyncBrain.Phase.LOCKED && eng.enabled) SadaIcon.Check else SadaIcon.Sync,
                    tint = c, iconSize = 60.dp,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("المزامنة التلقائية", color = Muted, fontSize = 19.sp)
                Text(phaseLabel(eng), color = c, style = MaterialTheme.typography.headlineMedium)
                Text(info.text, fontSize = 19.sp)
                info.offsetMs?.let {
                    Text(
                        "الفرق المقاس: ${String.format(Locale.US, "%+.2f", it / 1000.0)} ث",
                        color = Muted, fontSize = 18.sp,
                    )
                }
                if (eng.lastAction.isNotEmpty()) Text("آخر إجراء: ${eng.lastAction}", color = Muted, fontSize = 17.sp)
            }
        }
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton(
                if (eng.enabled) "إيقاف المزامنة" else "تشغيل المزامنة",
                primary = true,
                icon = if (eng.enabled) SadaIcon.Stop else SadaIcon.Play,
            ) { if (eng.enabled) app.autoSync.stop() else app.autoSync.start() }
            TvButton("مزامنة الآن", icon = SadaIcon.Refresh) { app.autoSync.resync() }
        }
    }
}

// ---------------------------------------------------------------- المكتبة

private sealed interface LibEntry {
    data class Header(val group: String, val count: Int) : LibEntry
    data class Src(val s: app.sadasync.data.AudioSource) : LibEntry
}

@Composable
private fun LibraryTab() {
    val app = App.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val sources by app.sources.all.collectAsState()
    val ui by app.player.ui.collectAsState()
    var showAdd by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            scope.launch {
                val n = app.sources.addFromLocal(uri)
                msg = if (n > 0) "أُضيف $n عنصر" else "لم يُضف شيء"
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader(SadaIcon.Library, "المكتبة", "الصوتيات الخارجية (تعليق عربي)")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("إضافة رابط", primary = true, icon = SadaIcon.Plus) { showAdd = true }
            TvButton("من الفلاشة", icon = SadaIcon.Folder) { picker.launch(arrayOf("*/*")) }
            val hiddenGroups by app.sources.hidden.collectAsState()
            if (hiddenGroups.isNotEmpty()) TvButton("إظهار المحذوف (${hiddenGroups.size})", icon = SadaIcon.Refresh) {
                app.sources.showAllGroups()
                msg = "أُعيدت كل المجموعات"
            }
            TvButton("تحديث الرسمية", icon = SadaIcon.Download) {
                scope.launch { msg = if (app.sources.refreshOfficial()) "تم التحديث" else "تعذّر التحديث" }
            }
        }
        if (msg.isNotEmpty()) Text(msg, color = Accent, fontWeight = FontWeight.Bold)

        if (sources.isEmpty()) {
            SadaCard(Modifier.fillMaxWidth()) {
                Text("لا توجد صوتيات بعد. أضف رابطًا أو ملف M3U / CFG من الفلاشة.", color = Muted)
            }
        }

        // مجموعات مرتبة مع عنوان لكل مجموعة وزر حذف (إخفاء) لها
        val entries = remember(sources) {
            val out = ArrayList<LibEntry>()
            sources.firstOrNull { it.id == SourceGroups.SILENCE_ID }?.let { out += LibEntry.Src(it) }
            val by = sources.filter { it.id != SourceGroups.SILENCE_ID }.groupBy { SourceGroups.of(it) }
            for (g in SourceGroups.named + SourceGroups.OTHER) {
                val list = by[g] ?: continue
                out += LibEntry.Header(g, list.size)
                list.forEach { out += LibEntry.Src(it) }
            }
            out
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(entries, key = { if (it is LibEntry.Header) "g:${it.group}" else (it as LibEntry.Src).s.id }) { e ->
                if (e is LibEntry.Header) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "${e.group} (${e.count})",
                            fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Gold,
                            modifier = Modifier.weight(1f),
                        )
                        TvButton("حذف المجموعة", icon = SadaIcon.Trash) {
                            app.sources.hideGroup(e.group)
                            msg = "أُخفيت «${e.group}». تظهر من زر «إظهار المحذوف»"
                        }
                    }
                } else {
                val s = (e as LibEntry.Src).s
                val current = ui.source?.id == s.id
                val playingNow = current && ui.playing
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    FocusBox(
                        onClick = { if (playingNow) app.player.stop() else app.player.play(s) },
                        modifier = Modifier.weight(1f),
                        color = if (current) Accent.copy(alpha = 0.16f) else Surf1,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 22.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            SourceLogo(s.name, 80.dp)
                            val guideTick by TvGuide.tick.collectAsState()
                            val guideList by TvGuide.matches.collectAsState()
                            val matchText = remember(guideTick, guideList, s.name) { TvGuide.titleFor(s.name) }
                            val matchTime = remember(guideTick, guideList, s.name) { TvGuide.timeFor(s.name) }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    s.name,
                                    fontSize = 30.sp, fontWeight = FontWeight.Bold,
                                    color = if (current) AccentHi else TextMain,
                                )
                                if (matchText.isNotEmpty()) {
                                    Text(matchText, fontSize = 21.sp, color = Gold)
                                    if (matchTime.isNotEmpty()) Text("⏱ " + matchTime, fontSize = 18.sp, color = Muted)
                                }
                            }
                            if (s.official) Pill("رسمي", Gold)
                            if (playingNow) Pill("يعمل", Good)
                        }
                    }
                    if (!s.official && !s.bundled) TvButton("حذف", icon = SadaIcon.Trash) { app.sources.remove(s.id) }
                }
                }
            }
        }
    }

    if (showAdd) {
        AddUrlDialog(
            onDismiss = { showAdd = false },
            onAdd = { url ->
                showAdd = false
                scope.launch {
                    msg = try {
                        val n = app.sources.addFromUrl(url)
                        if (n > 0) "أُضيف $n عنصر" else "لم يُضف شيء"
                    } catch (e: Exception) {
                        "تعذّرت الإضافة: ${e.message}"
                    }
                }
            },
        )
    }
}

@Composable
private fun AddUrlDialog(onDismiss: () -> Unit, onAdd: (String) -> Unit) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surf1,
        titleContentColor = TextMain,
        textContentColor = TextMain,
        title = { Text("إضافة رابط", fontWeight = FontWeight.Bold) },
        text = {
            // الروابط تُكتب من اليسار لليمين
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    singleLine = true,
                    label = { Text("رابط صوت أو قائمة M3U / CFG") },
                )
            }
        },
        confirmButton = { TvButton("إضافة", primary = true) { if (url.isNotBlank()) onAdd(url.trim()) } },
        dismissButton = { TvButton("إلغاء", onClick = onDismiss) },
    )
}

// ---------------------------------------------------------------- الإعدادات

@Composable
private fun TokenDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var t by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Surf1,
        titleContentColor = TextMain,
        textContentColor = TextMain,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                OutlinedTextField(
                    value = t,
                    onValueChange = { t = it },
                    singleLine = true,
                    label = { Text("الرمز الذي بعد token=") },
                )
            }
        },
        confirmButton = { TvButton("حفظ", primary = true) { onSave(t.trim()) } },
        dismissButton = { TvButton("إلغاء", onClick = onDismiss) },
    )
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = Accent, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun SettingsTab() {
    val app = App.instance
    val prefs = app.prefs
    val ui by app.player.ui.collectAsState()
    var trigger by remember { mutableIntStateOf(prefs.triggerKey) }
    var autoResync by remember { mutableStateOf(prefs.autoResyncOnChannelChange) }
    var autoSync by remember { mutableStateOf(prefs.autoSyncEnabled) }
    var longBack by remember { mutableStateOf(prefs.longBackStops) }
    var holdVoice by remember { mutableStateOf(prefs.holdVoiceAfterChannelChange) }
    var fromMic by remember { mutableStateOf(prefs.captureFromMic) }
    var mode by remember { mutableIntStateOf(prefs.controlMode) }
    var pauseKey by remember { mutableIntStateOf(prefs.pauseKey) }
    var resumeKey by remember { mutableIntStateOf(prefs.resumeKey) }
    var calib by remember { mutableIntStateOf(prefs.calibMs) }
    var openKey by remember { mutableIntStateOf(prefs.openAppKey) }
    var voiceKey by remember { mutableIntStateOf(prefs.voiceMuteKey) }
    var refreshKey by remember { mutableIntStateOf(prefs.refreshAudioKey) }
    var smartKey by remember { mutableIntStateOf(prefs.smartSyncKey) }
    // 0 = لا شيء، 1 = زر فتح اللوحة، 2 = زر الإيقاف المؤقت، 3 = زر الاستئناف، 4 = زر كتم التعليق، 5 = زر تحديث الصوتية، 6 = زر فتح التطبيق
    var learning by remember { mutableIntStateOf(0) }
    var keyMsg by remember { mutableStateOf("") }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageHeader(SadaIcon.Settings, "الإعدادات")

        SectionLabel("رموز الصوتيات")
        var showToken by remember { mutableStateOf(false) }
        var tokenSaved by remember { mutableStateOf(prefs.anisToken.isNotEmpty()) }
        Text(
            if (tokenSaved) "رمز أنيس محفوظ على هذا الجهاز" else "لم تُدخل رمز أنيس بعد، لن تعمل صوتيات أنيس قبل إدخاله",
            color = if (tokenSaved) Good else Gold, fontSize = 18.sp,
        )
        TvButton(if (tokenSaved) "تغيير رمز أنيس" else "إدخال رمز أنيس") { showToken = true }
        if (showToken) {
            TokenDialog(
                title = "رمز أنيس",
                initial = prefs.anisToken,
                onDismiss = { showToken = false },
                onSave = { t ->
                    prefs.anisToken = t
                    app.sources.reloadAll()
                    tokenSaved = t.isNotEmpty()
                    showToken = false
                },
            )
        }
        var showFox by remember { mutableStateOf(false) }
        var foxSaved by remember { mutableStateOf(prefs.foxToken.isNotEmpty()) }
        Text(
            if (foxSaved) "رمز فوكس محفوظ على هذا الجهاز" else "لم تُدخل رمز فوكس بعد، لن تعمل صوتيات فوكس قبل إدخاله",
            color = if (foxSaved) Good else Gold, fontSize = 18.sp,
        )
        TvButton(if (foxSaved) "تغيير رمز فوكس" else "إدخال رمز فوكس") { showFox = true }
        if (showFox) {
            TokenDialog(
                title = "رمز فوكس",
                initial = prefs.foxToken,
                onDismiss = { showFox = false },
                onSave = { t ->
                    prefs.foxToken = t
                    app.sources.reloadAll()
                    foxSaved = t.isNotEmpty()
                    showFox = false
                },
            )
        }

        SectionLabel("المزامنة التلقائية")
        ToggleRow("المزامنة التلقائية المستمرة", autoSync, "تقيس الفرق وتؤخر الصورة وحدها") {
            autoSync = it
            if (it) app.autoSync.start() else app.autoSync.stop()
        }
        ToggleRow("إعادة القياس بعد تغيير القناة", autoResync) {
            autoResync = it
            prefs.autoResyncOnChannelChange = it
        }
        ToggleRow("كتم التعليق إن لم يتطابق بعد تغيير القناة", holdVoice, "يعيد المحاولة وحده كل نصف دقيقة") {
            holdVoice = it
            prefs.holdVoiceAfterChannelChange = it
        }
        ToggleRow("ضغطة طويلة على Back توقف صدى", longBack, "توقف التعليق وتصفّر تأخير الصورة") {
            longBack = it
            prefs.longBackStops = it
        }
        ToggleRow("التقاط صوت القناة من الميكروفون", fromMic, "احتياطي: يعمل فقط إن لم يتوفر وصول الريسيفر") {
            fromMic = it
            prefs.captureFromMic = it
        }

        SubsSettings()

        SectionLabel("التحكم بالريسيفر (تأخير الصورة)")
        val modeName = when (mode) {
            Prefs.CONTROL_ROOT -> "root"
            Prefs.CONTROL_ADB -> "ADB"
            Prefs.CONTROL_MEDIA -> "مفتاح وسائط"
            else -> "تلقائي"
        }
        ValueRow("الطريقة", modeName, "تلقائي: root ثم ADB ثم مفتاح وسائط. اضغط للتغيير") {
            mode = (mode + 1) % 4
            prefs.controlMode = mode
        }
        ValueRow("زر الإيقاف المؤقت", keyName(pauseKey), "الزر المرسل للريسيفر. اضغط ثم اختر زرًا") { learning = 2 }
        ValueRow("زر الاستئناف", keyName(resumeKey), "الافتراضي PLAY_PAUSE لكليهما (مبدّل)") { learning = 3 }

        FocusBox({ }, Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text("معايرة دقيقة", fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                    Text("إن بقي فرق ثابت بعد المزامنة، عدّل القيمة", color = Muted, fontSize = 16.sp)
                }
                Pill(String.format(Locale.US, "%+d م.ث", calib), Accent)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("20", icon = SadaIcon.Minus) { calib -= 20; prefs.calibMs = calib }
            TvButton("20", icon = SadaIcon.Plus) { calib += 20; prefs.calibMs = calib }
            TvButton("تصفير", icon = SadaIcon.Refresh) { calib = 0; prefs.calibMs = 0 }
        }

        SectionLabel("اللوحة العائمة والملخص")
        var idleSec by remember { mutableIntStateOf(prefs.panelIdleSec) }
        var bMode by remember { mutableIntStateOf(prefs.badgeMode) }
        var bSec by remember { mutableIntStateOf(prefs.badgeSeconds) }
        ValueRow("اختفاء اللوحة عند عدم اللمس", if (idleSec == 0) "لا تختفي" else "$idleSec ث", "تُغلق اللوحة وحدها بعد هذه المدة. اضغط للتغيير") {
            val opts = listOf(10, 20, 40, 60, 0)
            idleSec = opts[(opts.indexOf(idleSec) + 1).mod(opts.size)]
            prefs.panelIdleSec = idleSec
        }
        ValueRow(
            "ظهور ملخص الزاوية",
            when (bMode) { 1 -> "مدة محددة"; 2 -> "دائم"; else -> "حتى المطابقة" },
            "حتى المطابقة: يختفي بعد تمامها. مدة محددة: يختفي بعد المدة. دائم: يبقى ظاهرًا حتى بعد المطابقة",
        ) { bMode = (bMode + 1) % 3; prefs.badgeMode = bMode }
        if (bMode == 1) ValueRow("مدة ظهور الملخص", "$bSec ث", "تُحسب من بدء المزامنة. اضغط للتغيير") {
            val opts = listOf(30, 60, 120, 300, 600)
            bSec = opts[(opts.indexOf(bSec) + 1).mod(opts.size)]
            prefs.badgeSeconds = bSec
        }

        SectionLabel("أزرار الريموت")
        Text("كل زر يؤدي وظيفة واحدة، وتقدر تغيّره أو تعطّله. الأزرار أدناه تعمل أثناء مشاهدة القناة.", color = Muted, fontSize = 17.sp)
        ValueRow(
            "زر فتح التطبيق",
            keyLabel(openKey),
            "يفتح صدى في أي وقت. معطّل حتى تختار له زرًا",
        ) { keyMsg = ""; learning = 6 }
        ValueRow("زر فتح اللوحة", keyName(trigger), "ضغطتان سريعتان تفتحان اللوحة فوق القناة") { keyMsg = ""; learning = 1 }
        ValueRow(
            "زر كتم التعليق الخارجي",
            keyLabel(voiceKey),
            "يكتم التعليق وحده. الافتراضي: زر التقديم للأمام. زر الكتم العادي يبقى لصوت القناة",
        ) { keyMsg = ""; learning = 4 }
        ValueRow(
            "زر تحديث الصوتية",
            keyLabel(refreshKey),
            "يعيد تحميل الصوتية الشغّالة. الافتراضي: تشغيل/إيقاف (أثناء التعليق فقط)",
        ) { keyMsg = ""; learning = 5 }
        ValueRow(
            "زر المزامنة الذكية (بلمسة)",
            keyLabel(smartKey),
            "اضغطه على أي قناة: يقرأ المباراة من شريط المعلومات (Info) ويشغّل صوتيتها (فوكس ثم أنيس) ويبدأ المزامنة. معطّل حتى تختار زرًا",
        ) { keyMsg = ""; learning = 7 }
        SectionLabel("ترتيب الصوتيات للمزامنة بلمسة")
        run {
            val all by app.sources.all.collectAsState()
            var order by remember { mutableStateOf(prefs.smartOrder) }
            val fams = remember(all) { SmartSync.families(all) }
            Text(
                "المزامنة الذكية تجرّب الصوتيات بهذا الترتيب. اضغط أي خانة لتغيير الصوتية. الخانات الفارغة لصوتيات إضافية تضيفها لاحقًا",
                color = Muted, fontSize = 17.sp,
            )
            order.forEachIndexed { i, tok ->
                val label = if (tok.isEmpty()) "فارغة" else (fams.firstOrNull { it.first == tok }?.second ?: tok)
                ValueRow("الخانة ${i + 1}", label, "اضغط للتبديل بين الصوتيات الموجودة") {
                    val opts = listOf("") + fams.map { it.first }
                    val next = opts[(opts.indexOf(tok) + 1).mod(opts.size)]
                    val n = order.toMutableList().also { it[i] = next }
                    prefs.smartOrder = n
                    order = n
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvButton("استرجاع الأزرار الافتراضية", icon = SadaIcon.Refresh) {
                prefs.resetKeys()
                trigger = prefs.triggerKey; openKey = prefs.openAppKey
                voiceKey = prefs.voiceMuteKey; refreshKey = prefs.refreshAudioKey
                keyMsg = "رجعت الأزرار الافتراضية"
            }
            TvButton("تعطيل أزرار الاختصار الثلاثة", icon = SadaIcon.Cross) {
                prefs.openAppKey = 0; prefs.voiceMuteKey = 0; prefs.refreshAudioKey = 0
                openKey = 0; voiceKey = 0; refreshKey = 0
                keyMsg = "عُطّلت. اضغط أي صف لتعيين زر جديد"
            }
        }
        if (keyMsg.isNotEmpty()) Text(keyMsg, color = Accent, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        ValueRow("التوقيت الحالي لصوتك", "${fmtDelay(ui.delayMs)} ث", "اضغط للتصفير") { app.player.setDelay(0) }
        Spacer(Modifier.height(24.dp))
    }

    if (learning != 0) {
        KeyLearnDialog(
            onKey = { code ->
                val what = learning
                learning = 0
                when {
                    what == 2 -> { prefs.pauseKey = code; pauseKey = code }
                    what == 3 -> { prefs.resumeKey = code; resumeKey = code }
                    // أزرار الصوت والتنقل محجوزة
                    code in reservedKeys -> keyMsg = "هذا الزر محجوز (صوت أو اتجاهات). اختر زرًا آخر"
                    else -> {
                        // الزر الواحد لوظيفة واحدة: نفك ارتباطه من أي وظيفة أخرى
                        if (what != 1 && code == prefs.triggerKey) {
                            keyMsg = "هذا الزر لفتح اللوحة. غيّره أولًا أو اختر زرًا آخر"
                        } else {
                            if (what != 6 && openKey == code) { prefs.openAppKey = 0; openKey = 0 }
                            if (what != 4 && voiceKey == code) { prefs.voiceMuteKey = 0; voiceKey = 0 }
                            if (what != 5 && refreshKey == code) { prefs.refreshAudioKey = 0; refreshKey = 0 }
                            if (what != 7 && smartKey == code) { prefs.smartSyncKey = 0; smartKey = 0 }
                            if (what == 7) {
                                if (openKey == code) { prefs.openAppKey = 0; openKey = 0 }
                                if (voiceKey == code) { prefs.voiceMuteKey = 0; voiceKey = 0 }
                                if (refreshKey == code) { prefs.refreshAudioKey = 0; refreshKey = 0 }
                            }
                            when (what) {
                                1 -> { prefs.triggerKey = code; trigger = code }
                                4 -> { prefs.voiceMuteKey = code; voiceKey = code }
                                5 -> { prefs.refreshAudioKey = code; refreshKey = code }
                                6 -> { prefs.openAppKey = code; openKey = code }
                                7 -> { prefs.smartSyncKey = code; smartKey = code }
                            }
                            keyMsg = "تم: ${keyName(code)}"
                        }
                    }
                }
            },
            onDismiss = { learning = 0 },
        )
    }
}

// ---------------------------------------------------------------- التشخيص

/** يجرّب فتح شاشات الإعدادات بالترتيب؛ بعض واجهات الريسيفرات تحذف بعضها. يعيد true عند أول نجاح. */
internal fun openFirst(ctx: Context, intents: List<Intent>): Boolean {
    for (i in intents) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: Exception) {
        }
    }
    return false
}

private fun comp(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))

internal fun aboutIntents() = listOf(
    Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
    comp("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity"),
    comp("com.android.settings", "com.android.settings.Settings\$DeviceInfoSettingsActivity"),
    Intent(Settings.ACTION_SETTINGS),
)

internal fun developerIntents() = listOf(
    Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
    comp("com.android.tv.settings", "com.android.tv.settings.system.development.DevelopmentActivity"),
    comp("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity"),
    comp("com.android.settings", "com.android.settings.DevelopmentSettings"),
)

@Composable
private fun DiagnosticsTab() {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val eng by app.autoSync.ui.collectAsState()
    val ui by app.player.ui.collectAsState()
    var chanLvl by remember { mutableIntStateOf(0) }
    var extLvl by remember { mutableIntStateOf(0) }
    var log by remember { mutableStateOf("") }
    val testMsg by app.autoSync.testResult.collectAsState()

    LaunchedEffect(Unit) {
        while (true) {
            val now = System.nanoTime()
            val n = 2 * EnvelopeStore.BUCKETS_PER_SEC
            val from = now - n * EnvelopeStore.BUCKET_NS
            chanLvl = app.autoSync.chanEnv.slice(from, n).max().toInt()
            extLvl = app.player.refEnvelope.slice(from, n).max().toInt()
            log = AppLog.dump().lines().takeLast(14).joinToString("\n")
            delay(500)
        }
    }

    CompositionLocalProvider(LocalFramedCards provides true) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader(SadaIcon.Pulse, "التشخيص", "إن لم تعمل المزامنة، هنا تعرف أي جزء ناقص")

        // ملخص سريع بأول الصفحة (كان مدفونًا بآخرها)
        SadaCard(Modifier.fillMaxWidth()) {
            Text("ملخص سريع", style = MaterialTheme.typography.titleMedium)
            Text("إصدار التطبيق: ${BuildConfig.VERSION_NAME}", fontSize = 18.sp)
            Text("كتم القناة — ${app.autoSync.muteReport}", fontSize = 18.sp)
            Text("انجراف الصوتية — ${app.autoSync.driftReport}", fontSize = 18.sp)
            Text("قراءة تأخير الصورة — ${PanelAccessibilityService.menuRead.value}", fontSize = 18.sp)
        }

        SadaCard(Modifier.fillMaxWidth()) {
            Text("توقيت آخر مزامنة (صوّر هذا المربع)", style = MaterialTheme.typography.titleMedium)
            Text(eng.timing.ifEmpty { "لم تبدأ بعد" }, fontSize = 17.sp)
        }
        run {
            val gStatus by TvGuide.status.collectAsState()
            val gList by TvGuide.matches.collectAsState()
            SadaCard(Modifier.fillMaxWidth()) {
                Text("جدول المباريات (EPG)", style = MaterialTheme.typography.titleMedium)
                Text(gStatus, fontSize = 17.sp)
                Text("عدد المباريات المحمّلة: ${gList.size}", fontSize = 17.sp)
            }
        }
        DirectDelayCard()

        SadaCard(Modifier.fillMaxWidth()) {
            Text("تقرير مفصّل لآخر مزامنة (صوّره كاملًا)", style = MaterialTheme.typography.titleMedium)
            Text(eng.report.ifEmpty { "لم تبدأ بعد" }, fontSize = 15.sp)
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            StatusTile(
                SadaIcon.Library, "صوتك (التعليق)",
                if (extLvl >= 5) "يعمل — المستوى $extLvl" else if (ui.playing) "يعمل بلا إشارة" else "شغّل مصدرًا من المكتبة",
                extLvl >= 5, Modifier.weight(1f),
            )
            StatusTile(
                SadaIcon.Pulse, "صوت القناة",
                if (chanLvl >= 5) "يصل — المستوى $chanLvl"
                else if (!eng.capturing) eng.capture
                else "الالتقاط يعمل لكن لا يصله صوت. تأكد أن صوت القناة مسموع. المصدر: ${eng.capture}",
                chanLvl >= 5, Modifier.weight(1f),
            )
        }
        SadaCard(Modifier.fillMaxWidth()) {
            Text("إصدار التطبيق: ${BuildConfig.VERSION_NAME}", fontSize = 18.sp)
            Text("الالتقاط: ${eng.capture}", fontSize = 18.sp)
            Text("التحكم بالريسيفر: ${eng.control}", fontSize = 18.sp)
            Text("كتم القناة — ${app.autoSync.muteReport}", fontSize = 18.sp)
            Text("انجراف الصوتية — ${app.autoSync.driftReport}", fontSize = 18.sp)
            Text("قراءة تأخير الصورة — ${PanelAccessibilityService.menuRead.value}", fontSize = 18.sp)
        }

        SadaCard(Modifier.fillMaxWidth()) {
            var adbInfo by remember { mutableStateOf("…") }
            LaunchedEffect(Unit) {
                adbInfo = withContext(Dispatchers.IO) { app.autoSync.control.adbInfo() }
            }
            Text("حالة ADB في الريسيفر", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(adbInfo, color = Muted, fontSize = 17.sp)
        }

        SadaCard(Modifier.fillMaxWidth()) {
            val probing by app.autoSync.control.probing.collectAsState()
            val probeRes by app.autoSync.control.probeResult.collectAsState()
            Text("فحص الريسيفر", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "يقرأ معلومات من الريسيفر (قراءة فقط، دون تغيير أي شيء) ويرسلها تلقائيًا إلى فريق الدعم لتعرف كيف يُضبط تأخير الصورة.",
                color = Muted, fontSize = 17.sp,
            )
            Spacer(Modifier.height(12.dp))
            TvButton(if (probing) "جارٍ الفحص…" else "فحص الريسيفر وإرسال النتيجة", primary = true, icon = SadaIcon.Settings) {
                app.autoSync.control.startProbe { text ->
                    SupportReporter.send(app.prefs, "فحص الريسيفر\n" + text.take(3500))
                }
            }
            Spacer(Modifier.height(10.dp))
            TvButton(if (probing) "جارٍ التجربة…" else "تجربة قائمة تأخير الصورة", icon = SadaIcon.Settings) {
                app.autoSync.control.startDelayTest()
            }
            Spacer(Modifier.height(10.dp))
            TvButton(if (probing) "جارٍ التسجيل…" else "تسجيل سجل الريسيفر 40 ث (قراءة فقط)", icon = SadaIcon.Settings) {
                app.autoSync.releaseCaptureFor(55_000)
                app.autoSync.control.startSystemLog()
            }
            if (probeRes.isNotEmpty()) {
                val sections = remember(probeRes) { probeRes.split("\n\n").filter { it.isNotBlank() } }
                var idx by remember(probeRes) { mutableStateOf(0) }
                val cur = idx.coerceIn(0, (sections.size - 1).coerceAtLeast(0))
                Spacer(Modifier.height(10.dp))
                Text(sections.getOrElse(cur) { "" }, color = TextMain, fontSize = 17.sp)
                if (sections.size > 1) {
                    Spacer(Modifier.height(10.dp))
                    TvButton("القسم التالي (${cur + 1} من ${sections.size})", icon = SadaIcon.Settings) {
                        idx = (cur + 1) % sections.size
                    }
                }
            }
        }

        SadaCard(Modifier.fillMaxWidth()) {
            Text("آخر السجلات", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(log.ifEmpty { "—" }, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Spacer(Modifier.height(24.dp))
    }
    }
}

@Composable
private fun KeyLearnDialog(onKey: (Int) -> Unit, onDismiss: () -> Unit) {
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(200)
        runCatching { fr.requestFocus() }
    }
    // طوال فتح النافذة لا تلتقط خدمة الوصول أي زر، فيصل الزر المختار إلى هنا حتى لو كان مرتبطًا بوظيفة
    DisposableEffect(Unit) {
        PanelAccessibilityService.learningKeys = true
        onDispose { PanelAccessibilityService.learningKeys = false }
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(24.dp), color = Surf1) {
            Box(
                Modifier
                    .padding(40.dp)
                    .focusRequester(fr)
                    .focusable()
                    .onKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown) {
                            val code = e.nativeKeyEvent.keyCode
                            if (code == KeyEvent.KEYCODE_BACK) onDismiss() else onKey(code)
                            true
                        } else false
                    }
            ) {
                Text(
                    "اضغط الآن على الزر الذي تريده في الريموت\n(زر الرجوع للإلغاء)",
                    fontSize = 24.sp, fontWeight = FontWeight.Bold, color = TextMain,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- الدعم والتحديث

private val PROBLEMS = listOf("لا يتزامن الصوت", "لا يوجد صوت", "التطبيق يتوقف", "أخرى")

@Composable
private fun SupportTab() {
    val app = App.instance
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var msg by remember { mutableStateOf("") }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var problem by remember { mutableIntStateOf(0) }
    var note by remember { mutableStateOf("") }
    var updating by remember { mutableStateOf(false) }
    val tg = BuildConfig.SUPPORT_TELEGRAM
    // عند فتح الصفحة نتحقق بصمت، فيظهر زر «تنزيل وتثبيت» جاهزًا إن وُجد تحديث
    LaunchedEffect(Unit) {
        runCatching { UpdateChecker.check() }.getOrNull()?.let {
            update = it
            msg = "يوجد إصدار جديد ${it.versionName}"
        }
    }

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageHeader(SadaIcon.Support, "الدعم والتحديث")

        // تواصل مباشر عبر بوت تيليغرام: امسح الرمز بهاتفك
        if (tg.isNotEmpty()) {
            SadaCard(Modifier.fillMaxWidth()) {
                Text("تواصل معنا", style = MaterialTheme.typography.titleMedium)
                Text("امسح الرمز بكاميرا هاتفك لفتح بوت الدعم على تيليغرام", color = Muted, fontSize = 17.sp)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        QrCode(tg, boxSize = 190.dp)
                        Spacer(Modifier.height(8.dp))
                        Text("بوت تيليغرام", fontWeight = FontWeight.Bold)
                    }
                    Text(
                        "@" + tg.substringAfterLast('/'),
                        fontSize = 30.sp, fontWeight = FontWeight.Bold, color = AccentHi,
                    )
                }
            }
        }

        // نموذج بلاغ سريع
        SadaCard(Modifier.fillMaxWidth()) {
            Text("أرسل مشكلتك", style = MaterialTheme.typography.titleMedium)
            Text("نرفق معها تلقائيًا سجل التطبيق ومعرّف جهازك", color = Muted, fontSize = 17.sp)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PROBLEMS.forEachIndexed { i, label ->
                    TvButton(label, primary = i == problem) { problem = i }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text("تفاصيل إضافية (اختياري)") },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            TvButton("إرسال", primary = true, icon = SadaIcon.Support) {
                scope.launch {
                    val text = PROBLEMS[problem] + if (note.isNotBlank()) " — ${note.trim()}" else ""
                    msg = if (SupportReporter.send(app.prefs, text)) {
                        note = ""
                        "وصلنا بلاغك، شكرًا"
                    } else {
                        "تعذّر الإرسال. تأكد من الإنترنت أو تواصل معنا عبر البوت"
                    }
                }
            }
        }

        SadaCard(Modifier.fillMaxWidth()) {
            Text("الإصدار ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium)
            Text("معرّف الجهاز: ${app.prefs.deviceId.take(8)}", color = Muted)
            Spacer(Modifier.height(12.dp))
            val u = update
            if (u == null) {
                TvButton("التحقق من التحديث", primary = true, icon = SadaIcon.Refresh, enabled = !updating) {
                    scope.launch {
                        msg = "جارٍ التحقق…"
                        try {
                            val info = UpdateChecker.check()
                            update = info
                            msg = if (info == null) "أنت على آخر إصدار" else "يوجد إصدار جديد ${info.versionName}. اضغط الزر لتنزيله وتثبيته"
                        } catch (e: Exception) {
                            msg = "تعذّر التحقق: ${e.message}"
                        }
                    }
                }
            } else {
                if (u.notes.isNotEmpty() && u.notes != "New") Text(u.notes)
                Spacer(Modifier.height(8.dp))
                TvButton(
                    if (updating) "جارٍ التحديث…" else "تنزيل وتثبيت ${u.versionName}",
                    primary = true, icon = SadaIcon.Download, enabled = !updating,
                ) {
                    updating = true
                    scope.launch {
                        msg = AutoUpdater.updateNow(app, u) { msg = it }
                        updating = false
                    }
                }
            }
        }
        if (msg.isNotEmpty()) Text(msg, color = Accent, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(24.dp))
    }
}


// ---------------------------------------------------------------- الترجمة

@Composable
private fun SubsSettings() {
    val subs = App.instance.subs
    val ui by subs.ui.collectAsState()
    val url by subs.configUrl.collectAsState()
    var on by remember { mutableStateOf(subs.prefs.enabled) }
    var off by remember { mutableIntStateOf(subs.prefs.offsetMs) }
    var tick by remember { mutableIntStateOf(0) }

    SectionLabel("ترجمة الأفلام والمسلسلات")
    ToggleRow("تفعيل الترجمة التلقائية", on, "تقرأ البرنامج من الـEPG وتعرض ترجمة عربية فوق القناة") {
        on = it
        if (it) subs.start() else subs.stop()
    }
    // tick يعيد قراءة حالة المفاتيح بعد الحفظ من الموبايل
    Text("SubDL: ${subs.prefs.mask(subs.prefs.subdlKey)}   ·   Gemini: ${subs.prefs.mask(subs.prefs.geminiKey)}   ", color = Muted, fontSize = 17.sp)
    if (ui.title.isNotEmpty()) Text(ui.title, color = Gold, fontSize = 18.sp)
    Text(ui.status + if (ui.cues > 0) "  ·  ${ui.translated}/${ui.cues}" else "", color = if (ui.locked) Good else TextMain, fontSize = 18.sp)
    TvButton(if (url == null) "إدخال المفاتيح من الموبايل" else "إغلاق صفحة الإعداد", primary = url == null) {
        if (url == null) subs.openConfig() else subs.closeConfig()
        tick++
    }
    url?.let {
        Text("افتح هذا الرابط من موبايل على نفس الشبكة (أو امسح الرمز):", color = Muted, fontSize = 17.sp)
        Text(it, color = Accent, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        QrCode(it)
    }
    Text("الإزاحة اليدوية: " + String.format(java.util.Locale.US, "%+.1f ث", off / 1000.0) + "  (موجب = تتأخر الترجمة)", color = Muted, fontSize = 17.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        TvButton("−0.5 ث") { subs.nudge(-500); off = subs.prefs.offsetMs }
        TvButton("+0.5 ث") { subs.nudge(500); off = subs.prefs.offsetMs }
        TvButton("تصفير") { subs.prefs.offsetMs = 0; off = 0 }
    }
}
