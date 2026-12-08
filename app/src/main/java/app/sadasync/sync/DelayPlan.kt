package app.sadasync.sync

/**
 * يقرر كيف يُنفَّذ الفرق المقاس عندما نتحكم بتأخير الصورة في الريسيفر بقيمة مطلقة: بتغيير تأخير الصورة
 * أو تأخير صوتنا. منطق صرف بلا أندرويد.
 *
 * [videoMs] آخر قيمة ضبطها التطبيق. لا نثق بها ([trusted] = false) بعد تغيير القناة أو إعادة التشغيل، لأن
 * الريسيفر قد يكون صفّرها؛ جمع الفرق الجديد على رقم قديم يؤخّر الصورة أكثر من اللازم. لذلك:
 *  - رقم غير موثوق: نحسب من الصفر، فأسوأ حالة أن ينقص التأخير ويكمله القياس التالي.
 *  - ظهر أن الصورة تأخرت أكثر من اللازم: ننقص تأخيرها بدل أن نؤخّر صوتنا بالمقدار نفسه.
 */
object DelayPlan {
    const val STEP_MS = 500
    const val MAX_VIDEO_MS = 60_000

    /** سبق أصغر من هذا نعالجه بتأخير صوتنا الدقيق. */
    private const val REDUCE_MIN_MS = 1_500

    /** سبق كبير ولدينا رقم قديم غير موثوق: الأرجح أنه تأخير باقٍ في الريسيفر، فنصفّره ونقيس من جديد. */
    private const val LEFTOVER_MIN_MS = 3_000

    /** هامش نتركه سالبًا بعد الإنقاص ليكمله تأخير صوتنا بدقة. */
    private const val KEEP_MS = 400

    sealed interface Step {
        data class Audio(val audioMs: Int) : Step
        data class Video(val videoMs: Int, val audioMs: Int) : Step
        object Limit : Step
    }

    /**
     * صوتنا متأخر عن القناة بمقدار [offsetMs]؛ [paddedMs] هو الفرق مع التجاوز المقصود، و[audioMs] تأخير
     * صوتنا الحالي.
     */
    fun late(offsetMs: Int, paddedMs: Int, audioMs: Int, videoMs: Int, trusted: Boolean): Step {
        if (audioMs >= offsetMs) return Step.Audio(audioMs - offsetMs)
        val base = if (trusted) videoMs else 0
        // تأخير صوتنا الحالي يُلغى ويُحسب من الفرق
        val add = paddedMs - maxOf(audioMs, 0)
        val total = (roundUp(base + add)).coerceAtMost(MAX_VIDEO_MS)
        if (total <= base) return Step.Limit
        // بعد التأخير سيسبق صوتنا القناة بالتجاوز المقصود وفرق التقريب: نعوّضه بتأخير صوتنا فورًا بدل
        // انتظار قياس كامل ثم تعديل ثم قياس ثانٍ. إن أخطأ الريسيفر في الثواني يلتقطه قياس التحقق.
        val ahead = ((total - base) - (offsetMs - maxOf(audioMs, 0))).coerceAtLeast(0)
        return Step.Video(total, minOf(audioMs, 0) + ahead)
    }

    /** صوتنا يسبق القناة بمقدار [aheadMs]. */
    fun early(aheadMs: Int, audioMs: Int, videoMs: Int, trusted: Boolean): Step {
        if (videoMs > 0) {
            if (trusted && aheadMs >= REDUCE_MIN_MS) {
                val reduce = minOf(videoMs, (aheadMs - KEEP_MS) / STEP_MS * STEP_MS)
                if (reduce >= 2 * STEP_MS) return Step.Video(videoMs - reduce, audioMs + (aheadMs - reduce).coerceAtLeast(0))
            }
            if (!trusted && aheadMs >= LEFTOVER_MIN_MS) return Step.Video(0, audioMs)
        }
        return Step.Audio(audioMs + aheadMs)
    }

    fun roundUp(ms: Int) = (ms + STEP_MS - 1) / STEP_MS * STEP_MS
}
