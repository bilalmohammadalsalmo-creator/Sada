@file:OptIn(UnstableApi::class)

package app.sadasync.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import app.sadasync.sync.EnvelopeStore
import app.sadasync.sync.PcmFeed
import app.sadasync.sync.PcmStore
import java.nio.ByteBuffer
import kotlin.math.sqrt

/**
 * معالج صوت يؤخّر الصوت بمقدار [delayMs] عبر ذاكرة حلقية (حتى 30 ثانية).
 * هذه هي الطريقة الوحيدة لتأخير بث مباشر لا يمكن "الرجوع" فيه.
 * كما يسجّل غلاف الشدة (بعد التأخير) في [envelopeSink] لاستخدامه في المزامنة التلقائية.
 */
class DelayAudioProcessor : BaseAudioProcessor() {
    companion object {
        const val MAX_DELAY_MS = 30_000
    }

    @Volatile var delayMs: Int = 0
    @Volatile var envelopeSink: EnvelopeStore? = null

    /** موجة صوتنا (بعد التأخير) لمطابقتها مع صوت القناة. */
    @Volatile var pcmSink: PcmStore? = null
    private var pcmFeed: PcmFeed? = null

    private var ring = ByteArray(0)
    private var pos = 0
    private var sampleRate = 44100
    private var frameSize = 4

    // حالة تسجيل الغلاف
    private var bucketFrames = 882
    private var accSq = 0.0
    private var accN = 0
    private var anchorNs = 0L
    private var frameIndex = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate
        frameSize = inputAudioFormat.bytesPerFrame
        bucketFrames = sampleRate / EnvelopeStore.BUCKETS_PER_SEC
        ring = ByteArray(sampleRate * frameSize * (MAX_DELAY_MS / 1000 + 1))
        pcmFeed = pcmSink?.let { PcmFeed(sampleRate, frameSize / 2, it) }
        resetState()
        return inputAudioFormat
    }

    // مخزنان مؤقتان يُعاد استعمالهما بدل إنشاء مصفوفتين جديدتين لكل دفعة صوت
    private var scratchIn = ByteArray(0)
    private var scratchOut = ByteArray(0)

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        if (scratchIn.size < n) {
            scratchIn = ByteArray(n)
            scratchOut = ByteArray(n)
        }
        val src = scratchIn
        val dst = scratchOut
        inputBuffer.get(src, 0, n)
        val out = replaceOutputBuffer(n)

        val cap = ring.size
        val delayFrames = (delayMs.coerceIn(0, MAX_DELAY_MS).toLong() * sampleRate / 1000).toInt()
        val w = pos
        var r = w - delayFrames * frameSize
        if (r < 0) r += cap

        // نكتب الدفعة كلها في الذاكرة الحلقية (نسخ كتلي، قطعتان عند الالتفاف) ثم نقرأ المتأخر منها.
        // النتيجة مطابقة للنسخ بايتًا بايتًا لأن الحلقة أكبر بكثير من التأخير + الدفعة.
        val first = minOf(n, cap - w)
        System.arraycopy(src, 0, ring, w, first)
        if (first < n) System.arraycopy(src, first, ring, 0, n - first)
        pos = (w + n) % cap

        val rFirst = minOf(n, cap - r)
        System.arraycopy(ring, r, dst, 0, rFirst)
        if (rFirst < n) System.arraycopy(ring, 0, dst, rFirst, n - rFirst)

        out.put(dst, 0, n)
        out.flip()
        tap(dst, n)
    }

    override fun onFlush() {
        ring.fill(0)
        resetState()
    }

    override fun onReset() {
        ring = ByteArray(0)
        resetState()
    }

    private fun resetState() {
        pos = 0
        accSq = 0.0
        accN = 0
        anchorNs = 0L
        frameIndex = 0L
        pcmFeed?.reset()
    }

    /** يحسب RMS للقناة الأولى لكل 20ms ويسجله مع زمنه التقديري على ساعة nanoTime. */
    private fun tap(b: ByteArray, len: Int) {
        val sink = envelopeSink ?: return
        if (anchorNs == 0L) anchorNs = System.nanoTime()
        pcmFeed?.let { feed ->
            val samples = ShortArray(len / 2) { k ->
                ((b[k * 2 + 1].toInt() shl 8) or (b[k * 2].toInt() and 0xFF)).toShort()
            }
            val endFrame = frameIndex + len / frameSize
            feed.add(anchorNs + endFrame * 1_000_000_000L / sampleRate, samples, samples.size)
        }
        var i = 0
        while (i + 1 < len) {
            val s = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xFF)).toShort().toInt()
            accSq += s.toDouble() * s
            accN++
            if (accN >= bucketFrames) {
                val t = anchorNs + frameIndex * 1_000_000_000L / sampleRate
                sink.put(t, sqrt(accSq / accN).toFloat())
                accSq = 0.0
                accN = 0
            }
            frameIndex++
            i += frameSize
        }
        // لو تأخر التشغيل عن الساعة (انقطاع/تحميل) نعيد التثبيت حتى لا ينجرف الزمن
        val expected = anchorNs + frameIndex * 1_000_000_000L / sampleRate
        val now = System.nanoTime()
        if (now - expected > 500_000_000L) {
            anchorNs = now
            frameIndex = 0L
        }
    }
}
