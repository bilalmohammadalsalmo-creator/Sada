package app.sadasync.subs

import java.io.Closeable
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * صفحة إعداد على شبكة المنزل: تفتحها من الموبايل لتلصق المفاتيح بدل كتابتها بالريموت.
 * محمية برقم سري في الرابط. منطق صرف بلا أندرويد.
 */
class ConfigServer(
    private val code: String,
    private val status: () -> Map<String, String>,
    private val onSave: (Map<String, String>) -> Unit,
    preferredPort: Int = 8766,
) : Closeable {
    private val server: ServerSocket = try { ServerSocket(preferredPort) } catch (e: Exception) { ServerSocket(0) }
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "sada-cfg").apply { isDaemon = true } }
    val port: Int get() = server.localPort
    @Volatile private var wrong = 0

    fun start() {
        Thread({
            while (!server.isClosed) {
                val s = try { server.accept() } catch (e: Exception) { break }
                try { pool.execute { serve(s) } } catch (e: Exception) { s.close() }
            }
        }, "sada-cfg-accept").apply { isDaemon = true }.start()
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(msg: String): String {
        val st = status()
        fun row(name: String, label: String, hint: String) =
            "<label>$label <small>${esc(st[name] ?: "")}</small></label><input name=\"$name\" placeholder=\"$hint\" autocomplete=\"off\" dir=\"ltr\">"
        return "<!doctype html><html lang=ar dir=rtl><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
            "<title>إعداد الترجمة</title><style>body{font:18px sans-serif;max-width:520px;margin:24px auto;padding:0 16px}" +
            "input{width:100%;padding:12px;margin:6px 0 16px;font-size:16px;box-sizing:border-box}button{padding:14px 28px;font-size:18px}" +
            "small{color:#666;display:block}.ok{color:#0a7d2c}</style><h2>إعداد ترجمة صدى</h2>" +
            (if (msg.isNotEmpty()) "<p class=ok>${esc(msg)}</p>" else "") +
            "<p>اترك الحقل فارغًا إن أردت إبقاء القيمة المحفوظة.</p><form method=post action=\"/$code\">" +
            row("subdl", "مفتاح SubDL", "subdl api key") +
            row("gemini", "مفتاح Gemini", "AI Studio api key") +
            row("model", "نموذج Gemini", "gemini-flash-latest") +
            "<button>حفظ</button></form></html>"
    }

    private fun serve(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 10_000
                val inp = s.getInputStream().buffered()
                fun line(): String? {
                    val sb = StringBuilder()
                    while (true) {
                        val b = inp.read()
                        if (b < 0) return if (sb.isEmpty()) null else sb.toString()
                        if (b == '\n'.code) return sb.toString().trimEnd('\r')
                        if (sb.length > 4096) return null
                        sb.append(b.toChar())
                    }
                }
                val req = line()?.split(' ') ?: return
                var len = 0
                var n = 0
                while (n++ < 60) {
                    val h = line() ?: break
                    if (h.isEmpty()) break
                    if (h.startsWith("content-length:", true)) len = h.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                val out = s.getOutputStream()
                fun send(codeNum: Int, body: String) {
                    val b = body.toByteArray(Charsets.UTF_8)
                    out.write("HTTP/1.1 $codeNum X\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(b); out.flush()
                }
                if (req.size < 2 || req[1] != "/$code" || wrong > 10) { wrong++; send(404, "not found"); return }
                if (req[0] == "POST") {
                    if (len !in 0..8192) { send(400, "bad"); return }
                    val body = ByteArray(len)
                    var got = 0
                    while (got < len) { val r = inp.read(body, got, len - got); if (r < 0) break; got += r }
                    val m = HashMap<String, String>()
                    String(body, 0, got, Charsets.UTF_8).split('&').forEach { kv ->
                        val i = kv.indexOf('=')
                        if (i > 0) m[URLDecoder.decode(kv.substring(0, i), "UTF-8")] = URLDecoder.decode(kv.substring(i + 1), "UTF-8").trim()
                    }
                    onSave(m)
                    send(200, page("تم الحفظ ✓"))
                } else send(200, page(""))
            }
        } catch (_: Exception) {
        }
    }

    override fun close() {
        try { server.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }
}
