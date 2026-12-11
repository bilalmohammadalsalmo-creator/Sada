package app.sadasync.subs

import app.sadasync.App
import app.sadasync.overlay.PanelAccessibilityService
import app.sadasync.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.NetworkInterface
import java.security.SecureRandom
import kotlin.math.abs

/**
 * مُنسّق الترجمة: يقرأ البرنامج من الـ EPG، يجلب ملف ترجمة جاهز (SubDL)، يترجمه بـ Gemini إن لم تكن عربية،
 * ثم يقفل على موضع الفيلم بمقارنة كلام الصوت الملتقط (Echo) بأوقات الأسطر، ويعرض السطر الحالي فوق القناة.
 * لم يُجمَّع ولم يُجرَّب على جهاز.
 */
class SubsEngine(private val app: App) {
    data class Ui(
        val on: Boolean = false,
        val status: String = "متوقفة",
        val title: String = "",
        val locked: Boolean = false,
        val cues: Int = 0,
        val translated: Int = 0,
    )

    private class Session(val key: String, val guess: Guess, val startMs: Long?) {
        @Volatile var cues: List<Cue> = emptyList()
        @Volatile var tr: Array<String?> = emptyArray()
        @Volatile var anchorNs: Long = 0
        @Volatile var anchorPosMs: Long = 0
        @Volatile var scale: Double = 1.0
        @Volatile var retryAtMs: Long = 0
        @Volatile var locked = false
        @Volatile var misses = 0
        @Volatile var failedLocks = 0
        @Volatile var pendingAnchor: Long? = null
        @Volatile var lang = ""
        var job: Job? = null
    }

    /** ذاكرة حلقية للصوت أحادي بمعدل 8 كيلوهرتز (آخر دقيقتين). */
    private class Ring {
        val rate = 8000
        private val buf = ShortArray(rate * 120)
        private var len = 0
        @Volatile var endNs = 0L
        private var acc = 0L
        private var cnt = 0
        private var phase = 0
        private var srcRate = 48000
        private var ch = 2

        @Synchronized fun reset(srcRate: Int, ch: Int) { len = 0; acc = 0; cnt = 0; phase = 0; this.srcRate = srcRate; this.ch = ch }

        @Synchronized fun add(endNs: Long, pcm: ShortArray, n: Int) {
            val frames = n / ch
            // انقطاع الالتقاط: نبدأ من جديد كي لا نلصق نافذتين غير متصلتين
            val expectedNs = frames * 1_000_000_000L / srcRate
            if (this.endNs != 0L && abs((endNs - this.endNs) - expectedNs) > 400_000_000L) len = 0
            for (f in 0 until frames) {
                var s = 0
                for (c in 0 until ch) s += pcm[f * ch + c].toInt()
                acc += s / ch; cnt++
                phase += rate
                if (phase >= srcRate) {
                    phase -= srcRate
                    val v = (acc / cnt).toInt().coerceIn(-32768, 32767).toShort()
                    acc = 0; cnt = 0
                    if (len == buf.size) { System.arraycopy(buf, 1, buf, 0, buf.size - 1); len-- }
                    buf[len++] = v
                }
            }
            this.endNs = endNs
        }

        @Synchronized fun seconds(): Int = len / rate

        /** آخر [sec] ثانية مع زمن نهايتها. */
        @Synchronized fun last(sec: Int): Pair<ShortArray, Long> {
            val n = minOf(len, sec * rate)
            return buf.copyOfRange(len - n, len) to endNs
        }
    }

    val prefs = SubsPrefs(app)
    private val store = SubStore(app.filesDir)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ring = Ring()
    private val epg = EpgReader { cmd, t -> app.autoSync.control.adbShellOnce(cmd, t) }

    private val _ui = MutableStateFlow(Ui(on = prefs.enabled))
    val ui: StateFlow<Ui> = _ui
    val configUrl = MutableStateFlow<String?>(null)
    private var cfg: ConfigServer? = null

    @Volatile private var session: Session? = null
    @Volatile private var geminiBackoffUntil = 0L
    private var jobs: List<Job> = emptyList()
    private var lastShown = ""

    private fun status(s: String) { _ui.update { it.copy(status = s) } }

    // ------------------------------------------------------------------ تشغيل/إيقاف

    fun start() {
        if (jobs.isNotEmpty()) return
        prefs.enabled = true
        _ui.update { it.copy(on = true, status = "يبدأ…") }
        jobs = listOf(
            scope.launch(Dispatchers.IO) { watchEpg() },
            scope.launch(Dispatchers.IO) { captureLoop() },
            scope.launch(Dispatchers.Default) { alignLoop() },
            scope.launch(Dispatchers.Default) { displayLoop() },
        )
    }

    fun stop() {
        prefs.enabled = false
        jobs.forEach { it.cancel() }
        jobs = emptyList()
        session?.job?.cancel()
        session = null
        overlay()?.show("")
        _ui.value = Ui(on = false)
    }

    fun nudge(deltaMs: Int) { prefs.offsetMs = prefs.offsetMs + deltaMs }

    private fun overlay() = PanelAccessibilityService.instance?.subtitles

    // ------------------------------------------------------------------ EPG

    private suspend fun watchEpg() {
        while (scope.isActive) {
            try {
                if (!prefs.ready) {
                    status("أدخل مفتاحَي SubDL وGemini من الإعدادات")
                } else if (app.autoSync.running) {
                    status("أوقف «المزامنة التلقائية» أولًا: الالتقاط مشترك")
                } else {
                    val now = epg.now()
                    if (now == null) status("لم أقرأ اسم البرنامج (جرّب اختبار EPG من التشخيص)")
                    else onProgram(now)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("subs epg: $e")
            }
            delay(15_000)
        }
    }

    private fun onProgram(now: EpgReader.Now) {
        var g = TitleGuess.parse(now.title)
        if (g.season == null && now.season != null) g = g.copy(season = now.season)
        if (g.episode == null && now.episode != null) g = g.copy(episode = now.episode)
        val key = "${now.channel}|${now.title}|${now.startMs}"
        val cur = session
        if (cur?.key == key) {
            // فشل سابق بسبب خطأ شبكة/حد استخدام: نعيد المحاولة بعد مهلة، دون تكرار طلبات عند «لا توجد ترجمة»
            if (cur.cues.isEmpty() && cur.job?.isActive != true && cur.retryAtMs > 0 && System.currentTimeMillis() >= cur.retryAtMs) {
                cur.retryAtMs = 0
                launchPrepare(cur, now)
            }
            return
        }
        session?.job?.cancel()
        overlay()?.show("")
        lastShown = ""
        val s = Session(key, g, now.startMs)
        session = s
        _ui.update { it.copy(title = now.title, locked = false, cues = 0, translated = 0, status = "برنامج جديد: ${now.title}") }
        launchPrepare(s, now)
    }

    private fun launchPrepare(s: Session, now: EpgReader.Now) {
        s.job = scope.launch(Dispatchers.IO) {
            try { prepare(s, now) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                AppLog.d("subs prepare: $e")
                status(errText(e))
                val cause = (e as? StepError)?.cause ?: e
                s.retryAtMs = System.currentTimeMillis() + if (cause is Net.HttpError && cause.code == 429) 10 * 60_000L else 2 * 60_000L
            }
        }
    }

    private class StepError(val step: String, cause: Exception) : Exception(cause.message, cause)

    private inline fun <T> at(step: String, f: () -> T): T =
        try { f() } catch (e: Net.HttpError) { throw StepError(step, e) }

    private fun errText(e: Exception): String {
        if (e is StepError) return "[${e.step}] " + errText(e.cause as? Exception ?: e)
        return when {
            e is Net.HttpError && (e.code == 401 || e.code == 403) -> "رُفض الطلب (${e.code}): ${e.message?.substringAfter(' ')?.substringAfter(' ')?.take(60)}"
            e is Net.HttpError && e.code == 429 -> {
                val detail = Regex("\"message\"\\s*:\\s*\"([^\"]{1,140})").find(e.message ?: "")?.groupValues?.get(1)
                "حد الاستخدام المجاني" + (detail?.let { ": $it" } ?: "") + " (يعيد المحاولة تلقائيًا بعد دقائق)"
            }
            else -> "خطأ: ${e.message?.take(80)}"
        }
    }

    // ------------------------------------------------------------------ جلب الترجمة وترجمتها

    private suspend fun prepare(s: Session, now: EpgReader.Now) {
        var g = s.guess
        val gem = Gemini(prefs.geminiKey, prefs.geminiModel)
        val sd = SubDl(prefs.subdlKey)
        // 1) العناوين غير اللاتينية لا تُبحث مباشرة: نحوّلها لاسمها العالمي بـ Gemini
        var resolved = false
        suspend fun resolve(from: Guess): Guess? {
            resolved = true
            store.loadTitle(from.key())?.let { return it }
            if (System.currentTimeMillis() < geminiBackoffUntil) throw StepError("Gemini: العنوان", Net.HttpError(429, "انتظار بعد تجاوز الحد"))
            status("يتعرف على العنوان…")
            return try {
                at("Gemini: العنوان") { gem.resolveTitle(from, now.channel) }?.also { store.saveTitle(from.key(), it) }
            } catch (e: StepError) {
                if ((e.cause as? Net.HttpError)?.code == 429) geminiBackoffUntil = System.currentTimeMillis() + 10 * 60_000L
                throw e
            } catch (e: Exception) { null }
        }
        if (!g.hasLatin) {
            g = resolve(g) ?: run { status("لم أتعرف عليه كفيلم أو مسلسل: ${g.name}"); return }
        }

        fun findHit(x: Guess): SubHit? {
            status("يبحث عن ترجمة: ${x.name}")
            var hits = at("SubDL: بحث") { sd.search(x, "AR") }
            if (hits.isEmpty()) hits = at("SubDL: بحث") { sd.search(x, "EN,TR,FR,ES,DE,IT") }
            // السنة من الـEPG قد لا تطابق سنة قاعدة SubDL: نعيد بلا سنة
            if (hits.isEmpty() && x.year != null) hits = at("SubDL: بحث") { sd.search(x.copy(year = null), "AR,EN,TR,FR,ES,DE,IT") }
            return HitPicker.pick(hits, x)
        }

        var key = g.key()
        var cached = store.load(key)
        if (cached == null) {
            var hit = findHit(g)
            // الـEPG قد يعطي عنوانًا محليًا/حرفيًا لا تعرفه SubDL: نسأل Gemini عن اسمه الأصلي ونعيد
            if (hit == null && !resolved) {
                val r = resolve(g)
                if (r != null && r.key() != g.key()) {
                    g = r; key = g.key(); cached = store.load(key)
                    if (cached == null) hit = findHit(g)
                }
            }
            if (cached == null) {
                if (hit == null) { status("لا توجد ترجمة جاهزة لـ ${g.name} (الترجمة الحية غير مفعّلة بعد)"); return }
                status("ينزّل الترجمة (${hit.lang})…")
                val cues = Srt.parse(at("SubDL: تنزيل") { sd.download(hit) })
                if (cues.size < 50) { status("ملف الترجمة ناقص"); return }
                store.saveOriginal(key, hit.lang, cues)
                if (hit.lang.startsWith("ar")) store.markDone(key, "ar")
                cached = store.load(key)
            }
        }
        val e = cached ?: run { status("تعذّر حفظ الترجمة"); return }
        s.lang = e.lang
        s.cues = e.cues
        s.tr = if (e.lang.startsWith("ar")) Array(e.cues.size) { e.cues[it].text } else e.translated.toTypedArray()
        _ui.update { it.copy(cues = e.cues.size, translated = s.tr.count { t -> t != null }) }
        if (e.lang.startsWith("ar") || e.done) { status("جاهزة، يستمع للقفل على الفيلم…"); return }

        // 3) ترجمة على دفعات بادئين من الموضع المتوقع الآن ثم إلى النهاية ثم من البداية
        val per = 60
        val starts = (0 until e.cues.size step per).toList()
        val expectedMs = s.startMs?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) } ?: 0L
        val firstCue = e.cues.indexOfFirst { it.startMs >= expectedMs }.let { if (it < 0) 0 else it }
        val rot = starts.indexOfLast { it <= firstCue }.coerceAtLeast(0)
        val order = starts.drop(rot) + starts.take(rot)
        for (from in order) {
            val to = minOf(from + per, e.cues.size)
            if ((from until to).all { s.tr[it] != null }) continue
            val ctxLines = (maxOf(0, from - 4) until from).mapNotNull { s.tr[it] }
            val out = at("Gemini: ترجمة") { gem.translate("Arabic (Modern Standard, natural spoken dialogue)", ctxLines, (from until to).map { e.cues[it].text }) }
            val fixed = out.mapIndexed { i, t -> t.ifBlank { e.cues[from + i].text } }
            for (i in fixed.indices) s.tr[from + i] = fixed[i]
            store.appendTranslated(key, from, fixed)
            val done = s.tr.count { it != null }
            _ui.update { it.copy(translated = done) }
            status("يترجم… $done / ${s.tr.size}")
        }
        store.markDone(key, e.lang)
        store.trim()
        status("اكتملت الترجمة")
    }

    // ------------------------------------------------------------------ التقاط الصوت

    private suspend fun captureLoop() {
        while (scope.isActive) {
            try {
                app.autoSync.control.streamEcho(
                    onStart = { rate, ch -> ring.reset(rate, ch) },
                    onChunk = { endNs, pcm, n -> ring.add(endNs, pcm, n) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.d("subs capture: $e")
                if (session?.locked != true) status("الالتقاط: ${e.message?.take(70)}")
            }
            delay(3_000)
        }
    }

    // ------------------------------------------------------------------ القفل على موضع الفيلم

    private suspend fun alignLoop() {
        while (scope.isActive) {
            delay(5_000)
            val s = session ?: continue
            if (s.cues.isEmpty()) continue
            val have = ring.seconds()
            if (have < 60) {
                if (!s.locked) status("يستمع للصوت… $have/60 ث")
                continue
            }
            val win = if (have >= 90) minOf(have, 120) else 60
            val (pcm, endNs) = ring.last(win)
            val mask = Aligner.speechMask(pcm, pcm.size, ring.rate)
            if (mask.count { it } < mask.size / 20) { if (!s.locked) status("لا كلام في الصوت حاليًا"); continue }
            val winStartNs = endNs - pcm.size * 1_000_000_000L / ring.rate
            val lastCue = s.cues.last().endMs

            val expectedLocked = s.anchorPosMs + ((winStartNs - s.anchorNs) / 1_000_000.0 * s.scale).toLong()
            val sc: Aligner.Scaled? = if (s.locked) {
                Aligner.locateScaled(mask, s.cues, expectedLocked - 4_000, expectedLocked + 4_000, doubleArrayOf(s.scale))
            } else {
                // الفيلم يبدأ بعد وقت الـEPG (إعلانات)، فالموضع الفعلي غالبًا أقل من المتوقع
                val exp = s.startMs?.let { System.currentTimeMillis() - it - win * 1000L }
                if (exp != null && s.failedLocks < 3) Aligner.locateScaled(mask, s.cues, exp - 40 * 60_000L, exp + 5 * 60_000L)
                else Aligner.locateScaled(mask, s.cues, 0, lastCue)
            }
            if (sc == null) continue
            val r = sc.best

            if (Aligner.confident(r, win)) {
                if (!s.locked) {
                    s.anchorNs = winStartNs; s.anchorPosMs = r.posMs; s.scale = sc.scale
                    s.locked = true; s.misses = 0; s.failedLocks = 0
                    status("مقفلة على الفيلم ✓ (z=${"%.1f".format(r.z)}، سرعة ×${"%.3f".format(sc.scale)})")
                } else if (abs(r.posMs - expectedLocked) < 400) {
                    // صقل: نقطة مرجعية جديدة في منتصف التقدير القديم والجديد
                    s.anchorNs = winStartNs; s.anchorPosMs = (expectedLocked + r.posMs) / 2; s.misses = 0
                } else s.misses++ // التضييق ±4 ثوانٍ لا يعطي قفزة كبيرة إلا بخطأ
                _ui.update { it.copy(locked = true) }
            } else {
                if (s.locked) {
                    s.misses++
                    if (s.misses >= 4) { // ضاع الموضع (قطع إعلاني أو تغيير): نعيد البحث الواسع
                        s.locked = false; s.misses = 0; s.failedLocks++
                        overlay()?.show(""); lastShown = ""
                        _ui.update { it.copy(locked = false) }
                        status("ضاع الموضع، يعيد البحث…")
                    }
                } else {
                    s.failedLocks++
                    // أفضل نسبتين: تشخيص يظهر على الشاشة لنعرف هل المشكلة بالسرعة أو الدبلجة أو الصوت
                    val top = sc.table.sortedByDescending { it.second.z }.take(2)
                        .joinToString(" | ") { "×${"%.3f".format(it.first)} z=${"%.1f".format(it.second.z)}" }
                    status("لا قفل بعد ($top) نافذة ${win}ث. قد يكون الصوت مدبلجًا أو الترجمة لنسخة مختلفة")
                }
            }
        }
    }

    // ------------------------------------------------------------------ العرض

    private suspend fun displayLoop() {
        while (scope.isActive) {
            delay(200)
            val s = session ?: continue
            if (!s.locked || s.cues.isEmpty()) continue
            val pos = s.anchorPosMs + ((System.nanoTime() - s.anchorNs) / 1_000_000.0 * s.scale).toLong() + prefs.offsetMs
            val i = Srt.cueAt(s.cues, pos)
            val text = if (i >= 0) s.tr.getOrNull(i) ?: "" else ""
            if (text != lastShown) { lastShown = text; overlay()?.show(text) }
        }
    }

    // ------------------------------------------------------------------ صفحة الإعداد من الموبايل

    fun openConfig(): String? {
        closeConfig()
        val ip = localIp() ?: return null
        val code = (1..6).map { "abcdefghjkmnpqrstuvwxyz23456789"[SecureRandom().nextInt(31)] }.joinToString("")
        val c = ConfigServer(
            code,
            status = { mapOf("subdl" to prefs.mask(prefs.subdlKey), "gemini" to prefs.mask(prefs.geminiKey), "model" to prefs.geminiModel) },
            onSave = { m ->
                m["subdl"]?.takeIf { it.isNotEmpty() }?.let { prefs.subdlKey = it }
                m["gemini"]?.takeIf { it.isNotEmpty() }?.let { prefs.geminiKey = it }
                m["model"]?.takeIf { it.isNotEmpty() }?.let { prefs.geminiModel = it }
            },
        )
        c.start()
        cfg = c
        val url = "http://$ip:${c.port}/$code"
        configUrl.value = url
        return url
    }

    fun closeConfig() { cfg?.close(); cfg = null; configUrl.value = null }

    private fun localIp(): String? = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }?.hostAddress
    } catch (_: Exception) { null }
}
