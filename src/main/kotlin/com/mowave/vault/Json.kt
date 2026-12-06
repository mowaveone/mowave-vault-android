package com.mowave.vault

// JSON mínimo, sem dependência: lê a chave e a compra que o app recebe do próprio servidor e
// escreve o JSON compacto do cofre, com o mesmo escape do JSON.stringify (não-ASCII fica cru).
internal object Json {
    fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000c' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c < ' ') sb.append("\\u").append(c.code.toString(16).padStart(4, '0')) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    /** Objeto compacto na ordem dada; valores null ficam de fora. */
    fun obj(vararg fields: Pair<String, Any?>): String =
        fields.filter { it.second != null }.joinToString(",", "{", "}") { (k, v) -> quote(k) + ":" + value(v) }

    private fun value(v: Any?): String = when (v) {
        null -> "null"
        is Raw -> v.json
        is String -> quote(v)
        is Boolean, is Int, is Long -> v.toString()
        is List<*> -> v.joinToString(",", "[", "]") { value(it) }
        else -> throw IllegalArgumentException("unsupported json value")
    }

    /** JSON já pronto que entra sem aspas. */
    class Raw(val json: String)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.ws()
        val v = p.value()
        p.ws()
        if (p.i != text.length) throw p.fail()
        return v
    }

    private class Parser(val s: String) {
        var i = 0

        fun fail() = VaultError("invalid_json", "Invalid JSON.")

        fun ws() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        fun value(): Any? {
            if (i >= s.length) throw fail()
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, i)) throw fail()
            i += word.length
            return v
        }

        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            i++
            ws()
            if (i < s.length && s[i] == '}') {
                i++
                return out
            }
            while (true) {
                ws()
                if (i >= s.length || s[i] != '"') throw fail()
                val k = str()
                ws()
                if (i >= s.length || s[i] != ':') throw fail()
                i++
                ws()
                out[k] = value()
                ws()
                if (i >= s.length) throw fail()
                if (s[i] == ',') {
                    i++
                    continue
                }
                if (s[i] == '}') {
                    i++
                    return out
                }
                throw fail()
            }
        }

        fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            i++
            ws()
            if (i < s.length && s[i] == ']') {
                i++
                return out
            }
            while (true) {
                ws()
                out.add(value())
                ws()
                if (i >= s.length) throw fail()
                if (s[i] == ',') {
                    i++
                    continue
                }
                if (s[i] == ']') {
                    i++
                    return out
                }
                throw fail()
            }
        }

        fun str(): String {
            i++
            val sb = StringBuilder()
            while (true) {
                if (i >= s.length) throw fail()
                val c = s[i++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw fail()
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> sb.append(e)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000c')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw fail()
                                sb.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: throw fail())
                                i += 4
                            }
                            else -> throw fail()
                        }
                    }
                    c < ' ' -> throw fail()
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Any {
            val start = i
            if (i < s.length && s[i] == '-') i++
            while (i < s.length && (s[i].isDigit() || s[i] in ".eE+-")) i++
            val t = s.substring(start, i)
            if (t.isEmpty() || t == "-") throw fail()
            return t.toLongOrNull() ?: t.toDoubleOrNull() ?: throw fail()
        }
    }
}

// Leitura tipada dos mapas do parser.
internal fun Map<String, Any?>.str(key: String): String? = this[key] as? String

internal fun Map<String, Any?>.long(key: String): Long? = when (val v = this[key]) {
    is Long -> v
    is Double -> if (v % 1.0 == 0.0 && Math.abs(v) < 9.007199254740992E15) v.toLong() else null
    else -> null
}

internal fun Map<String, Any?>.bool(key: String): Boolean? = this[key] as? Boolean

@Suppress("UNCHECKED_CAST")
internal fun Map<String, Any?>.objOrNull(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObject(): Map<String, Any?> = this as? Map<String, Any?> ?: throw VaultError("invalid_json", "Expected a JSON object.")
