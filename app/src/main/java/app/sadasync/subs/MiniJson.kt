package app.sadasync.subs

/** قارئ JSON صغير بلا اعتماد على أندرويد (ليُختبر على JVM). القيم: Map, List, String, Double, Boolean, null. */
object MiniJson {
    fun parse(s: String): Any? {
        val p = Parser(s)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != s.length) throw IllegalArgumentException("JSON: نص زائد عند ${p.i}")
        return v
    }

    fun quote(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c < ' ' -> sb.append(String.format("\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    @Suppress("UNCHECKED_CAST")
    fun Any?.obj(): Map<String, Any?>? = this as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun Any?.arr(): List<Any?>? = this as? List<Any?>

    fun Any?.str(): String? = when (this) {
        is String -> this
        is Double -> if (this == Math.floor(this)) this.toLong().toString() else this.toString()
        is Boolean -> this.toString()
        else -> null
    }

    fun Any?.int(): Int? = when (this) {
        is Double -> this.toInt()
        is String -> this.trim().toIntOrNull()
        else -> null
    }

    private class Parser(val s: String) {
        var i = 0

        fun ws() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(): Any? {
            if (i >= s.length) throw IllegalArgumentException("JSON: انتهى النص")
            return when (val c = s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw IllegalArgumentException("JSON: رمز غير متوقع '$c' عند $i")
            }
        }

        private fun lit(w: String, v: Any?): Any? {
            if (!s.startsWith(w, i)) throw IllegalArgumentException("JSON: قيمة غير صالحة عند $i")
            i += w.length
            return v
        }

        private fun num(): Double {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            return s.substring(st, i).toDouble()
        }

        private fun str(): String {
            i++ // "
            val sb = StringBuilder()
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        val e = s[i++]
                        when (e) {
                            'n' -> sb.append('\n')
                            't' -> sb.append('\t')
                            'r' -> sb.append('\r')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'u' -> { sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("JSON: نص غير منتهٍ")
        }

        private fun arr(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (s[i] == ']') { i++; return out }
            while (true) {
                ws()
                out.add(value())
                ws()
                val c = s[i++]
                if (c == ']') return out
                if (c != ',') throw IllegalArgumentException("JSON: توقعت ',' عند ${i - 1}")
            }
        }

        private fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (s[i] == '}') { i++; return out }
            while (true) {
                ws()
                val k = str()
                ws()
                if (s[i++] != ':') throw IllegalArgumentException("JSON: توقعت ':' عند ${i - 1}")
                ws()
                out[k] = value()
                ws()
                val c = s[i++]
                if (c == '}') return out
                if (c != ',') throw IllegalArgumentException("JSON: توقعت ',' عند ${i - 1}")
            }
        }
    }
}
