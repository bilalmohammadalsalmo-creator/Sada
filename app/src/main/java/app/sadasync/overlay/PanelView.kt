package app.sadasync.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import app.sadasync.epg.TvGuide
import app.sadasync.App
import app.sadasync.R
import app.sadasync.data.AudioSource
import app.sadasync.data.SourceGroups
import app.sadasync.sync.EngineUi
import app.sadasync.sync.EnvelopeStore
import app.sadasync.sync.SyncBrain
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * اللوحة التي تظهر فوق القناة: قائمة أوامر على اليمين، وعلى اليسار حالة المزامنة الحيّة مع موجتي الصوت
 * (القناة وصوتك) لترى المطابقة بعينك. تُرسم برمجيًا لأنها تعيش داخل نافذة Overlay تابعة لخدمة الوصول،
 * ويقودها الريموت عبر PanelAccessibilityService (لا تأخذ التركيز).
 */
class PanelView(ctx: Context) : View(ctx) {

    private class Row(
        val label: String,
        val value: () -> String,
        val onLeft: (() -> Unit)? = null,
        val onRight: (() -> Unit)? = null,
        val onCenter: (() -> Boolean)? = null, // يعيد true لطلب إغلاق اللوحة
    )

    companion object {
        const val WIDTH_DP = 860
        const val HEIGHT_DP = 545
        private const val GOLD = 0xFFFFB020.toInt()
        private const val GREEN = 0xFF5BD97B.toInt()
        private const val RED = 0xFFFF6B6B.toInt()
        private const val GRAY = 0xFF8A8F98.toInt()
        private const val TEAL = 0xFF2EC4B6.toInt()
        private const val TEAL_HI = 0xFF5EEAD4.toInt()
        private const val MUTED = 0xFF93A4C0.toInt()
        private const val WAVE_SECONDS = 10
        private const val WAVE_COLS = 100
    }

    private val app = App.instance
    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d

    private val rows: List<Row>
    private var sel = 0

    // المزامنة بنقرتين: 0 = جاهز، 1 = بانتظار الضغطة الثانية
    private var tapStep = 0
    private var tapT1 = 0L

    /** بانتظار الضغطة الثانية: تبقى اللوحة ظاهرة حتى لا تضيع الضغطة الأولى. */
    val waitingSecondTap: Boolean
        get() = tapStep == 1 && System.nanoTime() - tapT1 <= 60_000_000_000L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT }
    private val rect = RectF()

    private fun fmtDelay(ms: Int) = String.format(Locale.US, "%+.1f ث", ms / 1000.0)
    private fun fmtSec(ms: Int) = String.format(Locale.US, "%+.2f ث", ms / 1000.0)

    /** يعزل النص كي تبقى الأسهم في مكانها داخل واجهة RTL. */
    private fun arrows(s: String) = "⁦◂  $s  ▸⁩"

    init {
        val p = app.player
        val e = app.autoSync
        rows = listOf(
            Row("تشغيل", { if (p.ui.value.playing) "يعمل" else "متوقف" }, onCenter = { p.toggle(); false }),
            Row(
                "الصوتية", { p.ui.value.source?.name ?: "—" },
                onCenter = { openDrop(); false },
            ),
            Row("تحديث الصوتية", { if (p.ui.value.playing) "اضغط" else "متوقف" }, onCenter = { p.refresh(); false }),
            Row(
                "المزامنة التلقائية", { if (e.ui.value.enabled) "مفعّلة" else "متوقفة" },
                onCenter = { if (e.ui.value.enabled) e.stop() else e.start(); false },
            ),
            Row("مزامنة الآن", { "اضغط" }, onCenter = { e.resync(); false }),
            Row(
                "مزامنة بنقرتين",
                {
                    if (waitingSecondTap) "عند التعليق · ${(System.nanoTime() - tapT1) / 1_000_000_000L} ث"
                    else "اضغط (1/2)"
                },
                onCenter = { tapSync(e); false },
            ),
            Row(
                "تأخير صوتك", { arrows(fmtDelay(p.ui.value.delayMs)) },
                onLeft = { p.nudgeDelay(-500) }, onRight = { p.nudgeDelay(500) },
                onCenter = { p.setDelay(0); false },
            ),
            Row(
                "تأخير الصورة",
                {
                    val pend = e.pendingVideoMs
                    val ms = if (pend >= 0) pend else app.prefs.videoDelayMs
                    arrows(String.format(Locale.US, "%.1f ث", ms / 1000.0) + if (pend >= 0) " …" else "")
                },
                onLeft = { e.nudgeVideoDelay(-500) }, onRight = { e.nudgeVideoDelay(500) },
            ),
            Row(
                "ضبط دقيق", { arrows(fmtDelay(p.ui.value.delayMs)) },
                onLeft = { p.nudgeDelay(-100) }, onRight = { p.nudgeDelay(100) },
            ),
            Row("صوت التعليق", { if (p.ui.value.myAudio) "مسموع" else "مكتوم" }, onCenter = { p.toggleMyAudio(); false }),
            Row(
                "صوت القناة", { if (e.channelIsMuted) "مكتوم" else "مسموع" },
                onCenter = { e.toggleChannelMute(); false },
            ),
            Row(
                "تجربة تأخير الصورة 10 ث", { "اضغط" },
                // تُغلق اللوحة، وبعد 4 ثوانٍ يُرسل الأمر والقناة ظاهرة؛ النتيجة في «التشخيص»
                onCenter = { e.control.direct.startTry(10, calibrate = true, startAfterSec = 4); true },
            ),
            Row("إغلاق", { "" }, onCenter = { true }),
        )
    }

    /** النقرة الأولى عند سماع الحدث في القناة، والثانية عند سماعه في التعليق. */
    private fun tapSync(e: app.sadasync.sync.AutoSyncEngine) {
        val now = System.nanoTime()
        if (tapStep == 1 && (now - tapT1) > 60_000_000_000L) tapStep = 0 // انتهت المهلة
        if (tapStep == 0) {
            tapT1 = now
            tapStep = 1
            e.holdForManual()
        } else {
            tapStep = 0
            e.manualOffset(((now - tapT1) / 1_000_000L).toInt())
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dp(WIDTH_DP.toFloat()).toInt(), dp(HEIGHT_DP.toFloat()).toInt())
    }

    fun refresh() = invalidate()

    fun move(dir: Int) {
        if (dd > 0) {
            if (ddEntries.isNotEmpty()) ddSel = (ddSel + dir + ddEntries.size) % ddEntries.size
            invalidate()
            return
        }
        sel = (sel + dir + rows.size) % rows.size
        invalidate()
    }

    // ------------------------------------------------------------ القائمة المنسدلة للصوتيات

    private class DdEntry(val title: String, val sub: String, val src: AudioSource?, val group: String?) {
        // تُحسب مرة واحدة عند بناء القائمة لا عند كل رسم (كانت سبب بطء الصوتيات التي عليها جدول مباريات)
        val match: String = if (src != null) TvGuide.titleFor(src.name) else ""
        val time: String = if (src != null) TvGuide.timeFor(src.name) else ""
        var fitW = -1f
        var fitTitle = title
        var fitMatch = match
    }

    private var dd = 0 // 0 مغلقة، 1 مجموعات، 2 صوتيات مجموعة
    private var ddSel = 0
    private var ddScroll = 0
    private var ddGroup: String? = null
    private var ddEntries: List<DdEntry> = emptyList()

    private fun sourcesByGroup(): Map<String, List<AudioSource>> =
        app.sources.all.value.filter { it.id != SourceGroups.SILENCE_ID }.groupBy { SourceGroups.of(it) }

    private fun openDrop() {
        val by = sourcesByGroup()
        val list = ArrayList<DdEntry>()
        app.sources.all.value.firstOrNull { it.id == SourceGroups.SILENCE_ID }?.let {
            list += DdEntry(it.name, "", it, null)
        }
        for (g in SourceGroups.named) list += DdEntry(g, groupCount(by[g]?.size ?: 0), null, g)
        by[SourceGroups.OTHER]?.let { list += DdEntry(SourceGroups.OTHER, groupCount(it.size), null, SourceGroups.OTHER) }
        ddEntries = list
        dd = 1
        ddGroup = null
        val cur = app.player.ui.value.source
        val curGroup = cur?.let { if (it.id == SourceGroups.SILENCE_ID) null else SourceGroups.of(it) }
        ddSel = list.indexOfFirst { if (cur?.id == SourceGroups.SILENCE_ID) it.src?.id == cur.id else it.group == curGroup }.coerceAtLeast(0)
        ddScroll = 0
        invalidate()
    }

    private fun groupCount(n: Int) = if (n == 0) "فارغة" else "$n ◂"

    private fun openGroup(g: String) {
        val items = sourcesByGroup()[g].orEmpty()
        ddEntries = items.map { DdEntry(it.name, "", it, null) }
        dd = 2
        ddGroup = g
        val curId = app.player.ui.value.source?.id
        ddSel = items.indexOfFirst { it.id == curId }.coerceAtLeast(0)
        ddScroll = 0
    }

    private fun closeDrop() {
        dd = 0
        ddEntries = emptyList()
        invalidate()
    }

    /** زر الرجوع: يغلق/يرجع خطوة داخل القائمة المنسدلة؛ يعيد false إن لم تكن مفتوحة (فتُغلق اللوحة). */
    fun onBack(): Boolean {
        when (dd) {
            2 -> {
                val g = ddGroup
                openDrop()
                ddSel = ddEntries.indexOfFirst { it.group == g }.coerceAtLeast(0)
            }
            1 -> closeDrop()
            else -> return false
        }
        invalidate()
        return true
    }

    private fun drawDropdown(c: Canvas, l: Float, r: Float, top: Float, h: Float) {
        val bottom = h - dp(34f)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0C1626.toInt()
        rect.set(l - dp(6f), top - dp(6f), r + dp(6f), bottom)
        c.drawRoundRect(rect, dp(16f), dp(16f), paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(1.5f)
        paint.color = TEAL
        c.drawRoundRect(rect, dp(16f), dp(16f), paint)
        drawText(c, if (dd == 2) (ddGroup ?: "") else "اختر الصوتية", r - dp(8f), top + dp(18f), 16f, TEAL_HI, true, bold = true)
        if (dd == 2) drawText(c, "◂ رجوع", l + dp(8f), top + dp(18f), 12f, GRAY, false)
        val rh = dp(72f)
        val gp = dp(5f)
        val listTop = top + dp(32f)
        val vis = ((bottom - listTop - dp(8f)) / (rh + gp)).toInt().coerceAtLeast(3)
        if (ddEntries.isEmpty()) {
            drawText(c, "لا توجد صوتيات هنا بعد", r - dp(14f), listTop + dp(24f), 15f, GRAY, true)
            return
        }
        if (ddSel < ddScroll) ddScroll = ddSel
        if (ddSel >= ddScroll + vis) ddScroll = ddSel - vis + 1
        val curId = app.player.ui.value.source?.id
        for (k in 0 until vis) {
            val i = ddScroll + k
            if (i >= ddEntries.size) break
            val e = ddEntries[i]
            val y = listTop + k * (rh + gp)
            rect.set(l, y, r, y + rh)
            paint.style = Paint.Style.FILL
            if (i == ddSel) {
                paint.color = solid(0x552EC4B6.toInt())
                c.drawRoundRect(rect, dp(12f), dp(12f), paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(2f)
                paint.color = TEAL_HI
                c.drawRoundRect(rect, dp(12f), dp(12f), paint)
            } else {
                paint.color = solid(0x14FFFFFF.toInt())
                c.drawRoundRect(rect, dp(12f), dp(12f), paint)
            }
            val isCur = e.src != null && e.src.id == curId
            val lg = dp(40f)
            SourceLogos.draw(c, e.title, r - dp(10f) - lg / 2f, y + rh / 2f, lg)
            val tx = r - dp(10f) - lg - dp(8f)
            val tw = tx - l - dp(34f)
            val m = e.match
            val tm = e.time
            if (e.fitW != tw) {
                e.fitW = tw
                e.fitTitle = fit(e.title, tw, 18f)
                e.fitMatch = if (m.isNotEmpty()) fit(m, tw, 13f) else ""
            }
            val ty = if (m.isNotEmpty()) y + dp(26f) else y + dp(44f)
            drawText(c, e.fitTitle, tx, ty, 18f, if (isCur) GREEN else Color.WHITE, true, bold = true)
            if (m.isNotEmpty()) drawText(c, e.fitMatch, tx, y + dp(46f), 13f, GOLD, true)
            if (tm.isNotEmpty()) drawText(c, tm, tx, y + dp(64f), 12f, GRAY, true)
            val sub = if (isCur) "✓" else e.sub
            if (sub.isNotEmpty()) drawText(c, sub, l + dp(8f), y + dp(44f), 16f, if (isCur) GREEN else GOLD, false)
        }
        if (ddScroll > 0) drawText(c, "▲", (l + r) / 2f, listTop - dp(2f), 11f, GRAY, false)
        if (ddScroll + vis < ddEntries.size) drawText(c, "▼", (l + r) / 2f, bottom - dp(4f), 11f, GRAY, false)
    }

    fun adjust(dir: Int) {
        if (dd > 0) return
        val r = rows[sel]
        (if (dir < 0) r.onLeft else r.onRight)?.invoke()
        invalidate()
    }

    /** يعيد true إذا طُلب إغلاق اللوحة. */
    fun activate(): Boolean {
        if (dd > 0) {
            val e = ddEntries.getOrNull(ddSel)
            if (e != null) {
                if (e.src != null) {
                    app.player.play(e.src)
                    closeDrop()
                } else if (e.group != null) {
                    openGroup(e.group)
                }
            }
            invalidate()
            return false
        }
        val close = rows[sel].onCenter?.invoke() ?: false
        invalidate()
        return close
    }

    // ------------------------------------------------------------ الرسم

    private fun drawText(c: Canvas, s: String, x: Float, y: Float, sizeDp: Float, color: Int, right: Boolean, bold: Boolean = false) {
        text.textSize = dp(sizeDp)
        text.color = solid(color)
        text.isFakeBoldText = bold
        text.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(s, x, y, text)
    }

    private fun drawTextC(c: Canvas, s: String, x: Float, y: Float, sizeDp: Float, color: Int) {
        text.textSize = dp(sizeDp)
        text.color = color
        text.isFakeBoldText = true
        text.textAlign = Paint.Align.CENTER
        c.drawText(s, x, y, text)
    }

    private fun fit(s: String, maxW: Float, sizeDp: Float): String {
        text.textSize = dp(sizeDp)
        if (text.measureText(s) <= maxW) return s
        var lo = 1
        var hi = s.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (text.measureText(s.substring(0, mid) + "…") <= maxW) lo = mid else hi = mid - 1
        }
        return s.substring(0, lo) + "…"
    }

    // ------------------------------------------------------------ أدوات رسم مشتركة

    private val logo: android.graphics.Bitmap? by lazy {
        runCatching { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.app_logo) }.getOrNull()
    }
    private val timeFmt = java.text.SimpleDateFormat("h:mm", Locale.US)
    private val dateFmt = java.text.SimpleDateFormat("EEEE d MMMM", Locale("ar"))

    /** كامل الإعتام (100%): نحوّل كل لون شبه شفاف إلى لون معتم مكافئ، فبعض الريسيفرات تُفسد المزج الشفاف فوق الفيديو. */
    private val solidMode get() = true
    private fun solid(color: Int): Int {
        val a = color ushr 24
        if (!solidMode || a == 255) return color
        val base = 0x0B1424
        val f = a / 255f
        fun ch(sh: Int) = (((color shr sh) and 0xFF) * f + ((base shr sh) and 0xFF) * (1 - f)).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun fillRR(l: Float, t: Float, r: Float, b: Float, rad: Float, color: Int, c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = solid(color)
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, rad, rad, paint)
    }

    private fun strokeRR(l: Float, t: Float, r: Float, b: Float, rad: Float, color: Int, wDp: Float, c: Canvas) {
        paint.style = Paint.Style.STROKE
        paint.shader = null
        paint.strokeWidth = dp(wDp)
        paint.color = solid(color)
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, rad, rad, paint)
    }

    private fun gradRR(l: Float, t: Float, r: Float, b: Float, rad: Float, c0: Int, c1: Int, c: Canvas) {
        paint.style = Paint.Style.FILL
        paint.shader = android.graphics.LinearGradient(l, t, r, b, solid(c0), solid(c1), android.graphics.Shader.TileMode.CLAMP)
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, rad, rad, paint)
        paint.shader = null
    }

    /** بلاطة رقم صغيرة: عنوان + قيمة كبيرة. */
    private fun tile(c: Canvas, l: Float, t: Float, w: Float, h: Float, title: String, value: String, color: Int) {
        fillRR(l, t, l + w, t + h, dp(14f), (color and 0x00FFFFFF) or 0x1F000000, c)
        strokeRR(l, t, l + w, t + h, dp(14f), (color and 0x00FFFFFF) or 0x55000000, 1f, c)
        drawText(c, title, l + w - dp(12f), t + dp(19f), 12f, MUTED, true)
        drawText(c, fit(value, w - dp(20f), 21f), l + w - dp(12f), t + h - dp(12f), 21f, color, true, bold = true)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val pad = dp(22f)

        // ----- الخلفية: تدرّج داكن + توهّج خفيف + خط لوني علوي
        if (solidMode) c.drawColor(0xFF0B1424.toInt()) // نافذة معتمة: املأ كل البكسلات بما فيها الزوايا
        val opA = (app.prefs.panelOpacity * 255 / 100) shl 24
        gradRR(0f, 0f, w, h, dp(24f), opA or 0x0F1B31, opA or 0x070D18, c)
        if (!solidMode) {
            paint.style = Paint.Style.FILL
            paint.shader = android.graphics.RadialGradient(
                w * 0.25f, 0f, w * 0.7f, 0x332EC4B6, 0x002EC4B6, android.graphics.Shader.TileMode.CLAMP,
            )
            rect.set(0f, 0f, w, h)
            c.drawRoundRect(rect, dp(24f), dp(24f), paint)
            paint.shader = null
        }
        strokeRR(dp(0.5f), dp(0.5f), w - dp(0.5f), h - dp(0.5f), dp(24f), 0x40FFFFFF, 1f, c)
        gradRR(dp(40f), 0f, w - dp(40f), dp(3f), dp(2f), 0xFF14574F.toInt(), TEAL, c)

        val p = app.player.ui.value
        val eng = app.autoSync.ui.value
        val info = eng.brain
        val (chipText, chipColor) = chip(eng, info)

        // ----- الرأس: الشعار والاسم (يمين) · الساعة والتاريخ (يسار) · حبّة الحالة (وسط)
        val logoS = dp(46f)
        val hy = dp(16f)
        logo?.let { b ->
            rect.set(w - pad - logoS, hy, w - pad, hy + logoS)
            c.drawBitmap(b, null, rect, paint)
        }
        val nameX = w - pad - logoS - dp(12f)
        drawText(c, "صدى", nameX, hy + dp(26f), 26f, Color.WHITE, true, bold = true)
        drawText(c, "تعليقك العربي، مضبوط مع الصورة", nameX, hy + dp(43f), 12f, MUTED, true)

        val now = java.util.Date()
        val timeStr = timeFmt.format(now)
        drawText(c, timeStr, pad, hy + dp(28f), 28f, Color.WHITE, false, bold = true)
        text.textSize = dp(28f)
        val tw0 = text.measureText(timeStr)
        val pm = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) >= 12
        drawText(c, if (pm) "م" else "ص", pad + tw0 + dp(6f), hy + dp(28f), 14f, TEAL_HI, false, bold = true)
        drawText(c, dateFmt.format(now), pad, hy + dp(45f), 12f, MUTED, false)

        text.textSize = dp(15f)
        val chipW = text.measureText(chipText) + dp(44f)
        val chipL = (w - chipW) / 2f
        fillRR(chipL, hy + dp(6f), chipL + chipW, hy + dp(38f), dp(16f), (chipColor and 0x00FFFFFF) or 0x30000000, c)
        strokeRR(chipL, hy + dp(6f), chipL + chipW, hy + dp(38f), dp(16f), chipColor, 1.5f, c)
        paint.style = Paint.Style.FILL
        paint.color = chipColor
        c.drawCircle(chipL + chipW - dp(16f), hy + dp(22f), dp(4.5f), paint)
        drawText(c, chipText, chipL + chipW - dp(28f), hy + dp(27.5f), 15f, chipColor, true, bold = true)

        val top = hy + dp(60f)
        val menuW = dp(290f)
        val gap = dp(18f)

        // ----- القائمة (اليمين)
        val menuRight = w - pad
        val menuLeft = menuRight - menuW
        val rowGap = dp(3f)
        val rowH = min(dp(31f), (h - dp(34f) - top) / rows.size - rowGap)
        rows.forEachIndexed { i, r ->
            val y = top + i * (rowH + rowGap)
            val rad = dp(12f)
            val vTxt = fit(r.value(), menuW * 0.46f, 14f)
            if (i == sel) {
                gradRR(menuLeft, y, menuRight, y + rowH, rad, 0xFF1F8F86.toInt(), 0xFF2EC4B6.toInt(), c)
                strokeRR(menuLeft, y, menuRight, y + rowH, rad, 0xFFBFF7EE.toInt(), 1.5f, c)
                drawText(c, r.label, menuRight - dp(14f), y + rowH * 0.68f, 16f, 0xFF04211E.toInt(), true, bold = true)
                drawText(c, vTxt, menuLeft + dp(14f), y + rowH * 0.66f, 14f, 0xFF04211E.toInt(), false, bold = true)
            } else {
                fillRR(menuLeft, y, menuRight, y + rowH, rad, 0x14FFFFFF, c)
                drawText(c, r.label, menuRight - dp(14f), y + rowH * 0.68f, 16f, Color.WHITE, true)
                drawText(c, vTxt, menuLeft + dp(14f), y + rowH * 0.66f, 14f, TEAL_HI, false)
            }
        }

        if (dd > 0) drawDropdown(c, menuLeft, menuRight, top, h)

        // ----- التفاصيل (اليسار)
        val detLeft = pad
        val detRight = menuLeft - gap
        val detW = detRight - detLeft
        var y = top

        // العدّاد الدائري (نسخة عدّاد ملخص الزاوية) على اليسار، والشعار والاسم على اليمين
        val (clkSec0, clkDone) = app.autoSync.syncClock()
        val clkActive = eng.enabled || clkDone
        val clkSec = if (clkActive) clkSec0 else 0L
        val ringS = dp(58f)
        val rcx = detLeft + ringS / 2f
        val rcy = y + ringS / 2f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(5f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = solid(0x26FFFFFF.toInt())
        rect.set(rcx - ringS / 2f + dp(4f), rcy - ringS / 2f + dp(4f), rcx + ringS / 2f - dp(4f), rcy + ringS / 2f - dp(4f))
        c.drawArc(rect, 0f, 360f, false, paint)
        paint.color = if (clkDone) GREEN else chipColor
        if (clkActive) c.drawArc(rect, -90f, if (clkDone) 360f else (clkSec % 60) / 60f * 360f, false, paint)
        paint.strokeCap = Paint.Cap.BUTT
        drawTextC(c, if (clkDone) "✓" else if (clkActive) "$clkSec" else "—", rcx, rcy + dp(5f), 17f, if (clkDone) GREEN else Color.WHITE)
        drawTextC(c, if (clkDone) "$clkSec ث" else if (clkActive) "ثانية" else "متوقف", rcx, rcy + dp(19f), 10f, MUTED)

        val prog = ProgramInfo.textFor(p.source?.name)
        val titleW = detW - ringS - dp(16f) - dp(58f)
        val nameStr = p.source?.name ?: "لم تختر مصدرًا"
        SourceLogos.draw(c, nameStr, detRight - dp(26f), y + dp(29f), dp(52f))
        val tr = detRight - dp(64f)
        drawText(c, fit(nameStr, titleW, 21f), tr, y + dp(24f), 21f, Color.WHITE, true, bold = true)
        if (prog.isNotEmpty()) drawText(c, fit(prog, titleW, 14f), tr, y + dp(42f), 14f, GOLD, true)
        drawText(c, fit(info.text, titleW, 13f), tr, y + dp(if (prog.isNotEmpty()) 58f else 44f), 13f, chipColor, true)
        y += dp(66f)

        // ثلاث بلاطات: الفرق · صوتك · الصورة
        val tw = (detW - dp(16f)) / 3f
        val th = dp(58f)
        val offText = info.offsetMs?.let { fmtSec(it) } ?: "—"
        val pend = app.autoSync.pendingVideoMs
        val vms = if (pend >= 0) pend else app.prefs.videoDelayMs
        tile(c, detRight - tw, y, tw, th, "الفرق المقاس", offText, if (info.offsetMs != null && kotlin.math.abs(info.offsetMs!!) < 150) GREEN else Color.WHITE)
        tile(c, detRight - 2 * tw - dp(8f), y, tw, th, "تأخير صوتك", fmtDelay(p.delayMs), GOLD)
        tile(c, detRight - 3 * tw - dp(16f), y, tw, th, "تأخير الصورة", String.format(Locale.US, "%.1f ث", vms / 1000.0), TEAL_HI)
        y += th + dp(10f)

        // بطاقة الموجتين
        val cardH = dp(132f)
        fillRR(detLeft, y, detRight, y + cardH, dp(14f), 0x14FFFFFF, c)
        strokeRR(detLeft, y, detRight, y + cardH, dp(14f), 0x22FFFFFF, 1f, c)
        drawWave(c, "القناة", app.autoSync.chanEnv, detLeft, y + dp(4f), detW, dp(62f), 0xFF8EC5FF.toInt())
        drawWave(c, "صوتك", app.player.refEnvelope, detLeft, y + dp(68f), detW, dp(62f), GOLD)
        y += cardH + dp(10f)

        // خطوات المزامنة
        val stepNames = arrayOf("استماع", "مطابقة", "تطبيق", "متزامن")
        val cur = when {
            !eng.enabled -> -1
            info.phase == SyncBrain.Phase.LOCKED -> 3
            info.phase == SyncBrain.Phase.APPLYING -> 2
            info.phase == SyncBrain.Phase.SEARCHING -> 1
            else -> 0
        }
        val sw = (detW - dp(18f)) / 4f
        for (k in 0 until 4) {
            val xr = detRight - k * (sw + dp(6f))
            val on = k <= cur
            fillRR(xr - sw, y, xr, y + dp(5f), dp(3f), if (on) chipColor else 0x26FFFFFF, c)
            drawText(c, stepNames[k], xr, y + dp(21f), 12f, if (k == cur) Color.WHITE else MUTED, true, bold = k == cur)
        }
        y += dp(32f)

        // سطور صغيرة
        drawText(c, fit("الالتقاط: ${eng.capture}", detW, 12f), detRight, y + dp(10f), 12f, if (eng.capturing) MUTED else RED, true)
        y += dp(17f)
        drawText(c, fit("الريسيفر: ${eng.control}", detW, 12f), detRight, y + dp(10f), 12f, MUTED, true)
        y += dp(17f)
        if (eng.lastAction.isNotEmpty()) {
            drawText(c, fit("آخر إجراء: ${eng.lastAction}", detW, 12f), detRight, y + dp(10f), 12f, MUTED, true)
        }

        // شريط تلميحات الأزرار
        fillRR(pad, h - dp(30f), w - pad, h - dp(10f), dp(10f), 0x10FFFFFF, c)
        text.textSize = dp(12f)
        text.color = 0xB3FFFFFF.toInt()
        text.isFakeBoldText = false
        text.textAlign = Paint.Align.CENTER
        c.drawText(
            if (dd > 0) "▲ ▼ تنقل      OK اختيار      رجوع للخلف" else "◂ ▸ تغيير      OK تنفيذ      رجوع إغلاق",
            w / 2f, h - dp(16f), text,
        )
    }

    private fun chip(eng: EngineUi, info: SyncBrain.Info): Pair<String, Int> = when {
        !eng.enabled -> "المزامنة متوقفة" to GRAY
        info.chanSilent || info.extSilent -> "لا صوت" to RED
        info.phase == SyncBrain.Phase.LOCKED -> "متزامن ✓" to GREEN
        info.phase == SyncBrain.Phase.APPLYING -> "يطبّق…" to GOLD
        info.phase == SyncBrain.Phase.SEARCHING -> "يطابق…" to GOLD
        else -> "يستمع…" to GOLD
    }

    /** يرسم موجة آخر [WAVE_SECONDS] ثوانٍ (الأحدث على اليمين). يعيد المستوى الأقصى المرسوم. */
    private fun drawWave(
        c: Canvas, label: String, store: EnvelopeStore,
        left: Float, top: Float, width: Float, height: Float, color: Int,
    ): Float {
        val per = EnvelopeStore.BUCKETS_PER_SEC
        val n = WAVE_SECONDS * per
        val end = System.nanoTime()
        val raw = store.slice(end - n * EnvelopeStore.BUCKET_NS, n)
        val cols = FloatArray(WAVE_COLS)
        val step = n / WAVE_COLS
        var peak = 0f
        for (i in 0 until WAVE_COLS) {
            var m = 0f
            for (k in 0 until step) m = max(m, raw[i * step + k])
            val v = ln(1f + m) / ln(1f + 12000f)
            cols[i] = min(1f, v)
            peak = max(peak, m)
        }
        drawText(c, label, left + width - dp(12f), top + dp(14f), 12f, color, true)
        val x0 = left + dp(12f)
        val x1 = left + width - dp(12f)
        val bw = (x1 - x0) / WAVE_COLS
        val mid = top + dp(14f) + (height - dp(14f)) / 2f
        val half = (height - dp(14f)) / 2f
        paint.style = Paint.Style.FILL
        paint.color = color
        for (i in 0 until WAVE_COLS) {
            val a = max(dp(1f), cols[i] * half)
            // الأقدم يسارًا والأحدث يمينًا (محور زمن عادي)
            val x = x0 + i * bw
            rect.set(x + bw * 0.2f, mid - a, x + bw * 0.8f, mid + a)
            c.drawRoundRect(rect, bw * 0.3f, bw * 0.3f, paint)
        }
        // خط أساس
        paint.color = solid(0x22FFFFFF.toInt())
        rect.set(x0, mid - dp(0.5f), x1, mid + dp(0.5f))
        c.drawRect(rect, paint)
        return peak
    }
}
