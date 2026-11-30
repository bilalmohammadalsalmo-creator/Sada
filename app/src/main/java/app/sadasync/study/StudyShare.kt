package app.sadasync.study

import java.io.Closeable
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * صفحة تنزيل صغيرة على شبكة المنزل: يفتحها الموبايل لينزّل ملفات الدراسة من الريسيفر. محمية برقم سري في
 * الرابط، ولا تقدّم إلا الملفات المعروضة في القائمة. منطق صرف بلا أندرويد.
 */
class StudyShare(
    private val code: String,
    private val files: List<File>,
    private val send: (name: String, out: OutputStream) -> Unit,
    preferredPort: Int = 8765,
) : Closeable {

    class File(val name: String, val size: Long)

    private val server: ServerSocket = try {
        ServerSocket(preferredPort)
    } catch (e: Exception) {
        ServerSocket(0)
    }
    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "sada-share").apply { isDaemon = true } }
    private val wrong = AtomicInteger()

    val port: Int get() = server.localPort

    fun start() {
        Thread({
            while (!server.isClosed) {
                val s = try {
                    server.accept()
                } catch (e: Exception) {
                    break
                }
                try {
                    pool.execute { serve(s) }
                } catch (e: Exception) {
                    s.close()
                }
            }
        }, "sada-share-accept").apply { isDaemon = true }.start()
    }

    private fun serve(socket: Socket) {
        try {
            socket.use { s ->
                s.soTimeout = 15_000
                val input = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val request = input.readLine()?.split(' ') ?: return
                var headers = 0
                while (headers++ < 100) {
                    if (input.readLine().isNullOrEmpty()) break
                }
                if (request.size < 2 || request[0] != "GET") return
                val out = s.getOutputStream().buffered(65536)
                val parts = request[1].substringBefore('?').split('/').filter { it.isNotEmpty() }
                if (parts.isEmpty() || parts[0] != code) {
                    if (parts.isNotEmpty() && parts[0] != "favicon.ico" && wrong.incrementAndGet() >= MAX_WRONG) close()
                    notFound(out)
                    return
                }
                if (parts.size == 1) {
                    page(out)
                    return
                }
                val file = if (parts.size >= 3 && parts[1] == "f") parts[2].toIntOrNull()?.let { files.getOrNull(it) } else null
                if (file == null) {
                    notFound(out)
                    return
                }
                head(out, "200 OK", "application/octet-stream", file.size, "attachment; filename=\"${safe(file.name)}\"")
                send(file.name, out)
                out.flush()
            }
        } catch (_: Exception) {
            // المتصفح أغلق الاتصال أو انقطع ADB: يعيد المستخدم الضغط على الرابط
        }
    }

    private fun page(out: OutputStream) {
        val links = files.withIndex().joinToString("") { (i, f) ->
            val name = URLEncoder.encode(safe(f.name), "UTF-8")
            "<p><a href=\"/$code/f/$i/$name\">${safe(f.name)}</a> <small>${f.size / 1024} KB</small></p>"
        }
        val body = ("<!doctype html><html dir=\"rtl\" lang=\"ar\"><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>ملفات صدى</title>" +
            "<body style=\"font-family:sans-serif;font-size:20px;padding:16px;line-height:1.8\">" +
            "<h2>ملفات صدى</h2><p>اضغط على كل ملف لتنزيله.</p><div dir=\"ltr\">$links</div></body></html>")
            .toByteArray(Charsets.UTF_8)
        head(out, "200 OK", "text/html; charset=utf-8", body.size.toLong(), null)
        out.write(body)
        out.flush()
    }

    private fun notFound(out: OutputStream) {
        head(out, "404 Not Found", "text/plain", 0, null)
        out.flush()
    }

    private fun head(out: OutputStream, status: String, type: String, length: Long, disposition: String?) {
        val h = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\n")
        if (disposition != null) h.append("Content-Disposition: $disposition\r\n")
        h.append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
        out.write(h.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun safe(name: String) = name.replace(Regex("[^A-Za-z0-9._=+~-]"), "_")

    override fun close() {
        try {
            server.close()
        } catch (_: Exception) {
        }
        pool.shutdown()
    }

    private companion object {
        const val MAX_WRONG = 30
    }
}
