package app.sadasync.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import app.sadasync.guide.GuideChannel
import app.sadasync.guide.GuideMatch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * قائمة القنوات الناقلة لمباراة، تُعرض فوق صورة الريسيفر في نافذة مستقلة عن اللوحة العائمة.
 * بطاقة في الوسط: العنوان والوقت والبطولة فوق، وتحتها عمودان للقنوات بينهما خط. الأسهم تمرّر والرجوع/موافق يغلقان.
 */
class ChannelsOverlayView(ctx: Context, private val match: GuideMatch) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    private val scrim = Paint().apply { color = 0xB3050A18.toInt() }
    private val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF20B1424.toInt() }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2A3A5E.toInt(); style = Paint.Style.STROKE; strokeWidth = 2 * d }
    private val line = Paint().apply { color = 0xFF2A3A5E.toInt(); strokeWidth = 2 * d }
    private val box = RectF()

    private fun tp(size: Float, color: Int, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * sp
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private val titleP = tp(26f, 0xFFEAF0FA.toInt(), true)
    private val subP = tp(17f, 0xFF8FA3C7.toInt(), false)
    private val nameP = tp(19f, 0xFFFFFFFF.toInt(), true)
    private val sigP = tp(16f, 0xFF33DDC0.toInt(), false)
    private val hintP = tp(15f, 0xFF8FA3C7.toInt(), false)

    private var scroll = 0f
    private var contentH = 0f
    private var viewH = 0f

    var onClose: (() -> Unit)? = null

    fun scrollBy(dir: Int) {
        val max = (contentH - viewH).coerceAtLeast(0f)
        scroll = (scroll + dir * 120 * d).coerceIn(0f, max)
        invalidate()
    }

    private fun layout(text: String, p: TextPaint, w: Int, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, p, w.coerceAtLeast(10))
            .setAlignment(align)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setLineSpacing(0f, 1.05f).build()

    private fun hm(ms: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(ms))

    private fun chText(ch: GuideChannel): Pair<String, String> {
        val head = listOf(ch.name, ch.commentator).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val title = listOf(head, ch.country).filter { it.isNotEmpty() }.joinToString("   ")
        return title to ch.signals.joinToString("\n")
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        c.drawRect(0f, 0f, w, h, scrim)

        val cw = w * 0.82f
        val ch = h * 0.84f
        val left = (w - cw) / 2f
        val top = (h - ch) / 2f
        box.set(left, top, left + cw, top + ch)
        c.drawRoundRect(box, 22 * d, 22 * d, card)
        c.drawRoundRect(box, 22 * d, 22 * d, edge)

        val pad = 26 * d
        val inner = (cw - pad * 2).toInt()
        var y = top + pad

        // الرأس
        val head = layout(match.home + "  ×  " + match.away, titleP, inner, Layout.Alignment.ALIGN_CENTER)
        c.save(); c.translate(left + pad, y); head.draw(c); c.restore()
        y += head.height + 4 * d
        val meta = listOf(hm(match.startMs) + (if (match.endMs > 0) " - " + hm(match.endMs) else ""), match.league)
            .filter { it.isNotEmpty() }.joinToString("   ·   ")
        val sub = layout(meta, subP, inner, Layout.Alignment.ALIGN_CENTER)
        c.save(); c.translate(left + pad, y); sub.draw(c); c.restore()
        y += sub.height + 14 * d
        c.drawLine(left + pad, y, left + cw - pad, y, line)
        y += 14 * d

        // الأسفل: تلميح
        val hint = layout("↑ ↓ للتمرير      رجوع أو موافق للإغلاق", hintP, inner, Layout.Alignment.ALIGN_CENTER)
        val hintTop = top + ch - pad - hint.height
        c.save(); c.translate(left + pad, hintTop); hint.draw(c); c.restore()

        // الأعمدة: الأول على اليمين (واجهة عربية)
        val areaTop = y
        val areaBottom = hintTop - 12 * d
        viewH = areaBottom - areaTop
        val gap = 26 * d
        val colW = ((inner - gap) / 2).toInt()
        val list = match.channels
        val half = (list.size + 1) / 2
        val cols = listOf(list.take(half), list.drop(half))

        c.save()
        c.clipRect(left + pad, areaTop, left + cw - pad, areaBottom)
        var maxH = 0f
        cols.forEachIndexed { i, items ->
            val x = if (i == 0) left + pad + colW + gap else left + pad
            var cy = areaTop - scroll
            for (item in items) {
                val (t, s) = chText(item)
                if (t.isNotEmpty()) {
                    val l = layout(t, nameP, colW)
                    c.save(); c.translate(x, cy); l.draw(c); c.restore()
                    cy += l.height
                }
                if (s.isNotEmpty()) {
                    val l = layout(s, sigP, colW)
                    c.save(); c.translate(x, cy); l.draw(c); c.restore()
                    cy += l.height
                }
                cy += 14 * d
            }
            maxH = maxOf(maxH, cy - (areaTop - scroll))
        }
        // الخط الفاصل بين العمودين
        val mid = left + pad + colW + gap / 2
        c.drawLine(mid, areaTop, mid, areaBottom, line)
        c.restore()
        contentH = maxH
        if (list.isEmpty()) {
            val l = layout("لا توجد قنوات ناقلة معروفة لهذه المباراة", subP, inner, Layout.Alignment.ALIGN_CENTER)
            c.save(); c.translate(left + pad, areaTop + 20 * d); l.draw(c); c.restore()
        }
    }
}
