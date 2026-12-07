@file:OptIn(UnstableApi::class)

package app.sadasync.player

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.sadasync.data.AudioSource
import app.sadasync.data.Prefs
import app.sadasync.data.SourceGroups
import app.sadasync.data.SourceRepository
import app.sadasync.R
import androidx.media3.datasource.RawResourceDataSource
import app.sadasync.sync.EnvelopeStore
import app.sadasync.sync.PcmStore
import app.sadasync.util.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.min

data class PlayerUi(
    val playing: Boolean = false,
    val source: AudioSource? = null,
    val delayMs: Int = 0,
    val myAudio: Boolean = true,
    val status: String = "",
    val syncStatus: String = "",
    val volumePct: Int = 100,
)

/**
 * غلاف حول ExoPlayer. كل الاستدعاءات على الخيط الرئيسي (setDelay يحوّل نفسه إليه).
 * - الصوت يُشغَّل بدون طلب Audio Focus حتى لا يوقف صوت تطبيق القنوات.
 * - يخرج على مسار المنبّه حتى يمكن كتم القناة (مسار الوسائط) ويبقى التعليق مسموعًا.
 * - التأخير الموجب عبر DelayAudioProcessor، والسالب (تقديم) عبر seek في المصادر القابلة للتقديم.
 */
class PlayerController(
    private val app: Context,
    private val prefs: Prefs,
    private val sources: SourceRepository,
) {
    companion object {
        const val MIN_DELAY_MS = -10_000
        const val MAX_DELAY_MS = DelayAudioProcessor.MAX_DELAY_MS
        private const val STALL_MS = 6_000L
        private const val MAX_STALL_MS = 20_000L
        private const val MAX_RETRY_MS = 10_000L
        private const val RETRY_MS = 2_000L
        private const val MAX_RETRIES = 6
    }

    /** يُستدعى عند أي اضطراب في صوتنا (بدء تشغيل، تحميل، استئناف) ليعيد المزامنة قياسه. */
    @Volatile
    var onDisturbed: (() -> Unit)? = null

    val delayProcessor = DelayAudioProcessor()
    val refEnvelope = EnvelopeStore()
    val refPcm = PcmStore()

    private val handler = Handler(Looper.getMainLooper())

    /** تحديث تلقائي للصوتية عند انقطاعها: عدد المحاولات المتتالية دون نجاح. */
    private var retries = 0

    /** اشتغلت الصوتية مرة على الأقل: أي انقطاع بعدها سببه الشبكة غالبًا، فنستمر بالمحاولة حتى ترجع. */
    private var wasReady = false
    private val retry = Runnable { reload() }
    private var player: ExoPlayer? = null

    // ---------- مراقبة انجراف الصوتية (وضع آمن: قياس وعرض فقط، لا تعديل) ----------
    // الانجراف = ما مرّ من وقت الجهاز − ما تقدّم من موقع الصوت. موجب = صوتنا صار متأخرًا بهذا المقدار.
    private var driftWallNs = 0L
    private var driftPosMs = 0L
    @Volatile var driftArmed = false
        private set
    @Volatile var driftMs: Int? = null
        private set
    private val driftTick = object : Runnable {
        override fun run() {
            val p = player
            if (driftArmed && p != null) {
                val wall = (System.nanoTime() - driftWallNs) / 1_000_000L
                val pos = p.currentPosition - driftPosMs
                driftMs = (wall - pos).toInt()
            }
            if (driftArmed) handler.postDelayed(this, 1000)
        }
    }

    /** يثبّت نقطة المقارنة عند تثبّت المزامنة. يُهمَل إن لم يكن الصوت شغّالًا فعلًا. */
    fun armDrift() = onMain {
        val p = player ?: return@onMain
        if (!_ui.value.playing || p.playbackState != Player.STATE_READY || !p.isPlaying) return@onMain
        driftWallNs = System.nanoTime()
        driftPosMs = p.currentPosition
        driftMs = 0
        if (!driftArmed) {
            driftArmed = true
            handler.postDelayed(driftTick, 1000)
        }
    }

    /** أي قفزة بالموقع (إعادة تحميل، تقديم، تبديل مصدر) تُبطل المقارنة؛ القياس بالميكروفون يعيدها. */
    fun disarmDrift() {
        driftArmed = false
        driftMs = null
        handler.removeCallbacks(driftTick)
    }

    private val _ui = MutableStateFlow(
        PlayerUi(source = sources.find(prefs.lastSourceId), delayMs = prefs.delayMs, volumePct = prefs.myVolumePct)
    )
    val ui: StateFlow<PlayerUi> = _ui

    init {
        delayProcessor.envelopeSink = refEnvelope
        delayProcessor.pcmSink = refPcm
        delayProcessor.delayMs = prefs.delayMs.coerceAtLeast(0)
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else handler.post(block)
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }

        val sink = DefaultAudioSink.Builder(app)
            .setAudioProcessors(arrayOf<AudioProcessor>(delayProcessor))
            .build()
        // مشغّل صوت فقط: لا نحتاج مصيّر فيديو
        val renderers = RenderersFactory { eventHandler, _, audioListener, _, _ ->
            arrayOf<Renderer>(
                MediaCodecAudioRenderer(app, MediaCodecSelector.DEFAULT, eventHandler, audioListener, sink)
            )
        }
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent("SadaSync/1.0")
        val p = ExoPlayer.Builder(app, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(app, http)))
            .build()
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_ALARM)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            /* handleAudioFocus = */ false,
        )
        p.setWakeMode(C.WAKE_MODE_NETWORK)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_BUFFERING -> {
                        // تحميل طال: نحدّث الرابط بدل أن نبقى معلّقين
                        scheduleRetry((STALL_MS + retries * 2_000L).coerceAtMost(MAX_STALL_MS))
                        _ui.update { it.copy(status = "جارٍ التحميل…") }
                        onDisturbed?.invoke()
                    }
                    Player.STATE_READY -> {
                        handler.removeCallbacks(retry)
                        retries = 0
                        wasReady = true
                        _ui.update { it.copy(status = "يعمل") }
                        onDisturbed?.invoke()
                    }
                    Player.STATE_ENDED -> {
                        handler.removeCallbacks(retry)
                        // بث مباشر "انتهى" = قُطع الاتصال: نعيد تحميله
                        if (_ui.value.playing && p.isCurrentMediaItemLive) {
                            scheduleRetry(RETRY_MS)
                            return
                        }
                        _ui.update { it.copy(playing = false, status = "انتهى") }
                        stopService()
                    }
                    else -> Unit
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                disarmDrift()
            }

            override fun onPlayerError(error: PlaybackException) {
                AppLog.d("player error: ${error.errorCodeName} ${error.message}")
                // نبقي حالة "يعمل" كي لا تضيع قيمة التأخير، ونعيد تحميل الصوتية نفسها
                if (_ui.value.playing && canRetry()) {
                    _ui.update { it.copy(status = "انقطعت الصوتية، يعيد تحديثها…") }
                    scheduleRetry((RETRY_MS * (retries + 1)).coerceAtMost(MAX_RETRY_MS))
                    return
                }
                handler.removeCallbacks(retry)
                _ui.update { it.copy(playing = false, status = "تعذّر التشغيل (${error.errorCodeName})") }
                stopService()
            }
        })
        player = p
        return p
    }

    private fun scheduleRetry(afterMs: Long) {
        handler.removeCallbacks(retry)
        if (canRetry()) handler.postDelayed(retry, afterMs)
    }

    /** رابط لم يعمل أبدًا نتوقف عنه بعد [MAX_RETRIES] محاولات. */
    private fun canRetry() = wasReady || retries < MAX_RETRIES

    private fun reload() {
        val p = player ?: return
        if (!_ui.value.playing || p.mediaItemCount == 0) return
        retries++
        disarmDrift()
        AppLog.d("reload audio ($retries)")
        p.stop()
        // البث المباشر يرجع لآخر لحظة؛ الملف المسجّل يكمل من مكانه
        if (p.isCurrentMediaItemLive) p.seekToDefaultPosition()
        p.prepare()
        p.playWhenReady = true
    }

    /** زر "تحديث الصوتية": يعيد تحميل الرابط الشغّال مع إبقاء التأخير. */
    fun refresh() = onMain {
        handler.removeCallbacks(retry)
        retries = 0
        reload()
    }

    // ---------- التحكم ----------

    fun play(src: AudioSource) = onMain {
        handler.removeCallbacks(retry)
        retries = 0
        wasReady = false
        disarmDrift()
        val p = ensurePlayer()
        AppLog.d("play ${src.name}")
        val silent = src.url == SourceGroups.SILENCE_URL
        p.setMediaItem(
            if (silent) MediaItem.fromUri(RawResourceDataSource.buildRawResourceUri(R.raw.silence))
            else MediaItem.fromUri(src.url)
        )
        p.repeatMode = if (silent) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        ensureAlarmStreamAudible()
        applyVolume()
        p.prepare()
        p.playWhenReady = true
        prefs.lastSourceId = src.id
        _ui.update { it.copy(playing = true, source = src, status = "جارٍ التحميل…") }
        onDisturbed?.invoke()
        startService()
    }

    fun stop() = onMain {
        handler.removeCallbacks(retry)
        disarmDrift()
        player?.let {
            it.stop()
            it.clearMediaItems()
        }
        _ui.update { it.copy(playing = false, status = "متوقف") }
        stopService()
    }

    fun toggle() {
        if (_ui.value.playing) stop()
        else (_ui.value.source ?: sources.all.value.firstOrNull())?.let { play(it) }
    }

    /** يختار مصدرًا دون تشغيله (أو يبدّل التشغيل إليه إن كان يعمل). */
    fun select(src: AudioSource) {
        if (_ui.value.playing) {
            play(src)
        } else {
            prefs.lastSourceId = src.id
            _ui.update { it.copy(source = src) }
        }
    }

    fun cycleSource(dir: Int) {
        val list = sources.all.value
        if (list.isEmpty()) return
        val cur = list.indexOfFirst { it.id == _ui.value.source?.id }
        val next = if (cur < 0) 0 else (cur + dir + list.size) % list.size
        select(list[next])
    }

    fun nudgeDelay(deltaMs: Int) = setDelay(_ui.value.delayMs + deltaMs)

    fun setDelay(ms: Int) = onMain {
        val new = ms.coerceIn(MIN_DELAY_MS, MAX_DELAY_MS)
        val old = _ui.value.delayMs
        if (new == old) return@onMain

        // الجزء السالب من التأخير = تقديم الصوت بالقفز للأمام في المصدر
        val advance = -min(new, 0) - (-min(old, 0))
        val p = player
        if (advance != 0 && p != null) {
            disarmDrift()
            if (p.isCurrentMediaItemSeekable) {
                p.seekTo((p.currentPosition + advance).coerceAtLeast(0))
            } else {
                _ui.update { it.copy(syncStatus = "هذا المصدر لا يدعم تقديم الصوت") }
            }
        }
        delayProcessor.delayMs = new.coerceAtLeast(0)
        prefs.delayMs = new
        _ui.update { it.copy(delayMs = new) }
    }

    /** منحنى مريح للأذن: مربّع النسبة (50% ≈ -12 dB). */
    private fun volFor(on: Boolean, pct: Int): Float = if (on) (pct / 100f) * (pct / 100f) else 0f

    /** كتم مؤقت للتعليق أثناء القياس (لأن التقاط Echo يسمعه). لا يغيّر اختيار المستخدم. */
    private var measureMuted = false

    private fun applyVolume() {
        player?.volume = volFor(_ui.value.myAudio && !measureMuted, _ui.value.volumePct)
    }

    fun setMeasureMute(on: Boolean) = onMain {
        measureMuted = on
        applyVolume()
    }

    private fun ensureAlarmStreamAudible() {
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val want = (am.getStreamMaxVolume(AudioManager.STREAM_ALARM) * 7 + 9) / 10
            if (am.getStreamVolume(AudioManager.STREAM_ALARM) < want) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, want, 0)
            }
        } catch (e: Exception) {
            AppLog.d("alarm volume: $e")
        }
    }

    fun setMyAudio(on: Boolean) = onMain {
        _ui.update { it.copy(myAudio = on) }
        applyVolume()
    }

    fun setVolumePct(pct: Int) = onMain {
        val v = pct.coerceIn(0, 100)
        prefs.myVolumePct = v
        _ui.update { it.copy(volumePct = v, myAudio = v > 0 && (it.myAudio || it.volumePct != v)) }
        applyVolume()
    }

    fun nudgeVolume(delta: Int) = setVolumePct(_ui.value.volumePct + delta)

    fun toggleMyAudio() = setMyAudio(!_ui.value.myAudio)

    fun setSyncStatus(text: String) {
        _ui.update { it.copy(syncStatus = text) }
    }

    private fun startService() {
        try {
            ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java))
        } catch (e: Exception) {
            // بعض الأجهزة تمنع بدء خدمة أمامية من الخلفية؛ التشغيل يستمر بدونها
            AppLog.d("foreground service not started: $e")
        }
    }

    private fun stopService() {
        app.stopService(Intent(app, PlaybackService::class.java))
    }
}
