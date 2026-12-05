package app.sadasync.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

/** ملخص صغير في زاوية الشاشة: اسم الصوتية وتأخير الصورة وتأخير الصوت، ويلوَّن ما تغيّر آخرًا. */
class StatusBadge(ctx: Context) : View(ctx) {

    companion object {
        const val W_DP = 340
        const val H_DP = 84
        private const val BG = 0xCC0B1230.toInt()
        private const val GOLD = 0xFFFFB020.toInt()
        private const val WHITE = 0xFFE8ECF4.toInt()
        private const val DIM = 0xFF8A8F98.toInt()
    }

    var name = ""
    var videoSec = ""
    var audioSec = ""
    /** 1 = الصورة هي الأحدث تغيّرًا، 2 = الصوت. */
    var lastChanged = 0

    var clockSec = 0L
    var done = false

    fun update(name: String, video: String, audio: String, last: Int, sec: Long, done: Boolean) {
        if (name == this.name && video == videoSec && audio == audioSec && last == lastChanged &&
            sec == clockSec && done == this.done
        ) return
        this.name = name; videoSec = video; audioSec = audio; lastChanged = last
        clockSec = sec; this.done = done
        invalidate()
    }

    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension((W_DP * d).toInt(), (H_DP * d).toInt())
    }

    override fun onDraw(c: Canvas) {
        p.style = Paint.Style.FILL
        p.color = BG
        r.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawRoundRect(r, 14 * d, 14 * d, p)
        p.typeface = Typeface.DEFAULT_BOLD
        p.textAlign = Paint.Align.LEFT
        p.textSize = 14 * d
        p.color = WHITE
        c.drawText(name.take(26), 12 * d, 24 * d, p)
        p.typeface = Typeface.DEFAULT
        p.textSize = 15 * d
        p.color = if (lastChanged == 1) GOLD else DIM
        c.drawText("Video delay  $videoSec", 12 * d, 48 * d, p)
        p.color = if (lastChanged == 2) GOLD else DIM
        c.drawText("Audio delay  $audioSec", 12 * d, 71 * d, p)
        // عدّاد ثواني المزامنة بجانب الصورة، وحالة التمام بجانب الصوت
        p.textAlign = Paint.Align.RIGHT
        p.typeface = Typeface.DEFAULT_BOLD
        p.color = if (done) 0xFF5BD97B.toInt() else WHITE
        val num = "$clockSec"
        c.drawText(num, width - 12 * d, 48 * d, p)
        val nw = p.measureText(num)
        p.color = if (done) 0xFF5BD97B.toInt() else GOLD
        c.drawText(if (done) "تمت المزامنة ✓" else "جاري المزامنة", width - 12 * d - nw - 8 * d, 48 * d, p)
    }
}
