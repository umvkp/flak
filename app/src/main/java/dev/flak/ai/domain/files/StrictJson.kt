package dev.flak.ai.domain.files

/**
 * RFC 8259 JSON, strictly: Android's `org.json` reads comments, single quotes, unquoted keys and trailing commas, and turns
 * a long decimal into a `Double`. A JSON file FlaK writes is checked here, and a spreadsheet's numbers keep their digits
 * ([Num.raw]) — «12345678901234567890» stays that number, «00123» stays text.
 */
object StrictJson {
    data class Num(val raw: String)
    object Null

    class Invalid(message: String, val offset: Int) : IllegalArgumentException("$message at character ${offset + 1}")

    /** The value of [text]: Map<String, Any>, List<Any>, String, [Num], Boolean or [Null]. */
    fun parse(text: String): Any {
        val p = Parser(text)
        p.space()
        val value = p.value(0)
        p.space()
        if (p.i != text.length) throw Invalid("Unexpected text after the JSON value", p.i)
        return value
    }

    private class Parser(val s: String) {
        var i = 0

        fun space() { while (i < s.length && s[i] in " \t\n\r") i++ }

        fun value(depth: Int): Any {
            if (depth > 512) throw Invalid("Nesting too deep", i)
            if (i >= s.length) throw Invalid("Unexpected end", i)
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> word("true", true)
                'f' -> word("false", false)
                'n' -> word("null", Null)
                else -> if (c == '-' || c.isDigit()) number() else throw Invalid("Unexpected «$c»", i)
            }
        }

        fun word(w: String, v: Any): Any {
            if (!s.startsWith(w, i)) throw Invalid("Expected $w", i)
            i += w.length
            return v
        }

        fun obj(depth: Int): Map<String, Any> {
            val out = LinkedHashMap<String, Any>()
            i++
            space()
            if (i < s.length && s[i] == '}') { i++; return out }
            while (true) {
                space()
                if (i >= s.length || s[i] != '"') throw Invalid("Expected a key in double quotes", i)
                val key = string()
                space()
                if (i >= s.length || s[i] != ':') throw Invalid("Expected «:»", i)
                i++
                space()
                out[key] = value(depth + 1)
                space()
                if (i >= s.length) throw Invalid("Unclosed object", i)
                when (s[i]) {
                    ',' -> { i++; space(); if (i < s.length && s[i] == '}') throw Invalid("Trailing comma", i) }
                    '}' -> { i++; return out }
                    else -> throw Invalid("Expected «,» or «}»", i)
                }
            }
        }

        fun arr(depth: Int): List<Any> {
            val out = mutableListOf<Any>()
            i++
            space()
            if (i < s.length && s[i] == ']') { i++; return out }
            while (true) {
                space()
                out += value(depth + 1)
                space()
                if (i >= s.length) throw Invalid("Unclosed array", i)
                when (s[i]) {
                    ',' -> { i++; space(); if (i < s.length && s[i] == ']') throw Invalid("Trailing comma", i) }
                    ']' -> { i++; return out }
                    else -> throw Invalid("Expected «,» or «]»", i)
                }
            }
        }

        fun string(): String {
            val out = StringBuilder()
            i++
            while (true) {
                if (i >= s.length) throw Invalid("Unclosed string", i)
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (i >= s.length) throw Invalid("Unclosed escape", i)
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b'); 'f' -> out.append('\u000C'); 'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                            'u' -> {
                                if (i + 4 > s.length) throw Invalid("Short \\u escape", i)
                                out.append(s.substring(i, i + 4).toIntOrNull(16)?.toChar() ?: throw Invalid("Bad \\u escape", i))
                                i += 4
                            }
                            else -> throw Invalid("Bad escape \\$e", i - 1)
                        }
                    }
                    c < ' ' -> throw Invalid("Control character in a string", i - 1)
                    else -> out.append(c)
                }
            }
        }

        fun number(): Num {
            val start = i
            if (s[i] == '-') i++
            if (i >= s.length) throw Invalid("Bad number", start)
            if (s[i] == '0') i++ else if (s[i].isDigit()) while (i < s.length && s[i].isDigit()) i++ else throw Invalid("Bad number", start)
            if (i < s.length && s[i] == '.') { i++; if (i >= s.length || !s[i].isDigit()) throw Invalid("Bad number", start); while (i < s.length && s[i].isDigit()) i++ }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || !s[i].isDigit()) throw Invalid("Bad number", start)
                while (i < s.length && s[i].isDigit()) i++
            }
            return Num(s.substring(start, i))
        }
    }
}
