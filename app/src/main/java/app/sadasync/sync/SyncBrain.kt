package app.sadasync.sync

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * "دماغ" المزامنة التلقائية. منطق صرف (بلا أندرويد): يُغذّى بموجتي الصوت (القناة وصوتنا) ويقرر ماذا يُفعل.
 *
 * التعريف: offset = تأخر صوتنا الخارجي عن صوت القناة كما نسمعهما.
 *  - offset موجب → نؤخّر الصورة (أو نقلّل تأخير صوتنا إن كان مؤخَّرًا).
 *  - offset سالب → نؤخّر صوتنا بمقدار |offset|.
 *
 * كل بضع ثوانٍ يقارن آخر [Config.windowSec] ثوانٍ من كل مصدر بتاريخ المصدر الآخر ([AudioMatcher])،
 * فيجد الفرق بالاتجاهين. ضد المطابقات الكاذبة (تأخير الصورة بلا سبب أسوأ من عدم المزامنة): لا ننفّذ
 * إلا إذا تكرر الفرق نفسه في قياسين متتاليين وأحدهما واضح جدًا، أو في ثلاثة قياسات متتالية.
 */
class SyncBrain(var cfg: Config = Config()) {

    data class Config(
        /** نافذة قصيرة للسرعة، وإن لم تكفِ بعد [quickChecks] قياسات نرجع للنافذة الطويلة [windowSec]. */
        val quickWindowSec: Int = 5,
        val quickChecks: Int = 3,
        val windowSec: Int = 10,
        /** قمة بهذا الوضوح تكفي وحدها لتعديل تأخير صوتنا (تعديل رخيص وسهل التراجع)، لا لتأخير الصورة. */
        val sureZ: Float = 18f,
        /** قياس واحد بهذا الوضوح يكفي حتى لفرق موجب كبير (تأخير الصورة): نربح ثواني التأكيد. بعد التنفيذ يتحقق قياس لاحق. */
        val bigSureZ: Float = 20f,
        /** بعد أي تعديل (صورة أو صوت) تكون البقية صغيرة: أول قياسين بنافذة أقصر نربح بها ثواني انتظار تعبئة النافذة. */
        val postShiftWindowSec: Int = 3,
        val postShiftChecks: Int = 2,
        /** أقصى تأخر لصوتنا عن القناة، وأقصى سبق له. */
        val maxPosSec: Int = 60,
        val maxNegSec: Int = 30,
        /** نترك آخر لحظات خارج القياس حتى يكتمل وصول الصوت. */
        val marginMs: Int = 600,
        /** فرق أصغر من هذا = متزامن. */
        val toleranceMs: Int = 5,
        val maxVideoShiftMs: Int = 60_000,
        val maxAudioShiftMs: Int = 30_000,
        /**
         * نُطيل تأخير الصورة عمدًا بهذا المقدار، فتصبح بقية الفرق سالبة (صوتك يسبق)، فنعالجها بتأخير صوتك الدقيق
         * بدل الاعتماد على دقة أزرار الريسيفر.
         */
        val videoOvershootMs: Int = 400,
        /** وضوح القمة: الواضحة جدًا، وأدنى وضوح يُعتد به. */
        val strongZ: Float = 11f,
        val weakZ: Float = 7f,
        val searchEveryMs: Long = 1_500,
        /** معايرة يدوية (ms) تُضاف إلى الفرق المقاس. */
        val calibMs: Int = 0,
        val cooldownAfterFailMs: Long = 30_000,
    )

    enum class Phase { WAITING, SEARCHING, APPLYING, LOCKED }

    sealed interface Action {
        /** [ms] مقدار تأخير الصورة المقترح (يشمل تجاوزًا مقصودًا)، و[rawOffsetMs] الفرق المقاس الفعلي. */
        data class DelayVideo(val ms: Int, val rawOffsetMs: Int) : Action
        data class DelayAudio(val ms: Int) : Action
    }

    data class Info(
        val phase: Phase = Phase.WAITING,
        val text: String = "",
        val offsetMs: Int? = null,
        val score: Float = 0f,
        val z: Float = 0f,
        val rangeSec: Int = 0,
        /** أفضل فرق مرشّح حاليًا (حتى لو لم تكتمل الثقة)، للتشخيص. */
        val peakLagMs: Int? = null,
        val checks: Int = 0,
        val chanSilent: Boolean = false,
        val extSilent: Boolean = false,
    )

    @Volatile
    var info: Info = Info(text = "متوقف")
        private set

    /** تأخر خرج صوتنا (من معالج الصوت حتى يسمعه التقاط Echo)، تقيسه المعايرة التلقائية. */
    @Volatile
    var latencyMs: Int = 0

    private val notStarted = Long.MAX_VALUE / 4
    private var chanValidFrom = notStarted
    private var extValidFrom = notStarted
    private var lastCheckNs: Long? = null
    private var cooldownUntil = Long.MIN_VALUE / 4

    /** يزيد مع كل حدث خارجي، فيُهمل أي قياس بدأ قبله. */
    private var generation = 0
    private var checks = 0
    private var candidate: Int? = null
    private var streak = 0
    private var strongHits = 0
    private var misses = 0

    /** عدد القياسات القادمة التي تستعمل النافذة القصيرة بعد تعديل. */
    private var shortLeft = 0

    private fun set(
        p: Phase,
        text: String,
        offset: Int? = info.offsetMs,
        z: Float = info.z,
        range: Int = info.rangeSec,
        chanSilent: Boolean = false,
        extSilent: Boolean = false,
        peak: Int? = info.peakLagMs,
    ) {
        info = Info(p, text, offset, min(1f, z / cfg.strongZ), z, range, peak, checks, chanSilent, extSilent)
    }

    /** تسامح التزامن: صارم (5 م.ث) في أول ضبط، ثم أوسع حتى لا نطارد ضجيج القياس. */
    private var settledOnce = false
    private var fineCorrected = false
    private fun tol() = if (settledOnce) 40 else if (fineCorrected) 30 else cfg.toleranceMs

    private fun clearCandidate() {
        candidate = null
        streak = 0
        strongHits = 0
        misses = 0
    }

    private fun clearEvidence() {
        generation++
        checks = 0
        clearCandidate()
    }

    // ------------------------------------------------------------ أحداث من الخارج

    /** بداية جديدة كاملة (تشغيل المزامنة، أو إعادة مزامنة يدوية). */
    @Synchronized
    fun reset(nowNs: Long) {
        chanValidFrom = nowNs
        extValidFrom = nowNs
        settledOnce = false
        fineCorrected = false
        shortLeft = 0
        lastCheckNs = null
        cooldownUntil = Long.MIN_VALUE / 4
        clearEvidence()
        set(Phase.WAITING, "يبدأ الاستماع…", offset = null, z = 0f, range = 0, peak = null)
    }

    /** محتوى القناة المسجَّل قبل [nowNs] لم يعد صالحًا للمطابقة (تغيير قناة، انقطاع، إعادة التقاط). */
    @Synchronized
    fun onChannelRestart(nowNs: Long) {
        if (info.phase == Phase.APPLYING) return
        invalidateChannel(nowNs)
    }

    /** مصدرنا انقطع أو أُعيد تحميله أو غُيّر؛ محتواه المسجَّل قبل [nowNs] لم يعد صالحًا. */
    @Synchronized
    fun onExternalRestart(nowNs: Long) {
        if (info.phase == Phase.APPLYING) return
        invalidateExternal(nowNs)
    }

    /** نُفّذ تأخير الصورة. */
    @Synchronized
    fun onVideoShifted(nowNs: Long) {
        invalidateChannel(nowNs)
        shortLeft = cfg.postShiftChecks
    }

    /** غُيّر تأخير صوتنا؛ الصوت المسجّل بعد التغيير يختلف عن قبله. */
    @Synchronized
    fun onAudioShifted(nowNs: Long) {
        invalidateExternal(nowNs + 300_000_000L)
        shortLeft = cfg.postShiftChecks
    }

    /** فشل التنفيذ (مثلًا لا طريقة للتحكم بالريسيفر). نتوقف قليلًا حتى لا نكرر الفشل كل ثوانٍ. */
    @Synchronized
    fun onApplyFailed(nowNs: Long, reason: String) {
        cooldownUntil = nowNs + cfg.cooldownAfterFailMs * 1_000_000L
        clearEvidence()
        set(Phase.SEARCHING, reason)
    }

    /** بقينا بحالة «يعدّل» ولم يُنفَّذ شيء (مثلًا بعد تحديث الصوتية): نعود للبحث من جديد بدل أن نتجمّد. */
    @Synchronized
    fun unstick(nowNs: Long) {
        clearEvidence()
        lastCheckNs = null
        set(Phase.SEARCHING, "أعاد المحاولة…", range = 0)
    }

    private fun invalidateChannel(nowNs: Long) {
        chanValidFrom = nowNs
        clearEvidence()
        set(Phase.SEARCHING, "يعيد جمع صوت القناة…", range = 0)
    }

    private fun invalidateExternal(nowNs: Long) {
        extValidFrom = nowNs
        clearEvidence()
        set(Phase.SEARCHING, "يعيد جمع صوتك…", range = 0)
    }

    // ------------------------------------------------------------ الدورة

    /** قياس واحد. الحساب ثقيل ويجري خارج القفل، فلا تنتظر أحداث الواجهة انتهاءه. */
    fun step(nowNs: Long, chan: PcmStore, ext: PcmStore): List<Action> {
        val gen: Int
        val windowSec: Int
        val chanFrom: Long
        val extFrom: Long
        synchronized(this) {
            if (info.phase == Phase.APPLYING || nowNs < cooldownUntil) return emptyList()
            val last = lastCheckNs
            if (last != null && nowNs - last < cfg.searchEveryMs * 1_000_000L) return emptyList()
            lastCheckNs = nowNs
            gen = generation
            windowSec = if (shortLeft > 0) cfg.postShiftWindowSec
            else if (checks < cfg.quickChecks) cfg.quickWindowSec else cfg.windowSec
            chanFrom = PcmStore.indexOf(chanValidFrom)
            extFrom = PcmStore.indexOf(extValidFrom)
        }

        val rate = PcmStore.RATE
        val w = windowSec * rate
        val wStart = PcmStore.indexOf(nowNs - cfg.marginMs * 1_000_000L) - w
        if (wStart < extFrom) {
            return status(gen, Phase.WAITING, "ينتظر صوتك (${(extFrom - wStart) / rate + 1} ث)…")
        }
        if (wStart < chanFrom) {
            return status(gen, Phase.WAITING, "يستمع لصوت القناة (${(chanFrom - wStart) / rate + 1} ث)…")
        }
        val e = ext.read(wStart, w)
        val c = chan.read(wStart, w)
        if (rms(c) < 5.0) {
            return status(gen, Phase.SEARCHING, "لا يصل صوت من القناة", chanSilent = true)
        }
        if (rms(e) < 5.0) {
            return status(gen, Phase.SEARCHING, "صوتك الخارجي لا يصدر الآن", extSilent = true)
        }

        val maxPos = min(cfg.maxPosSec.toLong() * rate, wStart - chanFrom).toInt()
        val maxNeg = min(cfg.maxNegSec.toLong() * rate, wStart - extFrom).toInt()
        // صوتنا متأخر: نافذة صوتنا الأخيرة موجودة في ماضي القناة
        val behind = if (maxPos < rate / 2) null else AudioMatcher.match(
            AudioMatcher.whiten(e),
            AudioMatcher.whiten(chan.read(wStart - maxPos, w + maxPos)),
            0, maxPos,
        )
        // صوتنا سابق: نافذة القناة الأخيرة موجودة في ماضي صوتنا
        val ahead = if (maxNeg < rate / 2) null else AudioMatcher.match(
            AudioMatcher.whiten(c),
            AudioMatcher.whiten(ext.read(wStart - maxNeg, w + maxNeg)),
            0, maxNeg,
        )
        val useAhead = ahead != null && (behind == null || ahead.z > behind.z)
        val best = if (useAhead) ahead else behind
        val lag = if (best == null) null else if (useAhead) -best.lag else best.lag
        return judge(gen, lag, best?.z ?: 0f, max(maxPos, maxNeg) / rate)
    }

    @Synchronized
    private fun status(
        gen: Int, p: Phase, text: String, chanSilent: Boolean = false, extSilent: Boolean = false,
    ): List<Action> {
        if (gen == generation) set(p, text, chanSilent = chanSilent, extSilent = extSilent)
        return emptyList()
    }

    @Synchronized
    private fun judge(gen: Int, lag: Int?, z: Float, rangeSec: Int): List<Action> {
        if (gen != generation) return emptyList()
        checks++
        if (shortLeft > 0) shortLeft--
        if (lag != null && z >= cfg.weakZ) {
            val prev = candidate
            // فرق كبير (أكبر من 1.5 ث) سيُعالَج بتأخير الصورة بخطوات 0.5 ث، ثم يصحَّح الباقي بقياس لاحق: يكفي تقارب القياسين
            // بحدود 60 م.ث لنقبل التأكيد. التشدد 8 م.ث يُبقي «يتأكد…» ثوانيَ طويلة لأن القمة تتحرك بين النوافذ
            val tolLag = if (prev != null && abs(toOffset(prev)) > SINGLE_MAX_MS) SAME_LAG_COARSE else SAME_LAG
            if (prev != null && abs(lag - prev) <= tolLag) {
                streak++
            } else {
                streak = 1
                strongHits = 0
            }
            if (z >= cfg.strongZ) strongHits++
            candidate = lag
            misses = 0
        } else if (++misses >= 2) {
            clearCandidate()
        }

        val peakMs = lag?.let { toOffset(it) }
        val cand = candidate
        var confident = misses == 0 && cand != null && ((streak >= 2 && strongHits >= 1) || streak >= 3)
        // قياس واحد واضح يكفي إن كانت نتيجته "متزامن"، أو كان شديد الوضوح ونتيجته تعديل صوتنا فقط
        if (!confident && misses == 0 && cand != null) {
            val o = toOffset(cand)
            confident = (abs(o) <= tol() && z >= cfg.strongZ) ||
                (o < -tol() && o > -SINGLE_MAX_MS && z >= cfg.sureZ) ||
                (o > tol() && o <= cfg.maxVideoShiftMs && z >= cfg.bigSureZ)
        }
        if (!confident) {
            val text = if (cand != null) {
                String.format(Locale.US, "وجد فرقًا %+.2f ث، يتأكد…", toOffset(cand) / 1000.0)
            } else {
                String.format(Locale.US, "جارٍ مطابقة الصوتين… (مدى البحث %d ث)", rangeSec)
            }
            set(Phase.SEARCHING, text, z = z, range = rangeSec, peak = peakMs)
            return emptyList()
        }

        val offset = toOffset(cand!!)
        clearCandidate()
        if (abs(offset) <= tol()) {
            settledOnce = true
            fineCorrected = false
            set(Phase.LOCKED, String.format(Locale.US, "متزامن ✓ (فرق %+d م.ث)", offset), offset, z, rangeSec, peak = peakMs)
            return emptyList()
        }
        if (offset > 0) {
            if (offset > cfg.maxVideoShiftMs) {
                set(Phase.SEARCHING, "الفرق أكبر من الحد المسموح", offset, z, rangeSec, peak = peakMs)
                return emptyList()
            }
            set(Phase.APPLYING, String.format(Locale.US, "صوتك متأخر %.2f ث، يعدّل…", offset / 1000.0), offset, z, rangeSec, peak = peakMs)
            return listOf(Action.DelayVideo(offset + cfg.videoOvershootMs, offset))
        }
        val ms = -offset
        if (ms > cfg.maxAudioShiftMs) {
            set(Phase.SEARCHING, "الفرق أكبر من الحد المسموح", offset, z, rangeSec, peak = peakMs)
            return emptyList()
        }
        set(Phase.APPLYING, String.format(Locale.US, "يؤخّر صوتك %.2f ث…", ms / 1000.0), offset, z, rangeSec, peak = peakMs)
        if (ms <= 80) fineCorrected = true
        return listOf(Action.DelayAudio(ms))
    }

    private fun toOffset(lag: Int) = (lag * 1000.0 / PcmStore.RATE).roundToInt() + latencyMs + cfg.calibMs

    private fun rms(x: FloatArray): Double {
        var s = 0.0
        for (v in x) s += v.toDouble() * v
        return sqrt(s / x.size)
    }

    private companion object {
        /** قياسان يُعدّان متطابقين إذا اختلفا بأقل من 8 مللي ثانية. */
        const val SAME_LAG = 64

        /** للفروق الكبيرة: 60 م.ث (480 عينة عند 8000 هرتز). */
        const val SAME_LAG_COARSE = 480

        /** أكبر تعديل يُنفَّذ بقياس واحد؛ الأكبر منه قد يغيّر تأخير الصورة فيحتاج تأكيدًا. */
        const val SINGLE_MAX_MS = 1_500
    }
}
