package app.sadasync.sync

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import androidx.core.content.ContextCompat
import app.sadasync.control.ReceiverControl
import app.sadasync.data.Prefs
import app.sadasync.player.PlayerController
import app.sadasync.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sqrt

data class EngineUi(
    val enabled: Boolean = false,
    /** حالة التقاط صوت القناة (نص للعرض). */
    val capture: String = "متوقف",
    val capturing: Boolean = false,
    /** حالة التحكم بالريسيفر (نص للعرض). */
    val control: String = "لم يُفحص بعد",
    val brain: SyncBrain.Info = SyncBrain.Info(text = "متوقف"),
    val lastAction: String = "",
    val actionsCount: Int = 0,
    /** أين ذهب وقت آخر مزامنة: حدث في كل سطر مع الثانية التي وقع فيها. */
    val timing: String = "",
    /** تقرير مفصّل لآخر مزامنة: كل قياس وكل قرار وكل تعديل مع الأرقام. */
    val report: String = "",
)

/**
 * المزامنة التلقائية المستمرة:
 *  - تلتقط صوت القناة باستمرار: عبر Echo إن توفّر وصول الريسيفر، وإلا AudioPlaybackCapture بعد إذن
 *    المستخدم، أو الميكروفون عند الاختيار.
 *  - [SyncBrain] يقارن موجته بموجة صوتك الخارجي كل بضع ثوانٍ ويقرر: تأخير الصورة أو تأخير صوتك.
 *  - قبل القياس يعاير تأخر خرج صوتك: يسمعه لثوانٍ عبر التقاط Echo ويقيس متى يصل.
 *  - عند الانقطاع أو تغيير القناة يعيد القياس والمطابقة بنفسه بدون أي تدخل.
 */
class AutoSyncEngine(
    private val ctx: Context,
    private val pc: PlayerController,
    private val prefs: Prefs,
) {
    companion object {
        const val RATE = 16_000
        private const val TICK_MS = 500L
        private const val REPAIR_BUDGET_MS = 2_000
        private const val SMALL_LATE_MS = 1_500
        /** أقصى تأخير للصورة تضبطه المزامنة التلقائية بنفسها (اليدوي بالأسهم يبقى حتى 60 ث). */
        private const val AUTO_VIDEO_MAX_MS = 60_000
        /** فرق صوتية أكبر من هذا غالبًا ذاكرة مؤقتة عالقة بالبث: نجرّب تحديث الصوتية قبل تجميد الصورة. */
        private const val BIG_LATE_MS = 20_000
        private const val BIG_LATE_REFRESHES = 2
        private const val STEP_EVERY_TICKS = 2
        private const val MEASURE_LIMIT_NS = 180_000_000_000L
        private const val REPAIR_NS = 600_000_000_000L
        private const val CHANNEL_CHANGE_LIMIT_NS = 75_000_000_000L
        private const val HOLD_RETRY_NS = 30_000_000_000L
        private const val CALIB_MIN_NS = 6_500_000_000L
        private const val CALIB_MAX_NS = 12_000_000_000L
        private const val CALIB_Z = 20f
        private const val CALIB_SILENT_LIMIT_NS = 75_000_000_000L
        private const val SETTLE_MS = 2_000
    }

    val chanEnv = EnvelopeStore(180)

    /** موجة صوت القناة للمطابقة. */
    private val chanPcm = PcmStore()
    private val brain = SyncBrain(SyncBrain.Config(calibMs = prefs.calibMs))
    val control = ReceiverControl(ctx, prefs)

    private val _ui = MutableStateFlow(EngineUi(enabled = prefs.autoSyncEnabled))
    val ui: StateFlow<EngineUi> = _ui

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var job: Job? = null

    @Volatile
    private var captureJob: Job? = null

    private var actionsCount = 0

    /** سبب آخر فشل لالتقاط Echo (يبقى ظاهرًا أثناء إعادة المحاولة). */
    @Volatile
    private var echoError: String? = null

    /** هل الالتقاط الجاري عبر Echo؟ */
    @Volatile
    private var usingEcho = false

    // ---- التقاط Echo يسمع خرج الريسيفر كله (ومنه تعليقنا)، لذلك نقيس في فترات يكون فيها التعليق صامتًا
    private val channelMute = ChannelMute(ctx, prefs) { control.channelVolume() }

    /** نقيس الآن: التعليق صامت والقناة مسموعة. */
    @Volatile
    private var measuring = false
    private var measuringSinceNs = 0L

    /** معايرة تأخر خرج التعليق: خلالها التعليق مسموع والقناة مكتومة. */
    @Volatile
    private var calibrating = false

    @Volatile
    private var calibStartNs = 0L

    /**
     * المعايرة تأخذ حتى 12 ثانية وتأخر خرج الصوت ثابت على الجهاز نفسه: نعايرها مرة ونحفظها، ولا نعيدها إلا
     * إذا طلب المستخدم "مزامنة الآن".
     */
    @Volatile
    private var needCalib = prefs.outputLatencyMs == 0
    private var voiceMuted = false

    /** لم تنجح المطابقة خلال المهلة: نتوقف عن كتم التعليق حتى يطلب المستخدم أو يتغير شيء. */
    @Volatile
    private var gaveUp = false

    /** غُيّرت القناة ولم نثبّت مطابقة جديدة بعد. */
    @Volatile
    private var afterChannelChange = false

    /**
     * بعد انقطاع صوتنا وعودته (والتزامن كان مثبّتًا) الصورة لم تتغيّر، فالفرق الجديد من الصوتية وحدها:
     * نصلحه بتأخير صوتنا فقط ولا نلمس تأخير الصورة، إلا إن عجز تأخير الصوت عن تغطيته.
     */
    @Volatile
    private var repairUntilNs = 0L
    private var repairRefreshes = 0
    /** عدد مرات تغيير الصورة خلال انقطاع واحد (الحد: مرة) */
    private var repairPicMoves = 0
    private var postCutUntilNs = 0L
    private var stepInRepair = false
    private var bigRefreshes = 0
    private var lastBigRefreshNs = 0L
    /** أقصى ما نسمح به لزيادة تأخير الصورة بعد الانقطاعات (فروق صغيرة فقط) منذ بدء المباراة أو تغيير القناة. */
    private var repairBudgetMs = REPAIR_BUDGET_MS
    private var lastRepairRefreshNs = 0L

    /** كتمنا التعليق نحن (وليس المستخدم) لأن المطابقة فشلت بعد تغيير القناة. */
    private var voiceHeldByApp = false
    private var nextRetryNs = 0L
    private var heldSinceNs = 0L

    /** المستخدم زامن يدويًا: لا نعيد القياس من تلقاء أنفسنا. */
    @Volatile
    private var manualDone = false

    /** بين نقرتي المزامنة اليدوية يجب أن يُسمع الصوتان. */
    @Volatile
    private var tapUntilNs = 0L

    private var channelMuted: Boolean? = null
    private var channelMuteOk = true

    /** اختيار المستخدم بزر الكتم (true = القناة مكتومة)، أو null = تلقائي. */
    private var channelChoice: Boolean? = null
    private var wasLocked = false
    private var lastAction = ""

    private val marks = ArrayList<Pair<Long, String>>()
    private var marksStartNs = System.nanoTime()

    /** وقت أول تزامن بعد بدء المزامنة الحالية (0 = لم تتم بعد). للملخص الصغير فقط. */
    @Volatile
    private var lockedAtNs = 0L

    /** عدّاد جديد للملخص (مزامنة جديدة): من الصفر وبلا «تمت». */
    fun restartSyncClock() {
        marksStartNs = System.nanoTime()
        lockedAtNs = 0L
    }

    /** ثواني المزامنة الجارية (أو حتى لحظة تمامها) وهل تمّت. */
    fun syncClock(): Pair<Long, Boolean> {
        val lk = lockedAtNs
        val end = if (lk > 0) lk else System.nanoTime()
        return ((end - marksStartNs) / 1_000_000_000L) to (lk > 0)
    }

    /** مللي ثانية منذ بدء المزامنة (حتى بعد تمامها). */
    fun sinceStartMs(): Long = (System.nanoTime() - marksStartNs) / 1_000_000L

    /** مللي ثانية منذ تمام المزامنة، أو -1 إن لم تتم. */
    fun msSinceLocked(): Long = if (lockedAtNs > 0) (System.nanoTime() - lockedAtNs) / 1_000_000L else -1L

    /** القيمة المعروضة أثناء انتظار تطبيق تغيير يدوي لتأخير الصورة (-1 = لا شيء). */
    @Volatile
    var pendingVideoMs = -1
        private set
    @Volatile
    private var lastVideoNudgeNs = 0L
    private var videoWorker: Job? = null

    /** يغيّر تأخير الصورة يدويًا بخطوات نصف ثانية (0–60 ث)؛ يُطبَّق بعد توقف الضغط ثانية ونصف. */
    @Synchronized
    fun nudgeVideoDelay(deltaMs: Int) {
        val base = if (pendingVideoMs >= 0) pendingVideoMs else prefs.videoDelayMs
        pendingVideoMs = (base + deltaMs).coerceIn(0, DelayPlan.MAX_VIDEO_MS)
        lastVideoNudgeNs = System.nanoTime()
        if (videoWorker?.isActive == true) return
        videoWorker = scope.launch {
            while (true) {
                while (System.nanoTime() - lastVideoNudgeNs < 1_500_000_000L) delay(200)
                val target = pendingVideoMs
                val before = prefs.videoDelayMs
                if (target < 0 || target == before) { pendingVideoMs = -1; break }
                val r = control.nudgeVideoDelaySteps((target - before) / 500)
                if (r.ok) {
                    videoTrusted = true
                    // بالأمر المباشر يعيد الريسيفر ملء التأخير كله من الصفر، فننتظر المجموع
                    val settle = if (control.lastViaDirect) r.appliedMs + 14_000L else (abs(r.appliedMs - before) + SETTLE_MS).toLong()
                    synchronized(brain) { brain.onVideoShifted(System.nanoTime() + settle * 1_000_000L) }
                    note("تأخير الصورة (يدوي) صار ${r.appliedMs / 1000.0} ث (" + (if (control.lastViaDirect) "أمر مباشر" else "قائمة الريسيفر" + control.direct.lastReason.let { if (it.isEmpty()) "" else " — $it" }) + ")")
                } else {
                    note("تعذّر ضبط تأخير الصورة يدويًا: ${r.error}")
                }
                if (pendingVideoMs == target || !r.ok) { pendingVideoMs = -1; break }
            }
        }
    }
    private var lastChecks = 0
    private var applyingSinceNs = 0L

    /** يسجل حدثًا في توقيت المزامنة؛ [restart] يبدأ العدّ من الصفر. */
    private fun mark(text: String, restart: Boolean = false) = synchronized(marks) {
        val now = System.nanoTime()
        if (restart) {
            marks.clear()
            synchronized(details) { details.clear() }
            awaitingResidual = false
            marksStartNs = now
            lockedAtNs = 0L
        }
        // الحدث المتكرر يبقى بسطر واحد مع آخر وقت له
        if (marks.lastOrNull()?.second == text) marks.removeAt(marks.size - 1)
        marks.add((now - marksStartNs) / 1_000_000_000L to text)
        if (marks.size > 18) marks.removeAt(0)
        AppLog.d("timing ${marks.last().first}s $text")
    }

    // ---- تقرير مفصّل (للتشخيص): كل قياس وقرار وتعديل بأرقامه، حتى نعرف خطأ الريسيفر وأين يضيع الوقت
    private val details = ArrayList<String>()

    private fun detail(text: String) {
        val t = (System.nanoTime() - marksStartNs) / 100_000_000L / 10.0
        synchronized(details) {
            details.add(String.format(java.util.Locale.US, "%5.1f ث  %s", t, text))
            if (details.size > 120) details.removeAt(0)
        }
        AppLog.d("detail $text")
    }

    private fun reportText() = synchronized(details) { details.takeLast(32).joinToString("\n") }

    /** بعد أول تعديل للصورة: ننتظر أول قياس مؤكَّد لنسجّل الباقي (= خطأ الريسيفر عمّا طلبناه). */
    @Volatile private var awaitingResidual = false
    @Volatile private var residualNote = ""

    private fun timingText() = synchronized(marks) { marks.joinToString("\n") { "ثانية ${it.first}: ${it.second}" } }

    /** كتم المستخدم القناة والتعليق متوقف: يبقى حتى يضغط زر الكتم أو رفع الصوت. */
    @Volatile
    private var idleMute = false

    /** اختبار الكتم من اللوحة: القناة مكتومة حتى هذا الوقت. */
    @Volatile
    private var muteTestUntilNs = 0L

    /**
     * قيمة تأخير الصورة المحفوظة ضبطناها بأنفسنا على القناة الحالية. تغيير القناة أو توقف التعليق يلغي
     * الثقة بها، لأن الريسيفر قد يكون غيّرها.
     */
    @Volatile
    private var videoTrusted = false

    /** أي طرق كتم القناة قبلها الجهاز (للتشخيص). */
    val muteReport: String get() = channelMute.report

    val running: Boolean get() = job?.isActive == true

    /** مراقبة انجراف الصوتية (وضع آمن، للتشخيص فقط): آخر قيمة وأكبر قيمة منذ آخر تثبّت. */
    @Volatile var driftReport: String = "لم تبدأ بعد"
        private set
    private var driftMax = 0
    private var driftLogNs = 0L

    init {
        // تبدأ المزامنة مع أول تشغيل لصوتك (إن كانت مفعّلة)، وكل اضطراب لاحق يعيد القياس
        pc.onDisturbed = {
            if (!running && prefs.autoSyncEnabled && pc.ui.value.playing) start() else onAudioDisturbed()
        }
        // توجيه الصوت يعمل دائمًا (حتى لو توقفت المزامنة) كي لا تبقى القناة مكتومة بلا سبب
        scope.launch {
            while (isActive) {
                updateRoute()
                delay(250)
            }
        }
    }

    /** هل القناة مكتومة الآن (من التطبيق أو من النظام)؟ */
    val channelIsMuted: Boolean get() = channelMute.isMuted()

    /** القناة مكتومة بطلب المستخدم والتعليق متوقف (فنلتقط زر الكتم كي يفكها). */
    val channelHeldMuted: Boolean get() = idleMute

    /**
     * زر الكتم (في الريموت أو من اللوحة): يبدّل صوت القناة فقط ولا يمس التعليق.
     * يعيد false إن لم يستطع الجهاز تنفيذ الكتم.
     */
    @Synchronized
    fun toggleChannelMute(): Boolean {
        val mute = !channelIsMuted
        if (pc.ui.value.playing) channelChoice = mute else idleMute = mute
        channelMuted = null // نطبّق الاختيار حتى لو تغيّر المستوى من خارج التطبيق
        updateRoute()
        return if (mute) channelMuteOk else channelMute.forceAudible()
    }

    /** رفع المستخدم الصوت والتعليق متوقف: نترك القناة تُسمع. */
    @Synchronized
    fun releaseIdleMute() {
        idleMute = false
        updateRoute()
    }

    /** يكتم القناة ست ثوانٍ ثم يعيدها، كي يتأكد المستخدم أن الكتم يعمل على جهازه. */
    fun testChannelMute(initialDelayMs: Long) {
        scope.launch {
            delay(initialDelayMs)
            muteTestUntilNs = System.nanoTime() + 6_000_000_000L
        }
    }

    @Synchronized
    private fun updateRoute() {
        val now = System.nanoTime()
        val playing = pc.ui.value.playing
        val enabled = _ui.value.enabled && running
        val locked = brain.info.phase == SyncBrain.Phase.LOCKED
        val tapping = now < tapUntilNs
        var want = playing && enabled && usingEcho && !locked && !gaveUp && !manualDone && !tapping
        val holdOn = prefs.holdVoiceAfterChannelChange
        val limitNs = if (afterChannelChange && holdOn) CHANNEL_CHANGE_LIMIT_NS else MEASURE_LIMIT_NS
        if (want && measuring && now - measuringSinceNs > limitNs) {
            gaveUp = true
            want = false
            mark("توقف: لم يجد تطابقًا")
        }
        if (locked) { afterChannelChange = false; repairUntilNs = 0L; repairRefreshes = 0; repairPicMoves = 0; bigRefreshes = 0 }
        // بعد تغيير القناة: إن لم نجد صوتًا مشتركًا نكتم التعليق (لا نتركه فوق مباراة ثانية) ونعيد المحاولة كل فترة
        if (voiceHeldByApp && now - heldSinceNs > 1_500_000_000L && pc.ui.value.myAudio) voiceHeldByApp = false // المستخدم أعاده بنفسه
        if (holdOn && playing && gaveUp && afterChannelChange && !voiceHeldByApp) {
            voiceHeldByApp = true
            heldSinceNs = now
            nextRetryNs = now + HOLD_RETRY_NS
            pc.setMyAudio(false)
            note("لم تتطابق الصوتية مع القناة الجديدة: كتمتُ التعليق وسأعيد المحاولة كل نصف دقيقة")
        }
        if (voiceHeldByApp) {
            if (locked || !playing) {
                voiceHeldByApp = false
                if (playing) {
                    pc.setMyAudio(true)
                    note("تطابقت الصوتية مع القناة: أعدتُ التعليق")
                }
            } else if (gaveUp && now > nextRetryNs) {
                nextRetryNs = now + HOLD_RETRY_NS
                allowMeasuring()
                synchronized(brain) { brain.onChannelRestart(now + 700_000_000L) }
            }
        }
        // نتيجة مزامنة جديدة: نعود للتوجيه التلقائي (التعليق وحده) حتى لو ضُغط زر الكتم سابقًا
        if (locked && !wasLocked) {
            channelChoice = null
            val totalSec = (System.nanoTime() - marksStartNs) / 1_000_000_000L
            softSynced = false
            mark("✓ تزامن مؤكَّد — المجموع $totalSec ث")
            detail("✓ مؤكَّد: فرق نهائي ${brain.info.offsetMs} م.ث | صوتك ${pc.ui.value.delayMs} م.ث | صورة ${prefs.videoDelayMs} م.ث | المجموع $totalSec ث")
            if (lockedAtNs == 0L) lockedAtNs = System.nanoTime()
        }
        wasLocked = locked
        if (want && !measuring) {
            channelChoice = null // القياس يحتاج صوت القناة مسموعًا
            measuringSinceNs = now
            if (needCalib) {
                calibrating = true
                calibStartNs = now
            }
            // ما سُجّل قبل الآن قد يحوي تعليقنا: نبدأ من صوت نظيف
            synchronized(brain) { brain.onChannelRestart(now + 700_000_000L) }
        }
        measuring = want
        if (!want) calibrating = false
        val muteVoice = want && !calibrating
        if (muteVoice != voiceMuted) {
            voiceMuted = muteVoice
            pc.setMeasureMute(muteVoice)
        }
        if (playing) {
            idleMute = false
        } else {
            // توقف التعليق والمستخدم كان كاتمًا القناة: تبقى مكتومة حتى يضغط زر الكتم
            if (channelChoice == true) idleMute = true
            channelChoice = null
            videoTrusted = false
        }
        val auto = if (want) calibrating else !tapping && (!enabled || manualDone || (echoAvailable() && locked))
        val mute = now < muteTestUntilNs || if (playing) channelChoice ?: auto else idleMute
        if (mute != channelMuted) {
            channelMuted = mute
            channelMuteOk = channelMute.set(mute)
            if (!channelMuteOk) note("تعذّر كتم صوت القناة على هذا الجهاز")
        } else if (mute) {
            channelMute.keepMuted()
        }
    }

    /** تغيّر شيء: يحق لنا القياس من جديد. */
    private fun allowMeasuring() {
        gaveUp = false
        manualDone = false
        measuringSinceNs = System.nanoTime()
    }

    /** بعد كل تصحيح نحتاج مهلة كاملة جديدة للتحقق من النتيجة. */
    private fun extendMeasuring() {
        measuringSinceNs = System.nanoTime()
    }

    /** الضغطة الأولى من المزامنة بنقرتين. */
    fun holdForManual() {
        tapUntilNs = System.nanoTime() + 60_000_000_000L
    }

    // ------------------------------------------------------------ تحكم

    /** يشغّل المزامنة المستمرة (ويحفظ التفضيل). آمن للاستدعاء المتكرر. */
    /** تشغيل جديد أو إيقاف أو «مزامنة الآن»: ليست انقطاعًا، فتُمحى حالة «ما بعد الانقطاع». */
    private fun resetRepairState() {
        wasLocked = false
        repairUntilNs = 0L
        repairRefreshes = 0
        repairPicMoves = 0
        postCutUntilNs = 0L
        bigRefreshes = 0
        repairBudgetMs = REPAIR_BUDGET_MS
        softSynced = false
    }

    fun start() {
        if (!running) resetRepairState()
        prefs.autoSyncEnabled = true
        _ui.value = _ui.value.copy(enabled = true)
        if (running) return
        job = scope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("autosync crashed: $e")
                publish(captureText = "خطأ: ${e.message}")
            }
        }
    }

    /** يوقف المزامنة (ويحفظ التفضيل). */
    fun stop() {
        prefs.autoSyncEnabled = false
        cancel()
        _ui.value = _ui.value.copy(enabled = false, capture = "متوقف", capturing = false,
            brain = SyncBrain.Info(text = "المزامنة التلقائية متوقفة"))
    }

    /** يوقف المهمة الجارية فقط دون تغيير التفضيل. */
    fun cancel() {
        job?.cancel()
        captureJob?.cancel()
        usingEcho = false
    }

    /** يترك صوت القناة والتقاطه تمامًا (دون تغيير التفضيل) ريثما ندرس تطبيقًا آخر. */
    fun releaseForStudy() {
        cancel()
        synchronized(this) {
            channelChoice = null
            idleMute = false
            muteTestUntilNs = 0L
            channelMuted = false
            channelMute.forceAudible()
        }
    }

    /**
     * إيقاف كامل بضغطة واحدة (ضغطة طويلة على Back): يوقف التعليق والمزامنة، يعيد صوت القناة،
     * ويصفّر تأخير الصورة في الريسيفر. لا يغيّر تفضيل «المزامنة التلقائية»، فيعمل كل شيء من جديد
     * حين تشغّل الصوتية ثانية.
     */
    fun fullStop() {
        resetRepairState()
        releaseForStudy()
        voiceHeldByApp = false
        afterChannelChange = false
        pc.stop()
        pc.setMyAudio(true)
        videoWorker?.cancel()
        pendingVideoMs = -1
        if (prefs.adbPortFound > 0 && (prefs.videoDelayMs > 0 || !videoTrusted)) resetVideoDelay()
        else note("أُوقف صدى")
    }

    /** يبدأ القياس من الصفر (زر "مزامنة الآن"). */
    fun resync() {
        resetRepairState()
        mark("ضغطت مزامنة الآن", restart = true)
        needCalib = prefs.outputLatencyMs == 0 // القيمة المحفوظة تكفي: المعايرة وحدها تأخذ 7 ثوانٍ فأكثر
        synchronized(this) { channelChoice = null }
        if (measuring && needCalib) restartCalibration()
        allowMeasuring()
        synchronized(brain) { brain.reset(System.nanoTime()) }
        start()
    }

    /** يُستدعى عند تغيير القناة على الريسيفر: التأخير السابق انتهى ومحتوى القناة تغيّر. */
    fun onChannelChange() {
        repairBudgetMs = REPAIR_BUDGET_MS
        videoTrusted = false
        // الأمر المباشر لا يقرأ القيمة الحقيقية من القائمة: بعد تغيير القناة يرجع تأخير الصورة صفرًا
        if (prefs.directDelayOk) prefs.videoDelayMs = 0
        afterChannelChange = true
        if (!running) return
        mark("تغيير القناة", restart = true)
        allowMeasuring()
        synchronized(brain) { brain.onChannelRestart(System.nanoTime() + 1_500_000_000L) }
    }

    @Volatile private var returning = false

    /**
     * عاد المستخدم للتلفاز بعد أن خرج لقائمة التطبيقات: الريسيفر على الأرجح نسي تأخير الصورة
     * فنعيد ضبط القيمة المحفوظة (أمر مطلق، آمن للتكرار) ونعيد التحقق من التطابق.
     */
    fun onReturnedToTv() {
        if (!running || returning) return
        val v = prefs.videoDelayMs
        if (v < 500 || !prefs.directDelayOk) return
        // متزامن ومؤكَّد قبل الخروج: الريسيفر ينسى تأخير الصورة عند الخروج (يظهر البث مباشرة عند العودة)، فنعيده بصمت
        // دون إعادة القياس ودون كتم صوتك ودون مسّ حالة «متزامن»؛ الصوت كان مطابقًا ولم يتغيّر
        if (brain.info.phase == SyncBrain.Phase.LOCKED) {
            returning = true
            scope.launch {
                try {
                    note("عدتَ للتلفاز: أعدتُ تأخير الصورة ${v / 1000.0} ث والتزامن محفوظ")
                    val r = control.setVideoDelay(v)
                    videoTrusted = r.ok
                } finally {
                    returning = false
                }
            }
            return
        }
        returning = true
        scope.launch {
            try {
                note("عدتَ للتلفاز: أعيد تأخير الصورة ${v / 1000.0} ث")
                val r = control.setVideoDelay(v)
                if (!r.ok) { videoTrusted = false; return@launch }
                videoTrusted = true
                wasLocked = false
                allowMeasuring()
                synchronized(brain) { brain.onVideoShifted(System.nanoTime() + (r.appliedMs + 14_000L) * 1_000_000L) }
            } finally {
                returning = false
            }
        }
    }

    /** انقطع صوتنا أو حُدّث: نُبقي التأخير والمعايرة كما هي، ونتحقق من صوتنا الجديد فقط. */
    private fun onAudioDisturbed() {
        if (!running) return
        mark("تحميل أو انقطاع في الصوتية")
        if (wasLocked) restartSyncClock() // مزامنة جديدة: العدّاد من الأول
        if ((wasLocked || (videoTrusted && prefs.videoDelayMs > 0)) && !afterChannelChange) { repairUntilNs = System.nanoTime() + REPAIR_NS; postCutUntilNs = System.nanoTime() + 1_800_000_000_000L }
        if (measuring && needCalib) restartCalibration()
        allowMeasuring()
        synchronized(brain) { brain.onExternalRestart(System.nanoTime()) }
    }

    // ------------------------------------------------------------ المعايرة

    @Synchronized
    private fun restartCalibration() {
        calibrating = true
        calibStartNs = System.nanoTime()
        updateRoute()
    }

    /**
     * التعليق مسموع والقناة مكتومة: ما يلتقطه Echo هو صوتنا، فنقيس كم تأخر عن لحظة خروجه من المشغّل.
     * بدون هذا الرقم يبقى في المزامنة خطأ ثابت بحجم تأخر خرج الصوت.
     */
    private fun calibrationStep() {
        val now = System.nanoTime()
        val started = calibStartNs
        if (now - started < CALIB_MIN_NS) return
        val rate = PcmStore.RATE
        val w = 4 * rate
        val minLag = -rate / 2
        val maxLag = 3 * rate
        val wStart = PcmStore.indexOf(now - 600_000_000L) - w
        // صوتنا لم يبدأ بعد (تحميل، أو تأخير كبير ما زال يمتلئ): لا نحتسب هذه المدة من مهلة المعايرة
        if (now - measuringSinceNs < CALIB_SILENT_LIMIT_NS && pc.refPcm.read(wStart, w).all { abs(it) < 50f }) {
            synchronized(this) { if (calibStartNs == started) calibStartNs = now }
            return
        }
        val peak = AudioMatcher.match(
            AudioMatcher.whiten(chanPcm.read(wStart, w)),
            AudioMatcher.whiten(pc.refPcm.read(wStart - maxLag, w + maxLag - minLag)),
            minLag, maxLag,
        )
        val found = peak != null && peak.z >= CALIB_Z
        if (!found && now - started < CALIB_MAX_NS) return
        synchronized(this) {
            if (!calibrating || started != calibStartNs) return
            if (found && peak != null) {
                prefs.outputLatencyMs = peak.lag * 1000 / rate
                AppLog.d("output latency ${prefs.outputLatencyMs} ms (z=${peak.z})")
            } else {
                note("تعذّرت معايرة تأخر الصوت، قد يبقى فرق صغير (اضبطه من «ضبط دقيق»)")
            }
            needCalib = false
            calibrating = false
            mark(if (found) "انتهت المعايرة" else "فشلت المعايرة")
            measuringSinceNs = System.nanoTime()
            synchronized(brain) { brain.onChannelRestart(System.nanoTime() + 700_000_000L) }
            updateRoute()
        }
    }

    // ------------------------------------------------------------ الحلقة الرئيسية

    private suspend fun run() {
        mark("بدأت المزامنة", restart = true)
        publish(captureText = "يبدأ…")
        allowMeasuring()
        if (!prepareEcho() &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionScreen()
            publish(captureText = "يلزم إذن تسجيل الصوت")
        }
        synchronized(brain) {
            brain.cfg = SyncBrain.Config(calibMs = prefs.calibMs)
            brain.reset(System.nanoTime())
        }
        captureJob = scope.launch { captureLoop() }

        var tick = 0
        while (scope.isActive && _ui.value.enabled) {
            delay(TICK_MS)
            tick++
            // مع Echo لا نحلل إلا فترات القياس، فبقية الوقت يحوي الالتقاط تعليقنا
            if (usingEcho && measuring && calibrating) {
                calibrationStep()
            } else if (tick % STEP_EVERY_TICKS == 0 && (!usingEcho || measuring)) {
                brain.latencyMs = if (usingEcho) prefs.outputLatencyMs else 0
                // المطابقة (FFT) ثقيلة: بأولوية خلفية حتى لا تبطئ الواجهة وصوت التشغيل
                val oldPrio = android.os.Process.getThreadPriority(0)
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                val actions = try { brain.step(System.nanoTime(), chanPcm, pc.refPcm) }
                finally { android.os.Process.setThreadPriority(oldPrio) }
                val b = brain.info
                if (b.checks != lastChecks) {
                    lastChecks = b.checks
                    // سطر واحد لكل مجموعة قياسات، حتى لا تزيح بقية الأحداث
                    if (b.checks > 0) mark(if (b.offsetMs == null && b.peakLagMs == null) "يقيس ولا يجد تطابقًا" else "يقيس")
                    if (b.checks > 0) detail(String.format(java.util.Locale.US,
                        "قياس %d: قمة %s م.ث | وضوح z=%.1f | مدى بحث %d ث | %s",
                        b.checks, b.peakLagMs?.toString() ?: "—", b.z, b.rangeSec, b.text))
                }
                // أول قياس مؤكَّد بعد تعديل الصورة: الباقي = ما أخطأ به الريسيفر (للتعلّم لاحقًا)
                if (awaitingResidual && (actions.isNotEmpty() || b.phase == SyncBrain.Phase.LOCKED) && b.offsetMs != null) {
                    awaitingResidual = false
                    detail("◄ الباقي بعد تعديل الصورة: ${b.offsetMs} م.ث (موجب = صوتك لسا متأخر، سالب = سبق). $residualNote")
                    // الباقي الكبير بعد أمر مباشر = نقص (أو زيادة) ثابت في تنفيذ الريسيفر: نتعلّمه كي يصيب الأمر التالي من أول مرة
                    val rem = b.offsetMs ?: 0
                    if (false && control.lastViaDirect && !stepInRepair && abs(rem) in 400..6_000 && b.z >= 12f) {
                        val old = prefs.directBiasMs
                        prefs.directBiasMs = old + rem
                        detail("تصحيح الأمر المباشر: الإضافة صارت ${prefs.directBiasMs} م.ث (كانت $old)")
                    }
                }
                // قد يكون المستخدم انتقل للمزامنة اليدوية أثناء الحساب: لا ننفّذ شيئًا عندها
                if (usingEcho && !measuring && actions.isNotEmpty()) brain.reset(System.nanoTime())
                else for (a in actions) execute(a)
            }
            // حارس: حالة «يعدّل» بلا تنفيذ أكثر من 20 ث = تجمّد (والتعليق صامت أثناء القياس): نعيد البحث
            if (brain.info.phase == SyncBrain.Phase.APPLYING) {
                val nowW = System.nanoTime()
                val since = applyingSinceNs
                if (since == 0L) applyingSinceNs = nowW
                else if (nowW - since > 20_000_000_000L) {
                    applyingSinceNs = 0L
                    mark("أعاد المحاولة بعد تجمّد")
                    detail("حارس: بقي بحالة (يعدّل) أكثر من 20 ث بلا تنفيذ، أعاد البحث")
                    synchronized(brain) { brain.unstick(nowW) }
                }
            } else applyingSinceNs = 0L
            watchDrift()
            publish()
        }
    }

    /** وضع آمن: يقيس ما كنا سنعدّله بدون أن نعدّل. نقارنه لاحقًا مع قياس الميكروفون. */
    private fun watchDrift() {
        val locked = brain.info.phase == SyncBrain.Phase.LOCKED
        if (!locked || !pc.ui.value.playing) {
            if (pc.driftArmed) pc.disarmDrift()
            return
        }
        if (!pc.driftArmed) {
            driftMax = 0
            pc.armDrift()
            return
        }
        val d = pc.driftMs ?: return
        if (kotlin.math.abs(d) > kotlin.math.abs(driftMax)) driftMax = d
        driftReport = "الآن $d م.ث، الأكبر $driftMax م.ث (للمراقبة فقط، لا يعدّل)"
        val now = System.nanoTime()
        if (now - driftLogNs > 10_000_000_000L) {
            driftLogNs = now
            AppLog.d("drift now=$d max=$driftMax")
        }
    }

    private fun publish(captureText: String? = null, capturing: Boolean? = null) {
        val raw = synchronized(brain) { brain.info }
        val info = when {
            gaveUp -> raw.copy(text = "لم أجد صوتًا مشتركًا بين القناة والصوتية، تأكد أنها لنفس المباراة")
            measuring && calibrating -> raw.copy(text = "يعاير الصوت، اترك تعليقك مسموعًا لثوانٍ…")
            measuring && channelIsMuted -> raw.copy(text = "القناة مكتومة، أسمعها بزر الكتم كي تتم المطابقة")
            measuring -> raw.copy(text = raw.text + " · تعليقك صامت أثناء القياس")
            else -> raw
        }
        val cur = _ui.value
        _ui.value = cur.copy(
            brain = info,
            capture = captureText ?: cur.capture,
            capturing = capturing ?: cur.capturing,
            control = control.status.detail,
            lastAction = lastAction,
            actionsCount = actionsCount,
            timing = timingText(),
            report = reportText(),
        )
    }

    private fun note(text: String) {
        lastAction = text
        actionsCount++
        AppLog.d("action: $text")
        mark(text)
    }

    // ------------------------------------------------------------ التنفيذ

    /** نتحكم بتأخير الصورة بقيمة مطلقة (قائمة الريسيفر)، وإلا بالإيقاف المؤقت. */
    private fun absoluteVideo() = prefs.videoDelayViaMenu && prefs.adbPortFound > 0

    private suspend fun execute(a: SyncBrain.Action) {
        val have = pc.ui.value.delayMs
        // الريسيفر ينسى تأخير الصورة عند مغادرة القناة أو فتح القائمة أو التطبيقات: إن ظهر فرق يساوي تقريبًا التأخير المسجَّل
        // فالتأخير ضاع فعلًا، فنعتبره صفرًا حتى لا نبني الخطوة التالية على رقم قديم
        if (a is SyncBrain.Action.DelayVideo && prefs.directDelayOk && prefs.videoDelayMs >= 1_500 &&
            abs(a.rawOffsetMs - prefs.videoDelayMs) <= 600
        ) {
            detail("الفرق ${a.rawOffsetMs} م.ث يساوي تأخير الصورة المسجَّل ${prefs.videoDelayMs}: الريسيفر نسي التأخير، أعتبره صفرًا")
            note("الريسيفر نسي تأخير الصورة (غادرت القناة؟): أعيد ضبطه")
            prefs.videoDelayMs = 0
            repairUntilNs = 0L
        }
        val repair = System.nanoTime() < repairUntilNs
        detail("قرار: ${when (a) {
            is SyncBrain.Action.DelayVideo -> "فرق موجب ${a.rawOffsetMs} م.ث (صوتك متأخر)"
            is SyncBrain.Action.DelayAudio -> "فرق سالب ${a.ms} م.ث (صوتك سابق)"
        }} | تأخير صوتك الحالي $have | تأخير الصورة المسجَّل ${prefs.videoDelayMs} | وضع إصلاح بعد انقطاع: $repair")
        if (softSynced && (a is SyncBrain.Action.DelayVideo || (a is SyncBrain.Action.DelayAudio && a.ms > 400))) {
            softSynced = false
            lockedAtNs = 0L // التأكيد لم ينجح: العدّاد يتابع
            mark("التأكيد وجد فرقًا أكبر: تعديل إضافي")
        }
        // فرق صغير بعد الانقطاع (حتى 1.5 ث): نصلحه بالصورة والصوت مباشرة ضمن ميزانية صغيرة، بدل ما نتركه أو نكرر التحديث
        val small = repair && a is SyncBrain.Action.DelayVideo && a.rawOffsetMs <= SMALL_LATE_MS && repairBudgetMs >= a.rawOffsetMs
        when (a) {
            is SyncBrain.Action.DelayAudio -> {
                val step = if (absoluteVideo() && !repair && System.nanoTime() >= postCutUntilNs) {
                    DelayPlan.early(a.ms, have, prefs.videoDelayMs, true)
                } else null
                if (step is DelayPlan.Step.Video) applyVideo(step)
                else applyAudioDelta(a.ms, "تأخير صوتك ${a.ms} م.ث")
            }
            is SyncBrain.Action.DelayVideo -> {
                if (have >= a.rawOffsetMs) {
                    // صوتك مؤخَّر أصلًا: يكفي تقليل تأخيره بدل تأخير الصورة
                    applyAudioDelta(-a.rawOffsetMs, "تقليل تأخير صوتك ${a.rawOffsetMs} م.ث")
                } else if (repair && have > 0) {
                    // بعد انقطاع الصوتية: نقلّل ما نستطيع من تأخير صوتنا ولا نلمس الصورة
                    applyAudioDelta(-have, "الصوتية عادت متأخرة: صوتك صار بلا تأخير")
                } else if (repair && !small && (repairRefreshes < 3 || (repairPicMoves >= 1 && repairRefreshes < 8))) {
                    // بعد انقطاع الصوتية نجرّب أولًا التحديث التلقائي للصوتية (كما لو ضغطت التحديث بنفسك) دون لمس الصورة
                    val now = System.nanoTime()
                    if (now - lastRepairRefreshNs > (if (repairRefreshes < 3) 6_000_000_000L else 15_000_000_000L)) {
                        repairRefreshes++
                        lastRepairRefreshNs = now
                        note("الصوتية عادت متأخرة ${a.rawOffsetMs} م.ث: تحديث تلقائي للصوتية ($repairRefreshes)")
                        mark("تحديث تلقائي للصوتية ($repairRefreshes)")
                        detail("تحديث تلقائي ($repairRefreshes): الفرق ${a.rawOffsetMs} م.ث")
                        pc.refresh()
                        // الدماغ بحالة «يعدّل»: لولا هذا السطر يتجاهل كل القياسات التالية ويتجمّد بلا نهاية
                        synchronized(brain) { brain.onAudioShifted(System.nanoTime()) }
                    } else {
                        // ننتظر نتيجة التحديث السابق قبل أي قرار
                        synchronized(brain) { brain.onApplyFailed(now, "ينتظر نتيجة تحديث الصوتية") }
                    }
                } else if (!repair && a.rawOffsetMs > BIG_LATE_MS && bigRefreshes < BIG_LATE_REFRESHES) {
                    // فرق كبير جدًا (نحو 40 ث): تأخير الصورة بهذا القدر يجمّدها قرابة دقيقة، فنجرّب أولًا تحديث الصوتية (ترجع للبث الحي)
                    val now = System.nanoTime()
                    if (now - lastBigRefreshNs > 8_000_000_000L) {
                        bigRefreshes++
                        lastBigRefreshNs = now
                        note("فرق كبير ${a.rawOffsetMs / 1000} ث: تحديث الصوتية قبل لمس الصورة ($bigRefreshes/$BIG_LATE_REFRESHES)")
                        mark("فرق كبير: تحديث الصوتية ($bigRefreshes/$BIG_LATE_REFRESHES)")
                        detail("فرق كبير ${a.rawOffsetMs} م.ث: تحديث الصوتية ($bigRefreshes/$BIG_LATE_REFRESHES) قبل تأخير الصورة")
                        pc.refresh()
                        synchronized(brain) { brain.onAudioShifted(System.nanoTime()) }
                    } else {
                        synchronized(brain) { brain.onApplyFailed(now, "ينتظر نتيجة تحديث الصوتية") }
                    }
                } else if (repair && !small && repairPicMoves >= 1) {
                    // بعد انقطاع: سبق وعدّلنا الصورة مرة، لا نلمسها ثانية؛ نتوقف ونترك المستخدم يقرّر
                    note("بعد الانقطاع لم يتطابق حتى بعد تحديثات الصوتية وتعديل واحد للصورة: توقفت عن لمس الصورة")
                    detail("تثبيت: لا تعديل ثانٍ للصورة بعد الانقطاع (الفرق ${a.rawOffsetMs} م.ث)")
                    synchronized(brain) { brain.onApplyFailed(System.nanoTime(), "لا تعديل ثانٍ للصورة بعد الانقطاع") }
                } else if (absoluteVideo()) {
                    // وصلنا هنا بعد 3 تحديثات والفرق ثابت: هو الفرق الحقيقي لا أثر انقطاع، فنضبط الصورة (بحد 40 ث)
                    if (repair && !small) mark("الفرق ثابت بعد التحديثات: ضبط الصورة")
                    stepInRepair = repair
                    if (repair && !small) repairPicMoves++
                    if (small) repairBudgetMs -= a.rawOffsetMs else if (!repair) repairUntilNs = 0L // تأخير صوتنا لا يكفي: لا بد من الصورة
                    var step = DelayPlan.late(a.rawOffsetMs, a.ms, have, prefs.videoDelayMs, true)
                    // تطابق الصورة والصوت معًا: نحسب تأخير صوتنا المتوقع مع تغيير الصورة (فقط حين يكون تأخير الصورة صفرًا،
                    // فالرقم موثوق) ليأتي التعليق صحيحًا من أول مرة، والقياس التالي يصحّح الباقي
                    if (step is DelayPlan.Step.Video && prefs.videoDelayMs == 0) {
                        val predicted = step.videoMs + have - a.rawOffsetMs
                        if (predicted in 0..1200) step = DelayPlan.Step.Video(step.videoMs, predicted)
                    }
                    if (step is DelayPlan.Step.Video) {
                        residualNote = "(طلبنا صورة ${step.videoMs} م.ث + صوت ${step.audioMs} م.ث لفرق أصلي ${a.rawOffsetMs} م.ث)"
                        detail("خطة: صورة ${step.videoMs} م.ث، صوتك ${step.audioMs} م.ث؛ المتوقع بعدها فرق ≈ 0")
                        awaitingResidual = true
                    }
                    if (step is DelayPlan.Step.Video && step.videoMs > AUTO_VIDEO_MAX_MS) {
                        note("تأخير الصورة المطلوب ${step.videoMs / 1000} ث أكبر من الحد التلقائي ${AUTO_VIDEO_MAX_MS / 1000} ث: لم ألمس الصورة")
                        synchronized(brain) { brain.onApplyFailed(System.nanoTime(), "تأخير الصورة سيتجاوز الحد التلقائي") }
                    } else if (step is DelayPlan.Step.Video) applyVideo(step)
                    else synchronized(brain) {
                        brain.onApplyFailed(System.nanoTime(), "الفرق أكبر من حد تأخير الصورة في الريسيفر")
                    }
                } else {
                    pauseVideo(a)
                }
            }
        }
    }

    /** يضبط تأخير الصورة (وتأخير صوتنا معه)، ثم ينتظر استقرار الريسيفر قبل أن يقيس من جديد. */
    private suspend fun applyVideo(step: DelayPlan.Step.Video) {
        publish()
        val before = prefs.videoDelayMs
        mark("يبدأ ضبط تأخير الصورة")
        control.onStage = { stage -> mark(stage) }
        // نسبي فقط إن كنا واثقين من قيمة الريسيفر؛ وإلا قيمة مطلقة (تصفير ثم الرقم) فيتطابق ما نعرضه مع الواقع
        // نسبي عند الثقة بالقيمة (ضغطات الفرق فقط)، ومصحَّح بقراءة الرقم الحقيقي من القائمة. التصفير فقط لأول مرة أو عند الشك
        val r = control.setVideoDelay(step.videoMs, relativeFrom = before)
        if (!r.ok) {
            videoTrusted = false
            synchronized(brain) { brain.onApplyFailed(System.nanoTime(), "تعذّر ضبط تأخير الصورة: ${r.error}") }
            return
        }
        videoTrusted = true
        detail("الريسيفر: المطلوب ${step.videoMs} م.ث، المطبَّق حسب القائمة ${r.appliedMs} م.ث (قبلها $before)")
        if (step.audioMs != pc.ui.value.delayMs) {
            pc.setDelay(step.audioMs)
            synchronized(brain) { brain.onAudioShifted(System.nanoTime()) }
        }
        extendMeasuring()
        // الريسيفر يجمّد الصورة وصوتها حتى يملأ التأخير الجديد، فلا نقيس قبل ذلك
        // بالأمر المباشر يعيد الريسيفر ملء التأخير كله من الصفر (مقاس: 8 ث تأخير ← انقطاع نحو 17 ث)، فننتظر المجموع
        val settleMs = if (control.lastViaDirect) r.appliedMs.toLong() + 14_000L else (abs(r.appliedMs - before) + SETTLE_MS).toLong()
        val t0 = System.nanoTime()
        synchronized(brain) { brain.onVideoShifted(t0 + settleMs * 1_000_000L) }
        // بدل الانتظار الثابت: نراقب صوت القناة. إن سكت ثم عاد (انتهى التجميد) أو لم يسكت أصلًا نبدأ القياس فورًا
        var sawQuiet = false
        while (System.nanoTime() - t0 < settleMs * 1_000_000L) {
            delay(150)
            val n = System.nanoTime()
            val loud = chanEnv.slice(n - 1_000_000_000L, 50).count { it >= 8f } / 50f
            if (loud < 0.3f) sawQuiet = true
            val waited = n - t0
            if (loud >= 0.9f && (sawQuiet || waited > 1_500_000_000L)) {
                synchronized(brain) { brain.onVideoShifted(n + 500_000_000L) }
                mark("عاد صوت القناة: بدء القياس")
                break
            }
        }
        note("تأخير الصورة صار ${r.appliedMs / 1000.0} ث (" + (if (control.lastViaDirect) "أمر مباشر" else "قائمة الريسيفر" + control.direct.lastReason.let { if (it.isEmpty()) "" else " — $it" }) + ")")
    }

    // اختبار الإيقاف المؤقت من شاشة التشخيص: يعمل في نطاق المحرك كي لا يُلغى إذا تغيّرت الشاشة
    private val _test = MutableStateFlow("")
    val testResult: StateFlow<String> = _test

    @Volatile
    private var testing = false

    fun runPauseTest() {
        if (testing) return
        testing = true
        scope.launch {
            // مهلة للخروج من التطبيق ومشاهدة القناة: الأمر يذهب للتطبيق الظاهر على الشاشة
            for (n in 15 downTo 1) {
                _test.value = "اخرج الآن إلى القناة وراقب الصورة… يبدأ الاختبار بعد $n ث"
                delay(1000)
            }
            _test.value = "جارٍ إرسال أمر الإيقاف… راقب الصورة 5 ثوانٍ"
            _test.value = try {
                control.testPulse()
            } catch (e: Exception) {
                "فشل: ${e.message}"
            }
            testing = false
        }
    }

    /**
     * مزامنة يدوية بنقرتين: [offsetMs] = كم يتأخر التعليق عن القناة كما سمعه المستخدم (يتضمن تأخير صوتنا الحالي).
     * إن كان تأخير صوتنا الحالي يكفي نقلّله، وإلا نوقف الريسيفر (offset + 400) ثم نؤخّر صوتنا 400 ليتطابقا،
     * ويبقى هامش 400 م.ث للضبط الدقيق بالزرين ±0.1.
     */
    fun manualOffset(offsetMs: Int) {
        tapUntilNs = 0L
        manualDone = true
        scope.launch {
            val over = 400
            val have = pc.ui.value.delayMs
            when {
                offsetMs < 150 -> note("الفرق المقاس صغير جدًا (${offsetMs} م.ث): لا تغيير")
                offsetMs > 60_000 -> note("الفرق المقاس كبير جدًا: أعد المحاولة")
                have >= offsetMs -> {
                    pc.setDelay(have - offsetMs)
                    note("يدوي: تقليل تأخير صوتك ${offsetMs} م.ث")
                }
                absoluteVideo() -> {
                    // الصورة تتأخر عبر قائمة الريسيفر بخطوات 0.5 ث: نضيف الفرق المقاس إلى التأخير الحالي،
                    // ويُعوَّض الفائض (بسبب التقريب لأعلى) بتأخير صوتنا.
                    val addMs = DelayPlan.roundUp(offsetMs)
                    val base = prefs.videoDelayMs
                    val r = control.setVideoDelay(base + addMs, relativeFrom = base)
                    videoTrusted = r.ok
                    if (!r.ok) {
                        note("تعذّر ضبط تأخير الصورة: ${r.error}")
                    } else {
                        val extra = addMs - offsetMs
                        pc.setDelay((have + extra + prefs.calibMs).coerceIn(0, PlayerController.MAX_DELAY_MS))
                        note("يدوي: تأخير الصورة صار ${r.appliedMs / 1000.0} ث (قائمة الريسيفر)")
                    }
                }
                else -> {
                    val r = control.pauseFor((offsetMs + over).toLong())
                    if (!r.ok) {
                        note("تعذّر التحكم بالريسيفر: ${r.error}")
                    } else {
                        pc.setDelay((have + over + prefs.calibMs).coerceIn(0, PlayerController.MAX_DELAY_MS))
                        note("يدوي: تأخير الصورة ${offsetMs + over} م.ث")
                    }
                }
            }
            publish()
        }
    }

    /** إعادة تأخير الصورة في الريسيفر إلى صفر. */
    fun resetVideoDelay() {
        scope.launch {
            val r = control.setVideoDelay(0)
            videoTrusted = r.ok
            prefs.videoDelayMs = 0 // القيمة المعروضة بالوحة تُصفَّر دائمًا بعد الإيقاف الكامل
            pendingVideoMs = -1
            note(if (r.ok) "تأخير الصورة صُفّر" else "تعذّر التصفير: ${r.error}")
            publish()
        }
    }

    private fun applyAudioDelta(deltaMs: Int, text: String) {
        val target = pc.ui.value.delayMs + deltaMs
        if (target > PlayerController.MAX_DELAY_MS || target < 0) {
            synchronized(brain) { brain.onApplyFailed(System.nanoTime(), "تأخير الصوت المطلوب خارج الحد المسموح") }
            return
        }
        detail("تعديل صوتك: ${pc.ui.value.delayMs} → $target م.ث (فرق $deltaMs)")
        pc.setDelay(target)
        extendMeasuring()
        synchronized(brain) { brain.onAudioShifted(System.nanoTime()) }
        note(text)
        // تعديل صغير مضبوط على صوتنا: هو التعديل الأخير فعليًا، والقياس بعده للتأكيد فقط
        if (kotlin.math.abs(deltaMs) <= 400) {
            mark("✓ التعديل النهائي مطبّق (${deltaMs} م.ث) والتأكيد جارٍ")
            // المزامنة تمّت فعليًا الآن: نوقف العدّاد ونعرض «تمت المزامنة»، والقياس التالي للتأكيد فقط
            if (lockedAtNs == 0L) { lockedAtNs = System.nanoTime(); softSynced = true }
        }
    }

    /** أوقفنا العدّاد عند التعديل النهائي، والتأكيد جارٍ. يُلغى إن احتاج القياس التالي تعديلًا كبيرًا. */
    @Volatile private var softSynced = false

    private suspend fun pauseVideo(a: SyncBrain.Action.DelayVideo) {
        publish()
        val r = control.pauseFor(a.ms.toLong())
        if (!r.ok) {
            synchronized(brain) { brain.onApplyFailed(System.nanoTime(), "تعذّر التحكم بالريسيفر: ${r.error}") }
            return
        }
        // تحقق: صوت القناة يجب أن يسكت أثناء الإيقاف، وإلا فالأمر لم يصل للمشغّل
        val from = r.startNs + 800_000_000L
        val count = ((r.resumeNs - r.startNs - 1_100_000_000L) / EnvelopeStore.BUCKET_NS).toInt()
        if (count >= 10) {
            val seg = chanEnv.slice(from, count)
            val quiet = seg.count { it < 8f }.toFloat() / seg.size
            if (quiet < 0.8f) {
                synchronized(brain) {
                    brain.onApplyFailed(
                        System.nanoTime(),
                        "أمر الإيقاف لم يوقف القناة؛ غيّر زر الإيقاف أو طريقة التحكم من الإعدادات",
                    )
                }
                return
            }
        }
        extendMeasuring()
        synchronized(brain) { brain.onVideoShifted(r.resumeNs + 500_000_000L) }
        note("تأخير الصورة ${a.ms} م.ث")
    }

    // ------------------------------------------------------------ التقاط صوت القناة

    private fun requestPermissionScreen() {
        try {
            ctx.startActivity(
                Intent(ctx, CaptureProjectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            AppLog.d("cannot launch permission activity: $e")
        }
    }

    private suspend fun captureLoop() {
        var askedOnce = false
        var echoFailures = 0
        while (currentCoroutineContext().isActive && _ui.value.enabled) {
            // إن توفّر Echo لا نرجع للطرق القديمة أبدًا: على هذه الأجهزة تعطي صمتًا وتبدو كأنها تعمل
            if (prepareEcho()) {
                var received = false
                try {
                    echoCapture { received = true }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.d("echo capture error: $e")
                    echoError = e.message ?: e.javaClass.simpleName
                    publish(captureText = "انقطع التقاط Echo: $echoError", capturing = false)
                }
                usingEcho = false
                echoFailures = if (received) 0 else echoFailures + 1
                synchronized(brain) { brain.onChannelRestart(System.nanoTime()) }
                delay((1_500L * echoFailures.coerceAtLeast(1)).coerceAtMost(10_000L))
                continue
            }
            val mic = prefs.captureFromMic
            val granted = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            val projection = CaptureHolder.projection
            if (!granted || (!mic && projection == null)) {
                publish(captureText = if (!granted) "يلزم إذن تسجيل الصوت" else "يلزم إذن التقاط صوت القناة", capturing = false)
                if (!askedOnce && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    askedOnce = true
                    requestPermissionScreen()
                }
                delay(2_000)
                continue
            }
            if (mic) startMicService()
            val rec = buildRecord(projection, mic)
            if (rec == null) {
                publish(captureText = "تعذّر فتح التقاط الصوت على هذا الجهاز", capturing = false)
                delay(5_000)
                continue
            }
            try {
                rec.startRecording()
                publish(
                    captureText = if (mic) "يلتقط من الميكروفون"
                    else "الطريقة القديمة (قد تعطي صمتًا)، نفّذ «طلب وصول الريسيفر»",
                    capturing = true,
                )
                readLoop(rec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("capture error: $e")
                publish(captureText = "انقطع الالتقاط، يعيد المحاولة…", capturing = false)
            } finally {
                try {
                    rec.stop()
                } catch (_: Exception) {
                }
                rec.release()
            }
            synchronized(brain) { brain.onChannelRestart(System.nanoTime()) }
            delay(1_000)
        }
    }

    /**
     * يوقف التقاط Echo مؤقتًا ليتركه لتطبيق آخر (يحتاج المصدر نفسه، وإلا تظهر «Address already in use»).
     * يُستأنف تلقائيًا بعد [ms] ما دامت المزامنة مفعّلة.
     */
    fun releaseCaptureFor(ms: Long) {
        val j = captureJob ?: return
        if (!j.isActive) return
        j.cancel()
        usingEcho = false
        AppLog.d("echo capture released for $ms ms")
        scope.launch {
            delay(ms)
            if (_ui.value.enabled && captureJob === j) captureJob = scope.launch { captureLoop() }
        }
    }

    private fun echoAvailable() = prefs.captureEcho && prefs.adbPortFound > 0

    private var lastPortSearchNs = 0L

    /** مثل [echoAvailable]، لكن يحاول أولًا إيجاد منفذ الريسيفر إن لم يكن محفوظًا (مرة كل 30 ث على الأكثر). */
    private suspend fun prepareEcho(): Boolean {
        if (!prefs.captureEcho) return false
        if (prefs.adbPortFound > 0) return true
        val now = System.nanoTime()
        if (lastPortSearchNs != 0L && now - lastPortSearchNs < 30_000_000_000L) return false
        lastPortSearchNs = now
        return control.ensureAdbPort()
    }

    private suspend fun echoCapture(onData: () -> Unit) {
        publish(
            captureText = echoError?.let { "يعيد محاولة Echo، آخر خطأ: $it" } ?: "يفتح التقاط Echo…",
            capturing = false,
        )
        var env: EchoEnvelope? = null
        var feed: PcmFeed? = null
        control.streamEcho(
            onStart = { rate, ch ->
                usingEcho = true
                echoError = null
                env = EchoEnvelope(rate, ch) { t, v -> chanEnv.put(t, v) }
                // أزمنة القراءة متذبذبة: نقدّر الساعة من أفضل 250 دفعة (5 ثوانٍ)
                feed = PcmFeed(rate, ch, chanPcm, clockWindow = 250)
                val khz = if (rate % 1000 == 0) "${rate / 1000}" else "${rate / 1000.0}"
                publish(captureText = "يعمل (Echo ${khz}k ${if (ch == 1) "مونو" else "ستيريو"})", capturing = true)
            },
            onChunk = { endNs, pcm, n ->
                if (!_ui.value.enabled) throw CancellationException("autosync stopped")
                onData()
                feed?.add(endNs, pcm, n)
                if (env?.add(endNs, pcm, n) == true) {
                    if (measuring) mark("انقطع التقاط صوت القناة")
                    synchronized(brain) { brain.onChannelRestart(endNs) }
                }
            },
        )
    }

    private fun startMicService() {
        try {
            ContextCompat.startForegroundService(
                ctx, Intent(ctx, CaptureService::class.java).putExtra(CaptureService.EXTRA_MIC_ONLY, true)
            )
        } catch (e: Exception) {
            AppLog.d("mic service failed: $e")
        }
    }

    private suspend fun readLoop(rec: AudioRecord) {
        val chunk = RATE / EnvelopeStore.BUCKETS_PER_SEC
        val buf = ShortArray(chunk)
        var last = System.nanoTime()
        val feed = PcmFeed(RATE, 1, chanPcm, clockWindow = 100)
        // إن توفّر Echo أثناء الالتقاط القديم (بعد منح الوصول) نخرج لننتقل إليه
        while (scope.isActive && _ui.value.enabled && !echoAvailable()) {
            var got = 0
            while (got < chunk) {
                val r = rec.read(buf, got, chunk - got)
                if (r < 0) throw IllegalStateException("خطأ قراءة الصوت ($r)")
                if (r == 0) delay(5)
                got += r
            }
            var sq = 0.0
            for (s in buf) sq += s.toDouble() * s
            val now = System.nanoTime()
            // فجوة طويلة بين قراءتين = انقطع الالتقاط فعليًا
            if (now - last > 600_000_000L) synchronized(brain) { brain.onChannelRestart(now) }
            last = now
            chanEnv.put(now - EnvelopeStore.BUCKET_NS, sqrt(sq / chunk).toFloat())
            feed.add(now, buf, chunk)
        }
    }

    private fun buildRecord(mp: MediaProjection?, mic: Boolean): AudioRecord? = try {
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        val b = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(RATE * 2)
        if (mic || mp == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            b.setAudioSource(MediaRecorder.AudioSource.MIC)
        } else {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid()) // لا نلتقط صوتنا نحن
                .build()
            b.setAudioPlaybackCaptureConfig(cfg)
        }
        val rec = b.build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            null
        } else rec
    } catch (e: Exception) {
        AppLog.d("buildRecord failed: $e")
        null
    }
}
