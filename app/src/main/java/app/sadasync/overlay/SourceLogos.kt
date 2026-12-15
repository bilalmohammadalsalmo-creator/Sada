package app.sadasync.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.Dp

/** شعار لكل صوتية حسب اسمها: ثعلب (فوكس)، أنيس، القرآن، كرة، راديو، أو مكبّر بلون ثابت للاسم. يُرسم بالكود بلا صور. */
object SourceLogos {

    enum class Kind { FOX, ANIS, QURAN, SPORT, RADIO, DEFAULT }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()

    private fun norm(s: String) = s.lowercase()
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي').replace("ً", "").replace("ٌ", "").replace("ٍ", "")
        .replace("َ", "").replace("ُ", "").replace("ِ", "").replace("ّ", "").replace("ْ", "")

    fun kindOf(name: String): Kind {
        val n = norm(name)
        return when {
            n.contains("fox") || n.contains("فوكس") -> Kind.FOX
            n.contains("anis") || n.contains("انيس") -> Kind.ANIS
            n.contains("quran") || n.contains("qur'an") || n.contains("قران") || n.contains("تلاوه") || n.contains("ترتيل") -> Kind.QURAN
            n.contains("bein") || n.contains("sport") || n.contains("كره") || n.contains("رياض") || n.contains("مباراه") || n.contains("دوري") -> Kind.SPORT
            n.contains("radio") || n.contains("راديو") || n.contains("اذاعه") || n.contains(" fm") || n.endsWith("fm") -> Kind.RADIO
            else -> Kind.DEFAULT
        }
    }

    private val foxBmp: android.graphics.Bitmap? by lazy {
        runCatching { android.graphics.BitmapFactory.decodeResource(app.sadasync.App.instance.resources, app.sadasync.R.drawable.logo_fox) }.getOrNull()
    }
    private val anisBmp: android.graphics.Bitmap? by lazy {
        runCatching { android.graphics.BitmapFactory.decodeResource(app.sadasync.App.instance.resources, app.sadasync.R.drawable.logo_anis) }.getOrNull()
    }

    private fun bmp(c: Canvas, b: android.graphics.Bitmap, cx: Float, cy: Float, s: Float) {
        p.shader = null
        p.isFilterBitmap = true
        rect.set(cx - s / 2f, cy - s / 2f, cx + s / 2f, cy + s / 2f)
        c.drawBitmap(b, null, rect, p)
    }

    private val palette = intArrayOf(
        0xFF6C4DFF.toInt(), 0xFF0EA5A5.toInt(), 0xFFE0568C.toInt(), 0xFF3B82F6.toInt(),
        0xFFE08A1E.toInt(), 0xFF22A06B.toInt(), 0xFF8B5CF6.toInt(), 0xFFD9534F.toInt(),
    )

    private fun poly(c: Canvas, cx: Float, cy: Float, r: Float, color: Int, vararg pts: Float) {
        path.reset()
        var i = 0
        while (i < pts.size) {
            val x = cx + pts[i] * r
            val y = cy + pts[i + 1] * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            i += 2
        }
        path.close()
        p.style = Paint.Style.FILL
        p.color = color
        c.drawPath(path, p)
    }

    private fun disc(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
        c.drawCircle(cx, cy, r, p)
    }

    /** يرسم الشعار داخل مربع طول ضلعه [s] مركزه (cx, cy). */
    fun draw(c: Canvas, name: String, cx: Float, cy: Float, s: Float) {
        p.shader = null
        p.typeface = Typeface.DEFAULT_BOLD
        val r = s / 2f
        when (kindOf(name)) {
            Kind.FOX -> if (foxBmp != null) bmp(c, foxBmp!!, cx, cy, s) else {
                disc(c, cx, cy, r, Color.WHITE)
                val k = r * 0.78f
                // الأذنان والوجه البرتقالي
                poly(c, cx, cy + k * 0.05f, k, 0xFFFF7A1A.toInt(),
                    -0.98f, -0.92f, -0.42f, -0.34f, 0.42f, -0.34f, 0.98f, -0.92f, 0.9f, 0.1f, 0f, 0.95f, -0.9f, 0.1f)
                // الخدّان الأبيضان
                poly(c, cx, cy + k * 0.05f, k, 0xFFFFF1E2.toInt(), -0.9f, 0.1f, 0f, 0.95f, 0.9f, 0.1f, 0.42f, 0.12f, 0f, 0.38f, -0.42f, 0.12f)
                // داخل الأذنين
                poly(c, cx, cy + k * 0.05f, k, 0xFF7A2E08.toInt(), -0.8f, -0.74f, -0.52f, -0.42f, -0.62f, -0.42f)
                poly(c, cx, cy + k * 0.05f, k, 0xFF7A2E08.toInt(), 0.8f, -0.74f, 0.52f, -0.42f, 0.62f, -0.42f)
                disc(c, cx - k * 0.38f, cy - k * 0.02f, k * 0.09f, 0xFF2B1204.toInt())
                disc(c, cx + k * 0.38f, cy - k * 0.02f, k * 0.09f, 0xFF2B1204.toInt())
                disc(c, cx, cy + k * 0.86f, k * 0.11f, 0xFF2B1204.toInt())
            }
            Kind.ANIS -> if (anisBmp != null) bmp(c, anisBmp!!, cx, cy, s) else {
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                rect.set(cx - r, cy - r, cx + r, cy + r)
                c.drawRoundRect(rect, r * 0.32f, r * 0.32f, p)
                p.color = 0xFF2F6BFF.toInt()
                p.textAlign = Paint.Align.CENTER
                p.textSize = s * 0.34f
                c.drawText("أنيس", cx, cy - s * 0.02f, p)
                // علامة الصوت: ثلاث أقواس
                p.style = Paint.Style.STROKE
                p.strokeCap = Paint.Cap.ROUND
                p.strokeWidth = s * 0.055f
                for (i in 1..3) {
                    val rr = s * 0.09f * i
                    rect.set(cx - rr, cy + s * 0.12f - rr, cx + rr, cy + s * 0.12f + rr)
                    c.drawArc(rect, 215f, 110f, false, p)
                }
                disc(c, cx, cy + s * 0.2f, s * 0.04f, 0xFF2F6BFF.toInt())
            }
            Kind.QURAN -> {
                disc(c, cx, cy, r, 0xFF16855A.toInt())
                val k = r * 0.62f
                // كتاب مفتوح
                poly(c, cx, cy + k * 0.25f, k, Color.WHITE, -1f, -0.35f, -0.06f, -0.15f, -0.06f, 0.75f, -1f, 0.55f)
                poly(c, cx, cy + k * 0.25f, k, Color.WHITE, 1f, -0.35f, 0.06f, -0.15f, 0.06f, 0.75f, 1f, 0.55f)
                // هلال صغير
                disc(c, cx, cy - k * 0.72f, k * 0.28f, 0xFFF5C84B.toInt())
                disc(c, cx + k * 0.13f, cy - k * 0.78f, k * 0.24f, 0xFF16855A.toInt())
            }
            Kind.SPORT -> {
                disc(c, cx, cy, r, 0xFF1F7A3F.toInt())
                disc(c, cx, cy, r * 0.66f, Color.WHITE)
                val k = r * 0.66f
                poly(c, cx, cy, k, 0xFF1B1B1B.toInt(), 0f, -0.42f, 0.4f, -0.13f, 0.25f, 0.34f, -0.25f, 0.34f, -0.4f, -0.13f)
            }
            Kind.RADIO -> {
                disc(c, cx, cy, r, 0xFF6C4DFF.toInt())
                p.style = Paint.Style.FILL
                p.color = Color.WHITE
                rect.set(cx - r * 0.2f, cy - r * 0.55f, cx + r * 0.2f, cy + r * 0.12f)
                c.drawRoundRect(rect, r * 0.2f, r * 0.2f, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = r * 0.11f
                p.strokeCap = Paint.Cap.ROUND
                rect.set(cx - r * 0.38f, cy - r * 0.38f, cx + r * 0.38f, cy + r * 0.32f)
                c.drawArc(rect, 20f, 140f, false, p)
                c.drawLine(cx, cy + r * 0.34f, cx, cy + r * 0.6f, p)
                c.drawLine(cx - r * 0.24f, cy + r * 0.6f, cx + r * 0.24f, cy + r * 0.6f, p)
            }
            Kind.DEFAULT -> {
                val col = palette[(norm(name).hashCode() and 0x7fffffff) % palette.size]
                disc(c, cx, cy, r, col)
                val k = r * 0.5f
                poly(c, cx - k * 0.2f, cy, k, Color.WHITE, -1f, -0.35f, -0.4f, -0.35f, 0.3f, -0.9f, 0.3f, 0.9f, -0.4f, 0.35f, -1f, 0.35f)
                p.style = Paint.Style.STROKE
                p.strokeCap = Paint.Cap.ROUND
                p.strokeWidth = r * 0.1f
                p.color = Color.WHITE
                for (i in 1..2) {
                    val rr = k * 0.55f * i
                    rect.set(cx + k * 0.3f - rr, cy - rr, cx + k * 0.3f + rr, cy + rr)
                    c.drawArc(rect, -45f, 90f, false, p)
                }
            }
        }
        p.style = Paint.Style.FILL
    }
}

/** الشعار كعنصر Compose (للمكتبة). */
@Composable
fun SourceLogo(name: String, size: Dp) {
    ComposeCanvas(Modifier.size(size)) {
        drawIntoCanvas { SourceLogos.draw(it.nativeCanvas, name, this.size.width / 2f, this.size.height / 2f, this.size.width) }
    }
}
