package app.sadasync.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import app.sadasync.util.AppLog

/** نص الترجمة أسفل الشاشة: أبيض بحد أسود فوق خلفية شفافة جزئيًا. */
class SubtitleView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 30f * resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT_BOLD
    }
    private val bg = Paint().apply { color = 0x99000000.toInt() }
    private var layout: StaticLayout? = null
    private val box = RectF()
    var text: String = ""
        set(v) { if (v != field) { field = v; layout = null; invalidate() } }

    override fun onDraw(c: Canvas) {
        if (text.isEmpty()) return
        val w = (width * 0.8f).toInt()
        val l = layout ?: StaticLayout.Builder.obtain(text, 0, text.length, paint, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setLineSpacing(0f, 1.05f).build().also { layout = it }
        val x = (width - w) / 2f
        val y = height - l.height - 16 * d
        box.set(x - 14 * d, y - 6 * d, x + w + 14 * d, y + l.height + 6 * d)
        c.drawRoundRect(box, 10 * d, 10 * d, bg)
        c.save()
        c.translate(x, y)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f * d
        paint.color = Color.BLACK
        l.draw(c)
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        l.draw(c)
        c.restore()
    }
}

/** يضيف/يزيل نافذة الترجمة عبر خدمة الوصول (بلا إذن SYSTEM_ALERT_WINDOW). */
class SubtitleOverlay(private val ctx: Context, private val wm: WindowManager) {
    private val h = Handler(Looper.getMainLooper())
    private var view: SubtitleView? = null

    fun show(text: String) {
        h.post {
            if (text.isEmpty()) { view?.text = ""; return@post }
            val v = view ?: SubtitleView(ctx).also {
                val d = ctx.resources.displayMetrics.density
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT, (260 * d).toInt(),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = (24 * d).toInt() }
                try { wm.addView(it, lp); view = it } catch (e: Exception) { AppLog.d("subtitle addView failed: $e"); return@post }
            }
            v.text = text
        }
    }

    fun destroy() {
        h.post {
            view?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            view = null
        }
    }
}
