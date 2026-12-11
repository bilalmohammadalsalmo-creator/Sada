package app.sadasync.subs

import app.sadasync.subs.MiniJson.arr
import app.sadasync.subs.MiniJson.int
import app.sadasync.subs.MiniJson.obj
import app.sadasync.subs.MiniJson.str
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream

/** طلبات HTTP بسيطة (حاجبة: تُستدعى من خيط خلفي). */
object Net {
    class HttpError(val code: Int, msg: String) : Exception("HTTP $code $msg")

    fun request(
        url: String, method: String = "GET", headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null, timeoutMs: Int = 20_000,
    ): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.requestMethod = method
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "SadaSubs/1.0")
            for ((k, v) in headers) c.setRequestProperty(k, v)
            if (body != null) { c.doOutput = true; c.outputStream.use { it.write(body) } }
            val code = c.responseCode
            if (code >= 400) {
                val err = try { c.errorStream?.readBytes()?.toString(Charsets.UTF_8)?.take(300) ?: "" } catch (_: Exception) { "" }
                throw HttpError(code, err)
            }
            return c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/** نتيجة بحث ترجمة واحدة. */
class SubHit(val url: String, val release: String, val lang: String, val season: Int?, val episode: Int?, val author: String = "")

/** SubDL: البحث والتنزيل. أسماء حقول الرد مأخوذة من التوثيق بتساهل، ويُسجَّل الرد الخام للتشخيص. */
class SubDl(private val apiKey: String) {
    companion object {
        const val BASE = "https://api.subdl.com/api/v1/subtitles"
        const val DL = "https://dl.subdl.com"

        fun searchUrl(key: String, g: Guess, langs: String): String {
            val sb = StringBuilder("$BASE?api_key=${Net.enc(key)}&film_name=${Net.enc(g.name)}")
            sb.append("&type=").append(if (g.isSeries) "tv" else "movie")
            sb.append("&languages=").append(Net.enc(langs))
            g.year?.let { sb.append("&year=").append(it) }
            g.season?.let { sb.append("&season_number=").append(it) }
            g.episode?.let { sb.append("&episode_number=").append(it) }
            sb.append("&subs_per_page=30")
            return sb.toString()
        }

        private val names = mapOf(
            "arabic" to "ar", "english" to "en", "turkish" to "tr", "french" to "fr",
            "spanish" to "es", "german" to "de", "italian" to "it", "portuguese" to "pt", "russian" to "ru",
        )

        fun normLang(s: String): String {
            val t = s.trim().lowercase()
            return if (t.length <= 3) t.take(2) else names[t] ?: t.take(2)
        }

        fun parseHits(json: String): List<SubHit> {
            val root = MiniJson.parse(json).obj() ?: return emptyList()
            if (root["status"] == false) return emptyList()
            val out = ArrayList<SubHit>()
            for (e in root["subtitles"].arr().orEmpty()) {
                val o = e.obj() ?: continue
                val url = o["url"].str() ?: continue
                // الرد الحقيقي: language = رمز («AR»)، lang = اسم كامل («Arabic»)؛ نعتمد الرمز
                val lang = normLang(o["language"].str() ?: o["lang"].str() ?: "")
                out.add(SubHit(url, o["release_name"].str() ?: o["name"].str() ?: "", lang, o["season"].int(), o["episode"].int(), o["author"].str() ?: ""))
            }
            return out
        }
    }

    @Volatile var lastRaw: String = ""

    fun search(g: Guess, langs: String): List<SubHit> {
        val raw = Net.request(searchUrl(apiKey, g, langs)).toString(Charsets.UTF_8)
        lastRaw = raw.take(2000)
        return parseHits(raw)
    }

    /**
     * ينزّل الـ zip ويعيد أول ملف .srt فيه كنص. الرابط في الرد يحمل ?api_key=… فنجرّبه كما هو أولًا،
     * وإن رُفض (401/403) نجرّب بدونه. المفتاح لا يُسجَّل في أي مكان.
     */
    fun download(hit: SubHit): String {
        val raw = hit.url
        val base = if (raw.startsWith("http")) raw else DL + (if (raw.startsWith("/")) "" else "/") + raw
        val noKey = base.substringBefore('?')
        val withKey = if (base.contains("api_key=")) base else noKey + "?api_key=" + Net.enc(apiKey)
        var last: Net.HttpError? = null
        for (u in listOf(withKey, noKey)) {
            try {
                return unzipSrt(Net.request(u, timeoutMs = 30_000), hit.lang)
            } catch (e: Net.HttpError) {
                last = e
                if (e.code != 401 && e.code != 403) throw e
            }
        }
        throw last!!
    }

    fun unzipSrt(zip: ByteArray, lang: String): String {
        ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.isDirectory || !e.name.lowercase().endsWith(".srt")) continue
                val buf = ByteArrayOutputStream()
                z.copyTo(buf)
                return Srt.decode(buf.toByteArray(), lang)
            }
        }
        throw IllegalStateException("لا يوجد ملف srt داخل الأرشيف")
    }
}

/** اختيار أفضل ترجمة. العربية أولًا (لا تحتاج ترجمة)، ثم لغة أصلية بحسب الأولوية. */
object HitPicker {
    private val order = listOf("ar", "en", "tr", "fr", "es", "de", "it")

    fun rank(lang: String): Int {
        val i = order.indexOf(lang.lowercase().take(2))
        return if (i < 0) order.size else i
    }

    fun pick(hits: List<SubHit>, g: Guess): SubHit? {
        val ok = hits.filter { h ->
            !g.isSeries || ((g.season == null || h.season == null || h.season == g.season) &&
                (g.episode == null || h.episode == null || h.episode == g.episode))
        }
        // ترجمة بشرية قبل ترجمة «SUBDL AI» الآلية بنفس اللغة
        return ok.minWithOrNull(compareBy({ rank(it.lang) }, { if (it.author.equals("SUBDL AI", true)) 1 else 0 }, { it.release.length }))
    }
}

/** Gemini: ترجمة دفعات الأسطر، وتحويل عنوان EPG إلى العنوان الأصلي. */
class Gemini(private val apiKey: String, private val model: String) {
    companion object {
        fun endpoint(model: String) = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

        fun translatePrompt(target: String, context: List<String>, lines: List<String>): String {
            val sb = StringBuilder()
            sb.append("You are a professional subtitle translator for films and TV series. Translate the numbered subtitle lines into ")
                .append(target).append(".\n")
            sb.append("Rules: natural spoken dialogue, not literal; keep each line's meaning and tone; keep it short enough to read on screen; ")
                .append("keep line breaks as \\n; keep names, music symbols and sound cues (translate cues like [door slams]); ")
                .append("never merge, split, drop or add lines; the output array must have exactly ${lines.size} items in the same order.\n")
            if (context.isNotEmpty()) {
                sb.append("Previous lines already translated, for context only (do not output them):\n")
                context.forEach { sb.append("- ").append(it.replace('\n', ' ')).append('\n') }
            }
            sb.append("Lines to translate, as a JSON array of strings:\n")
            sb.append(lines.joinToString(",", "[", "]") { MiniJson.quote(it) })
            sb.append("\nReturn ONLY a JSON array of ${lines.size} translated strings.")
            return sb.toString()
        }

        fun requestBody(prompt: String): String =
            "{\"contents\":[{\"parts\":[{\"text\":${MiniJson.quote(prompt)}}]}]," +
                "\"generationConfig\":{\"temperature\":0.3,\"responseMimeType\":\"application/json\"}}"

        /** يستخرج النص من رد generateContent. */
        fun replyText(json: String): String {
            val root = MiniJson.parse(json).obj() ?: throw IllegalStateException("رد غير مفهوم")
            val parts = root["candidates"].arr()?.firstOrNull().obj()?.get("content").obj()?.get("parts").arr()
                ?: throw IllegalStateException("لا مرشحين في الرد (ربما حجب المحتوى)")
            return parts.joinToString("") { it.obj()?.get("text").str() ?: "" }
        }

        fun parseArray(text: String): List<String>? {
            val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val a = (try { MiniJson.parse(t) } catch (_: Exception) { null }).arr() ?: return null
            return a.map { it.str() ?: "" }
        }

        fun titlePrompt(epgTitle: String, channel: String): String =
            "A TV channel EPG shows this program title: ${MiniJson.quote(epgTitle)}" +
                (if (channel.isNotBlank()) " on channel ${MiniJson.quote(channel)}" else "") +
                ". If it is a known film or TV series, give its original international title (usually English) and release year. " +
                "Return ONLY JSON: {\"title\":string,\"year\":number|null,\"type\":\"movie\"|\"tv\"|\"other\",\"season\":number|null,\"episode\":number|null}. " +
                "Use type \"other\" for news, sports, talk shows, or anything you are not sure is a film or series."

        fun parseTitle(text: String, fallback: Guess): Guess? {
            val o = (try { MiniJson.parse(text.trim().removePrefix("```json").removeSuffix("```").trim()) } catch (_: Exception) { null }).obj()
                ?: return null
            if (o["type"].str() == "other") return null
            val t = o["title"].str()?.trim().orEmpty()
            if (t.isEmpty()) return null
            val tv = o["type"].str() == "tv"
            return Guess(t, o["year"].int() ?: fallback.year,
                if (tv) (o["season"].int() ?: fallback.season ?: 1) else null,
                if (tv) (o["episode"].int() ?: fallback.episode) else null)
        }
    }

    @Volatile var lastError: String = ""

    private fun call(prompt: String, retries: Int = 4): String {
        val body = requestBody(prompt).toByteArray(Charsets.UTF_8)
        var attempt = 0
        while (true) {
            try {
                val r = Net.request(
                    endpoint(model), "POST",
                    mapOf("Content-Type" to "application/json", "x-goog-api-key" to apiKey), body, 60_000,
                )
                return replyText(r.toString(Charsets.UTF_8))
            } catch (e: Net.HttpError) {
                lastError = e.message ?: ""
                // 429 = تجاوز حد الطبقة المجانية: ننتظر ونعيد
                if ((e.code == 429 || e.code >= 500) && attempt < retries) {
                    Thread.sleep(4_000L shl attempt)
                    attempt++
                    continue
                }
                throw e
            }
        }
    }

    fun resolveTitle(guess: Guess, channel: String): Guess? =
        parseTitle(call(titlePrompt(guess.name, channel), retries = 1), guess)

    /** يترجم [lines]؛ عند عدم تطابق العدد يقسم الدفعة ويعيد، وفي النهاية يترك السطر الأصلي. */
    fun translate(target: String, context: List<String>, lines: List<String>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val got = try { parseArray(call(translatePrompt(target, context, lines))) } catch (e: Net.HttpError) { throw e }
        if (got != null && got.size == lines.size) return got
        if (lines.size == 1) return lines
        val mid = lines.size / 2
        val a = translate(target, context, lines.subList(0, mid))
        val b = translate(target, context + a.takeLast(3), lines.subList(mid, lines.size))
        return a + b
    }
}
