package app.sadasync.subs

import java.io.File

/** تخزين الترجمات على الجهاز كي لا ننزّل ونترجم الفيلم نفسه مرتين. */
class SubStore(root: File) {
    private val dir = File(root, "subs").apply { mkdirs() }

    class Entry(val lang: String, val cues: List<Cue>, val translated: List<String?>, val done: Boolean)

    private fun f(key: String, ext: String) = File(dir, "$key.$ext")

    fun load(key: String): Entry? {
        return try {
        val meta = f(key, "meta").takeIf { it.exists() }?.readText()?.trim()?.split('|') ?: return null
        val orig = Srt.parse(f(key, "orig.srt").readText())
        if (orig.isEmpty()) return null
        val tr = arrayOfNulls<String>(orig.size)
        // الترجمة المحفوظة: سطر لكل سطر أصلي بصيغة «رقم<TAB>نص» مع \n مهرّبة
        f(key, "tr.txt").takeIf { it.exists() }?.forEachLine { ln ->
            val i = ln.indexOf('\t')
            val idx = if (i > 0) ln.substring(0, i).toIntOrNull() else null
            if (idx != null && idx in tr.indices) tr[idx] = ln.substring(i + 1).replace("\\n", "\n")
        }
        Entry(meta[0], orig, tr.toList(), meta.getOrNull(1) == "done")
        } catch (_: Exception) {
            null
        }
    }

    fun saveOriginal(key: String, lang: String, cues: List<Cue>) {
        f(key, "orig.srt").writeText(Srt.write(cues))
        f(key, "meta").writeText("$lang|partial")
        f(key, "tr.txt").delete()
    }

    fun appendTranslated(key: String, from: Int, lines: List<String>) {
        f(key, "tr.txt").appendText(lines.withIndex().joinToString("") { (i, t) -> "${from + i}\t${t.replace("\n", "\\n")}\n" })
    }

    fun markDone(key: String, lang: String) {
        f(key, "meta").writeText("$lang|done")
    }

    /** نحتفظ بآخر 40 فيلمًا فقط. */
    fun trim() {
        val metas = dir.listFiles { x -> x.name.endsWith(".meta") }?.sortedByDescending { it.lastModified() } ?: return
        for (m in metas.drop(40)) {
            val k = m.name.removeSuffix(".meta")
            listOf("meta", "orig.srt", "tr.txt").forEach { f(k, it).delete() }
        }
    }
}
