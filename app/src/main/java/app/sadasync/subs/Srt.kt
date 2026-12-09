package app.sadasync.subs

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

data class Cue(val startMs: Long, val endMs: Long, val text: String)

/** قراءة وكتابة ملفات SRT، بلا اعتماد على أندرويد. */
object Srt {
    private val timeRx = Regex("(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})")
    private val tagRx = Regex("<[^>]*>|\\{\\\\[^}]*\\}")

    private fun ms(h: String, m: String, s: String, f: String): Long =
        h.toLong() * 3_600_000 + m.toLong() * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').toLong()

    fun parse(raw: String): List<Cue> {
        val text = raw.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n')
        val out = ArrayList<Cue>()
        for (block in text.split(Regex("\n\\s*\n"))) {
            val lines = block.split('\n')
            val ti = lines.indexOfFirst { it.contains("-->") }
            if (ti < 0) continue
            val m = timeRx.find(lines[ti]) ?: continue
            val g = m.groupValues
            val start = ms(g[1], g[2], g[3], g[4])
            val end = ms(g[5], g[6], g[7], g[8])
            val body = lines.drop(ti + 1).joinToString("\n") { tagRx.replace(it, "").trim() }.trim()
            if (body.isEmpty() || end < start) continue
            out.add(Cue(start, end, body))
        }
        out.sortBy { it.startMs }
        return out
    }

    private fun fmt(t: Long): String {
        val v = t.coerceAtLeast(0)
        return String.format("%02d:%02d:%02d,%03d", v / 3_600_000, v / 60_000 % 60, v / 1000 % 60, v % 1000)
    }

    fun write(cues: List<Cue>): String {
        val sb = StringBuilder()
        cues.forEachIndexed { i, c ->
            sb.append(i + 1).append('\n').append(fmt(c.startMs)).append(" --> ").append(fmt(c.endMs)).append('\n')
                .append(c.text).append("\n\n")
        }
        return sb.toString()
    }

    /** يفك ترميز ملف الترجمة: UTF-8 الصارم أولًا، وإلا الترميز الشائع للغة. */
    fun decode(bytes: ByteArray, lang: String): String {
        try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            return dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
        }
        val name = when (lang.lowercase()) {
            "ar" -> "windows-1256"
            "tr" -> "windows-1254"
            "ru", "uk", "bg" -> "windows-1251"
            "el" -> "windows-1253"
            "he" -> "windows-1255"
            else -> "windows-1252"
        }
        return String(bytes, Charset.forName(name))
    }

    /** أقرب سطر ظاهر عند الزمن [t]، أو null. الترجمات متراصّة زمنيًا فنبحث ثنائيًا. */
    fun cueAt(cues: List<Cue>, t: Long): Int {
        var lo = 0
        var hi = cues.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) { best = mid; lo = mid + 1 } else hi = mid - 1
        }
        // قد تتداخل الأسطر: نرجع حتى 3 أسطر للخلف
        var k = best
        while (k >= 0 && k >= best - 3) {
            if (t <= cues[k].endMs) return k
            k--
        }
        return -1
    }
}
