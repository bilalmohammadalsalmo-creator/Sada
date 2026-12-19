package app.sadasync.guide

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import app.sadasync.App
import app.sadasync.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale

/**
 * شعارات الفرق: تُجلب مرة واحدة لكل فريق من TheSportsDB (واجهة مجانية مخصصة لهذا)، وتُحفظ على القرص،
 * فلا يتكرر الطلب. الطلبات متتالية وبينها فاصل كي لا نتجاوز حد الخدمة، وتجري على خيط الشبكة فقط.
 * الفريق غير الموجود يُسجَّل لأسبوع كي لا نسأل عنه كل مرة، وتبقى له دائرة بالحروف الأولى.
 */
object LogoStore {
    private const val API = "https://www.thesportsdb.com/api/v1/json/3/searchteams.php?t="
    private const val MISS_MS = 7 * 24 * 3_600_000L
    private const val GAP_MS = 2_200L
    private const val MAX_BYTES = 600_000

    private val mem = LruCache<String, Bitmap>(120)
    private val queue = Mutex()

    private fun key(name: String) = name.trim().lowercase(Locale.US)
    private fun id(name: String, url: String) = if (url.isNotEmpty()) url else name

    private fun stem(name: String): String =
        MessageDigest.getInstance("SHA-1").digest(key(name).toByteArray()).joinToString("") { "%02x".format(it) }.take(20)

    private fun dir() = File(App.instance.filesDir, "logos").apply { mkdirs() }

    fun peek(name: String, url: String = ""): Bitmap? = mem.get(key(id(name, url)))

    suspend fun get(name: String, url: String = ""): Bitmap? = withContext(Dispatchers.IO) {
        val ident = id(name, url)
        val k = key(ident)
        mem.get(k)?.let { return@withContext it }
        val png = File(dir(), stem(ident) + ".png")
        val none = File(dir(), stem(ident) + ".none")
        fromDisk(png)?.let { mem.put(k, it); return@withContext it }
        if (none.exists() && System.currentTimeMillis() - none.lastModified() < MISS_MS) return@withContext null
        queue.withLock {
            mem.get(k)?.let { return@withLock it }
            fromDisk(png)?.let { mem.put(k, it); return@withLock it }
            delay(if (url.isNotEmpty()) 150L else GAP_MS)
            try {
                val src = if (url.isNotEmpty()) url else lookup(name)
                val bytes = if (src != null) download(src) else null
                val bmp = bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                if (bmp != null) {
                    runCatching { png.writeBytes(bytes!!) }
                    mem.put(k, bmp)
                    bmp
                } else {
                    runCatching { none.writeText("") }
                    null
                }
            } catch (e: Exception) {
                AppLog.d("logo $name failed: $e")
                null
            }
        }
    }

    private fun fromDisk(f: File): Bitmap? =
        if (f.exists()) runCatching { BitmapFactory.decodeFile(f.path) }.getOrNull() else null

    private fun lookup(name: String): String? {
        val body = open(API + URLEncoder.encode(name.trim(), "UTF-8")).readBytes().toString(Charsets.UTF_8)
        val arr = JSONObject(body).optJSONArray("teams") ?: return null
        var pick: JSONObject? = null
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            if (t.optString("strSport") == "Soccer") { pick = t; break }
            if (pick == null) pick = t
        }
        val badge = pick?.optString("strBadge").orEmpty().ifEmpty { pick?.optString("strTeamBadge").orEmpty() }
        return if (badge.startsWith("https://")) "$badge/small" else null
    }

    private fun download(url: String): ByteArray? {
        val bytes = open(url).readBytes()
        return if (bytes.isNotEmpty() && bytes.size <= MAX_BYTES) bytes else null
    }

    private fun open(url: String): java.io.InputStream {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "SadaApp")
        if (c.responseCode >= 400) throw java.io.IOException("HTTP ${c.responseCode}")
        return c.inputStream
    }
}
