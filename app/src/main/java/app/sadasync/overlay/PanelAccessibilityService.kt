package app.sadasync.overlay

import app.sadasync.sync.SmartSync
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import app.sadasync.App
import app.sadasync.ui.MainActivity
import app.sadasync.util.AppLog

/**
 * الجسر بين الريموت وفوق القناة:
 *  - يلتقط ضغطات الريموت (flagRequestFilterKeyEvents) حتى والتطبيق في الخلفية.
 *  - ضغطتان سريعتان على زر التفعيل (الأحمر افتراضيًا) تفتحان اللوحة.
 *  - أثناء ظهور اللوحة تُستهلك أزرار الاتجاهات/OK/Back وتقود اللوحة؛ بقية الأزرار (الصوت…) تمر للنظام.
 *  - تغيير القناة (CH+/CH- أو الأرقام) يُبلغ محرك المزامنة ليعيد القياس تلقائيًا.
 * يقرأ نصوص واجهة الريسيفر فقط ليعرف اسم المباراة، ولا يقرأ أي تطبيق آخر.
 */
class PanelAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var panel: PanelView? = null
    private var badge: StatusBadge? = null
    private var badgeVideo = -1
    private var badgeAudio = -1
    private var badgeLast = 0
    private var badgePlaying = false

    /** يحدّث الملخص الصغير في الزاوية ويخفيه عند ظهور اللوحة أو عند إيقاف المزامنة. */
    private val badgeTick = object : Runnable {
        override fun run() {
            try { updateBadge() } catch (e: Exception) { AppLog.d("badge: $e") }
            handler.postDelayed(this, 500)
        }
    }

    // ---- الخروج من الريسيفر للتطبيقات ثم العودة: الريسيفر ينسى تأخير الصورة، فنعيده
    private var awayPolls = 0
    private var awaySinceMs = 0L
    private val awayTick = object : Runnable {
        override fun run() {
            try { checkAway() } catch (e: Exception) { AppLog.d("away: $e") }
            handler.postDelayed(this, 2000)
        }
    }

    private fun activeAppPackage(): String? {
        val ws = windows ?: return null
        for (i in 0 until ws.size) {
            val w = ws[i]
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION || !w.isActive) continue
            return w.root?.packageName?.toString()
        }
        return null
    }

    private fun checkAway() {
        val app = App.instance
        val eng = app.autoSync
        if (!eng.running || app.prefs.videoDelayMs < 500 || !app.prefs.directDelayOk) { awayPolls = 0; awaySinceMs = 0L; return }
        val pkg = activeAppPackage() ?: return
        if (pkg == RECEIVER_UI_PKG) {
            val away = awaySinceMs
            awayPolls = 0; awaySinceMs = 0L
            if (away > 0 && System.currentTimeMillis() - away >= 3000L) eng.onReturnedToTv()
        } else {
            awayPolls++
            if (awayPolls >= 2 && awaySinceMs == 0L) awaySinceMs = System.currentTimeMillis()
        }
    }

    private fun updateBadge() {
        val app = App.instance
        val eng = app.autoSync
        val (sec, done) = eng.syncClock()
        val since = eng.msSinceLocked()
        // يظهر أثناء المزامنة، وثلاث ثوانٍ بعد تمامها ثم يختفي
        val playing = app.player.ui.value.playing
        if (playing && !badgePlaying) eng.restartSyncClock() // عند الضغط على «تشغيل» يبدأ العدّاد من الصفر
        badgePlaying = playing
        val on = app.prefs.activated && panel == null && when (app.prefs.badgeMode) {
            2 -> playing || eng.ui.value.enabled
            1 -> playing && eng.ui.value.enabled && eng.sinceStartMs() < app.prefs.badgeSeconds * 1000L
            else -> eng.ui.value.enabled && playing && ((!done && sec < 240) || (done && since in 0..3000))
        }
        if (!on) {
            badge?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            badge = null
            return
        }
        val v = app.prefs.videoDelayMs
        val a = app.player.ui.value.delayMs
        if (badgeVideo >= 0 && v != badgeVideo) badgeLast = 1
        else if (badgeAudio != Int.MIN_VALUE && badgeAudio != -1 && a != badgeAudio) badgeLast = 2
        badgeVideo = v
        badgeAudio = a
        val b = badge ?: StatusBadge(this).also {
            val d = resources.displayMetrics.density
            val lp = WindowManager.LayoutParams(
                (StatusBadge.W_DP * d).toInt(), (StatusBadge.H_DP * d).toInt(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.RIGHT
                x = (24 * d).toInt()
                y = (20 * d).toInt()
            }
            try { wm.addView(it, lp); badge = it } catch (e: Exception) { AppLog.d("badge addView failed: $e"); return }
        }
        b.update(
            app.player.ui.value.source?.name ?: "—",
            ProgramInfo.textFor(app.player.ui.value.source?.name),
            String.format(java.util.Locale.US, "%.1f s", v / 1000.0),
            String.format(java.util.Locale.US, "%.1f s", a / 1000.0),
            badgeLast,
            sec,
            done,
        )
    }
    private var lastTrigger = 0L
    private var lastInteraction = 0L
    private var swallowUp = -1

    private var longBackFired = false
    private val longBack = Runnable {
        longBackFired = true
        val app = App.instance
        app.autoSync.fullStop()
        showHud("أُوقف صدى", true)
    }

    private val ticker = object : Runnable {
        override fun run() {
            val p = panel ?: return
            val idle = App.instance.prefs.panelIdleSec
            if (idle > 0 && !p.waitingSecondTap && SystemClock.uptimeMillis() - lastInteraction > idle * 1000L) {
                hidePanel()
                return
            }
            p.refresh()
            handler.postDelayed(this, 250)
        }
    }

    /** بعد تغيير القناة بثوانٍ: الريسيفر صفّر تأخير الصورة والمحتوى تغيّر، فنعيد القياس من جديد. */
    private val resync = Runnable {
        val app = App.instance
        if (app.prefs.autoResyncOnChannelChange && app.player.ui.value.playing) {
            if (app.autoSync.running) app.autoSync.onChannelChange() else if (app.prefs.autoSyncEnabled) app.autoSync.start()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        AppLog.d("accessibility service connected")
        App.instance.autoSync.control.direct.onResult = { msg -> handler.post { showHud(msg, true) } }
        handler.removeCallbacks(badgeTick)
        handler.post(badgeTick)
        handler.removeCallbacks(awayTick)
        handler.postDelayed(awayTick, 2000)
        instance = this
        subtitles = SubtitleOverlay(this, wm)
        if (App.instance.subs.prefs.enabled) App.instance.subs.start()
    }

    /** نافذة الترجمة (تُرسم عبر خدمة الوصول). */
    @Volatile var subtitles: SubtitleOverlay? = null

    private var lastBannerParse = 0L

    /** شريط معلومات القناة في واجهة الريسيفر: نقرأ منه اسم البرنامج الجاري (المباراة). */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg != RECEIVER_UI_PKG) return
        // اسم المباراة لا يلزم إلا أثناء التعليق أو المزامنة؛ بدونهما لا نقرأ شجرة واجهة الريسيفر أبدًا
        val app = App.instance
        val smartOn = app.prefs.smartSyncKey != 0 && event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!app.player.ui.value.playing && !app.autoSync.running && panel == null && !smartOn) return
        val now = SystemClock.uptimeMillis()
        // واجهة الريسيفر تتغير باستمرار (ساعة، شريط تقدم): قراءة الشجرة كل مرة تُثقل الجهاز كله. نقرأ فورًا عند تغيّر النافذة
        // (قناة جديدة، قائمة)، وكل 4 ثوانٍ على الأكثر عند تغيّر المحتوى فقط.
        val minGap = if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) 800L else 8_000L
        if (now - lastBannerParse < minGap) return
        lastBannerParse = now
        handler.postDelayed({
            try { parseBanner() } catch (e: Exception) { AppLog.d("banner parse: $e") }
        }, 300)
    }

    private fun collectList(n: AccessibilityNodeInfo?, out: MutableList<String>, depth: Int = 0) {
        // كل getChild استدعاء بين عمليات (Binder): نحدّ العمق وعدد العناصر
        if (n == null || depth > 25 || out.size > 120) return
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        for (i in 0 until n.childCount) collectList(n.getChild(i), out, depth + 1)
    }

    private fun parseBanner() {
        val ws = windows ?: return
        for (i in 0 until ws.size) {
            val root = ws[i].root ?: continue
            if (root.packageName?.toString() != RECEIVER_UI_PKG) continue
            val lines = ArrayList<String>()
            collectList(root, lines)
            ProgramInfo.parse(lines)
        }
    }

    /**
     * يقرأ قيمة «Video Delay» الظاهرة في قائمة الصوت بالريسيفر (مثل 2.0 sec) بالميلي ثانية، أو null إن لم تظهر.
     * هكذا نعرف القيمة الحقيقية بدل افتراضها، فلا نحتاج تصفير القائمة بـ 120 ضغطة.
     */
    fun readVideoDelayMs(): Int? {
        val ws = windows ?: return null
        val sample = ArrayList<String>()
        for (i in 0 until ws.size) {
            val root = ws[i].root ?: continue
            if (root.packageName?.toString() == packageName) continue
            val lines = ArrayList<String>()
            collectList(root, lines)
            if (sample.size < 12) sample.addAll(lines.take(12 - sample.size))
            val idx = lines.indexOfFirst { it.contains("Video Delay", ignoreCase = true) }
            if (idx < 0) continue
            for (j in idx until minOf(idx + 5, lines.size)) {
                val m = Regex("(\\d+(?:\\.\\d+)?)\\s*sec", RegexOption.IGNORE_CASE).find(lines[j]) ?: continue
                val ms = Math.round(m.groupValues[1].toDouble() * 1000).toInt()
                menuRead.value = "قرأت من القائمة: ${ms / 1000.0} ث"
                menuReadOk = true
                return ms
            }
        }
        menuRead.value = "لم أجد Video Delay بالقائمة. النصوص: " + sample.joinToString(" | ") { it.take(30) }
        return null
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        subtitles?.destroy(); subtitles = null
        handler.removeCallbacks(badgeTick)
        handler.removeCallbacks(awayTick)
        badge?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        badge = null
        removeHud()
        hideChannels()
        hidePanel()
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val app = App.instance
        if (!app.prefs.activated) return false
        val code = event.keyCode

        // نافذة «اختر زرًا» مفتوحة في التطبيق: كل الأزرار تصلها كما هي
        if (learningKeys) return false

        // قائمة القنوات الناقلة مفتوحة: الأسهم تمرّر وأي زر آخر يغلقها
        channelsView?.let { v ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> v.scrollBy(1)
                    KeyEvent.KEYCODE_DPAD_UP -> v.scrollBy(-1)
                    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE -> return false
                    else -> hideChannels()
                }
            }
            return true
        }

        // أزرار يرسلها التطبيق نفسه إلى قائمة الريسيفر: لا نلتقطها
        if (app.autoSync.control.isInjectedKey(code)) return false

        // أثناء دراسة تطبيق آخر تمر كل الأزرار إليه
        if (app.study.active) return false

        // نبتلع حدث الرفع (UP) المقابل لضغطة استهلكناها سابقًا
        if (event.action == KeyEvent.ACTION_UP && code == swallowUp) {
            swallowUp = -1
            return true
        }

        // زر الكتم: صوت القناة الأساسي فقط، أثناء التعليق أو ما دمنا نحن من كتمها
        if (code == KeyEvent.KEYCODE_VOLUME_MUTE &&
            (app.player.ui.value.playing || app.autoSync.channelHeldMuted)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val mute = !app.autoSync.channelIsMuted
                val ok = app.autoSync.toggleChannelMute()
                showHud(
                    when {
                        !ok -> "تعذّر التحكم بصوت القناة"
                        mute -> "القناة مكتومة"
                        else -> "القناة مسموعة"
                    },
                    ok && mute,
                )
            }
            return true
        }
        if (code == KeyEvent.KEYCODE_VOLUME_UP && app.autoSync.channelHeldMuted) {
            app.autoSync.releaseIdleMute()
            return false
        }

        // فتح التطبيق: يعمل في أي وقت (القناة تعمل أو لا)
        if (app.prefs.openAppKey != 0 && code == app.prefs.openAppKey && code != app.prefs.triggerKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openApp()
            return true
        }

        // المزامنة الذكية بلمسة واحدة (الزر يحدده المستخدم، معطّل افتراضيًا)
        if (app.prefs.smartSyncKey != 0 && code == app.prefs.smartSyncKey && code != app.prefs.triggerKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) smartSync()
            return true
        }

        if (app.player.ui.value.playing) {
            // الزر الذي اختاره المستخدم: التعليق الخارجي فقط
            if (app.prefs.voiceMuteKey != 0 && code == app.prefs.voiceMuteKey) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    val on = !app.player.ui.value.myAudio
                    app.player.setMyAudio(on)
                    showHud(if (on) "التعليق مسموع" else "التعليق مكتوم", !on)
                }
                return true
            }
            // اختصار تحديث الصوتية
            if (app.prefs.refreshAudioKey != 0 && code == app.prefs.refreshAudioKey && code != app.prefs.triggerKey) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    app.player.refresh()
                    showHud("يحدّث الصوتية…", false)
                }
                return true
            }
            if (isVolumeKey(code) && app.prefs.volKeysForApp) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    app.player.nudgeVolume(if (code == KeyEvent.KEYCODE_VOLUME_UP) +5 else -5)
                    showHud(null, false)
                }
                return true
            }
        }

        if (panel != null) return handlePanelKey(event)

        // اللوحة أُغلقت للتو: ضغطات الاتجاهات المتأخرة لا تُمرَّر للتلفاز حتى لا تبدّل القناة بالخطأ
        if (SystemClock.uptimeMillis() - panelClosedAt < 700 && isNavKey(code)) return true

        // ضغطة طويلة على Back أثناء التعليق: نوقف صدى كله (وليس ضغطة Back العادية)
        if (code == KeyEvent.KEYCODE_BACK && app.prefs.longBackStops &&
            (app.player.ui.value.playing || app.autoSync.running)
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) {
                    longBackFired = false
                    handler.removeCallbacks(longBack)
                    handler.postDelayed(longBack, LONG_BACK_MS)
                } else if (longBackFired) return true // لا نترك النظام يفسّرها ضغطة طويلة أخرى
            } else if (event.action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(longBack)
                if (longBackFired) { longBackFired = false; return true }
            }
            return false
        }

        if (code == app.prefs.triggerKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val now = SystemClock.uptimeMillis()
                if (now - lastTrigger < DOUBLE_PRESS_MS) {
                    lastTrigger = 0
                    swallowUp = code
                    showPanel()
                    return true
                }
                lastTrigger = now
            }
            return false
        }

        if (event.action == KeyEvent.ACTION_UP && isChannelKey(code)) {
            handler.removeCallbacks(resync)
            handler.postDelayed(resync, RESYNC_DELAY_MS)
        }
        return false
    }

    /** يقرأ عنوان المباراة من شريط الريسيفر الآن ويبدأ المزامنة الذكية. */
    private fun smartSync() {
        try { parseBanner() } catch (e: Exception) { AppLog.d("smart banner: $e") }
        val fresh = SystemClock.uptimeMillis() - ProgramInfo.stampMs <= 15_000L
        val title = ProgramInfo.current.value
        if (!fresh || title.isBlank()) {
            showHud("افتح شريط المعلومات (Info) ثم اضغط الزر", false)
            return
        }
        showHud("قرأت: ${title.take(40)}", false)
        SmartSync.start(title) { showHud(it, false) }
    }

    private var channelsView: ChannelsOverlayView? = null
    private val hideChannelsRun = Runnable { hideChannels() }

    /** يعرض القنوات الناقلة لمباراة فوق صورة الريسيفر (نافذة مستقلة عن اللوحة العائمة). يُغلق بأي زر أو بعد دقيقة. */
    fun showChannels(m: app.sadasync.guide.GuideMatch) {
        handler.post {
            hideChannels()
            hidePanel()
            val v = ChannelsOverlayView(this, m)
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            )
            try {
                wm.addView(v, lp)
                channelsView = v
                handler.postDelayed(hideChannelsRun, 60_000L)
            } catch (e: Exception) {
                AppLog.d("channels addView failed: $e")
            }
        }
    }

    private fun hideChannels() {
        handler.removeCallbacks(hideChannelsRun)
        channelsView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        channelsView = null
    }

    /** يفتح شاشة صدى فوق ما يعرضه الريسيفر. */
    private fun openApp() {
        hidePanel()
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
        } catch (e: Exception) {
            AppLog.d("open app failed: $e")
        }
    }

    private fun handlePanelKey(event: KeyEvent): Boolean {
        val p = panel ?: return false
        val code = event.keyCode
        AppLog.d("panel key code=$code action=${event.action} rep=${event.repeatCount}")
        val handled = when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> true
            else -> code == App.instance.prefs.triggerKey
        }
        if (!handled) return false

        // Back داخل اللوحة: الضغطة القصيرة تعمل عند رفع الإصبع، والطويلة تصفّر تأخير الصوت وتبقي اللوحة مفتوحة
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            lastInteraction = SystemClock.uptimeMillis()
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) {
                    panelBackFired = false
                    handler.removeCallbacks(panelLongBack)
                    handler.postDelayed(panelLongBack, PANEL_LONG_BACK_MS)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                handler.removeCallbacks(panelLongBack)
                if (panelBackFired) panelBackFired = false
                else if (!p.onBack()) hidePanel() // لا نبتلع رفع Back التالي
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            lastInteraction = SystemClock.uptimeMillis()
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> p.move(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> p.move(1)
                KeyEvent.KEYCODE_DPAD_LEFT -> p.adjust(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> p.adjust(1)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (p.activate()) closeByKey(code)
                else -> Unit
            }
        }
        return true
    }

    private var panelBackFired = false
    private val panelLongBack = Runnable {
        panelBackFired = true
        App.instance.player.setDelay(0)
        lastInteraction = SystemClock.uptimeMillis()
        showHud("صُفّر تأخير الصوت", false)
    }

    private fun closeByKey(code: Int) {
        swallowUp = code
        hidePanel()
    }

    private fun isVolumeKey(code: Int) =
        code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN

    private var hud: VolumeHud? = null
    private val hideHud = Runnable { removeHud() }

    /** [label] نص حالة الكتم، أو null لعرض شريط مستوى التعليق. */
    private fun showHud(label: String?, labelMuted: Boolean) {
        val ui = App.instance.player.ui.value
        // القيمة الجديدة تصل بعد لحظة؛ نعرض المتوقعة فورًا بدل انتظار تحديث الحالة
        handler.post {
            val v = hud ?: VolumeHud(this).also {
                val d = resources.displayMetrics.density
                val lp = WindowManager.LayoutParams(
                    (VolumeHud.W_DP * d).toInt(), (VolumeHud.H_DP * d).toInt(),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    y = (56 * d).toInt()
                }
                try { wm.addView(it, lp); hud = it } catch (e: Exception) { AppLog.d("hud addView failed: $e"); return@post }
            }
            v.label = label
            if (label != null) {
                v.muted = labelMuted
            } else {
                handler.postDelayed({
                    val u = App.instance.player.ui.value
                    if (v.label == null) {
                        v.pct = u.volumePct
                        v.muted = !u.myAudio
                    }
                }, 60)
                v.pct = ui.volumePct
                v.muted = !ui.myAudio
            }
            handler.removeCallbacks(hideHud)
            handler.postDelayed(hideHud, 1600)
        }
    }

    private fun removeHud() {
        hud?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        hud = null
    }

    private fun isChannelKey(code: Int) =
        code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN ||
            code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9

    private fun showPanel() {
        if (panel != null) return
        val v = PanelView(this)
        val lp = WindowManager.LayoutParams(
            (PanelView.WIDTH_DP * resources.displayMetrics.density).toInt(),
            (PanelView.HEIGHT_DP * resources.displayMetrics.density).toInt(),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            // نافذة قابلة للتركيز: أثناء فتح اللوحة تأخذ هي تركيز الإدخال، فلا تصل أزرار الاتجاهات إلى واجهة الريسيفر
            // (كانت تبدّل القنوات التلفزيونية أثناء التنقل بين الصوتيات)
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            // بكامل الإعتام نجعل النافذة نفسها معتمة (OPAQUE): الريسيفر كان يمزج النافذة الشفافة مع الفيديو فيبدو كل شيء باهتًا
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = (32 * resources.displayMetrics.density).toInt()
            y = (32 * resources.displayMetrics.density).toInt()
        }
        try {
            wm.addView(v, lp)
        } catch (e: Exception) {
            AppLog.d("addView failed: $e")
            return
        }
        panel = v
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        v.setOnKeyListener { _, _, _ -> true } // أي زر يصل للنافذة نبتلعه
        v.post { try { v.requestFocus() } catch (_: Exception) {} }
        lastInteraction = SystemClock.uptimeMillis()
        handler.postDelayed(ticker, 250)
    }

    private var panelClosedAt = 0L

    private fun isNavKey(code: Int) = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
        code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT ||
        code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER

    private fun hidePanel() {
        handler.removeCallbacks(ticker)
        if (panel != null) { panelClosedAt = SystemClock.uptimeMillis(); AppLog.d("panel hidden") }
        panel?.let {
            try {
                wm.removeView(it)
            } catch (e: Exception) {
                AppLog.d("removeView failed: $e")
            }
        }
        panel = null
    }

    // ------------------------------------------------------------ اختبار قراءة نص الشاشة (اسم المباراة)

    private fun collectText(n: AccessibilityNodeInfo?, out: MutableSet<String>, depth: Int = 0) {
        if (n == null || depth > 40) return
        n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        for (i in 0 until n.childCount) collectText(n.getChild(i), out, depth + 1)
    }

    /** يقرأ نصوص كل النوافذ الظاهرة (عدا نوافذ صدى نفسه). */
    private fun sampleScreen(found: MutableMap<String, MutableSet<String>>) {
        val ws = windows ?: return
        for (i in 0 until ws.size) {
            val root = ws[i].root ?: continue
            val pkg = root.packageName?.toString() ?: "؟"
            if (pkg == packageName) continue
            collectText(root, found.getOrPut(pkg) { LinkedHashSet() })
        }
    }

    /** يأخذ عينة كل ثانية طوال [seconds] ثانية ويجمع النصوص الظاهرة، لأن شريط معلومات القناة يختفي بسرعة. */
    fun startScreenRead(seconds: Int) {
        val found = LinkedHashMap<String, MutableSet<String>>()
        screenText.value = "ابدأ الآن: اضغط زر Info أو بدّل القناة ليظهر شريط المعلومات… (${seconds} ث)"
        var left = seconds
        val tick = object : Runnable {
            override fun run() {
                try { sampleScreen(found) } catch (e: Exception) { AppLog.d("screen read: $e") }
                left--
                if (left > 0) {
                    screenText.value = "جارٍ القراءة… باقي $left ث (اضغط Info على الريموت)"
                    handler.postDelayed(this, 1000)
                } else {
                    val sb = StringBuilder()
                    for ((pkg, lines) in found) {
                        sb.append(pkg).append(":\n")
                        lines.take(25).forEach { sb.append("  • ").append(it.take(80)).append('\n') }
                    }
                    screenText.value = if (sb.isEmpty()) "لم أقرأ أي نص (الشاشة ما أعطت نصًا)" else sb.toString().take(2500)
                }
            }
        }
        handler.post(tick)
    }

    companion object {
        /** نتيجة قراءة نص الشاشة، يعرضها التشخيص. */
        val screenText = MutableStateFlow("لم يُجرَّب بعد")

        /** آخر قراءة لتأخير الصورة من قائمة الريسيفر (للتشخيص). */
        val menuRead = MutableStateFlow("لم تُقرأ بعد")

        /** صارت قراءة قائمة الريسيفر ممكنة مرة على الأقل على هذا الجهاز. */
        @Volatile var menuReadOk = false

        @Volatile
        var instance: PanelAccessibilityService? = null

        private const val RECEIVER_UI_PKG = "com.tosmart.aurum"
        private const val DOUBLE_PRESS_MS = 700L
        private const val IDLE_HIDE_MS = 20_000L
        private const val RESYNC_DELAY_MS = 2_500L
        private const val LONG_BACK_MS = 1_500L
        private const val PANEL_LONG_BACK_MS = 800L

        /** نافذة «اختر زرًا» مفتوحة: الخدمة لا تلتقط أي زر حتى تصل كلها إلى النافذة. */
        @Volatile var learningKeys = false
    }
}
