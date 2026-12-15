package com.msgmcp.cdp

/**
 * A strict RFC 8259 parser. It reads vendored vectors in tests, the persisted queue file and
 * server responses, so it rejects anything malformed rather than guessing; callers decide
 * whether a parse failure is fatal (a corrupt queue line is simply skipped).
 */
internal class JsonParser(private val text: String) {
    private var pos = 0

    fun parseDocument(): JsonValue {
        val value = parseValue(depth = 0)
        skipWhitespace()
        if (pos != text.length) fail("trailing characters")
        return value
    }

    private fun parseValue(depth: Int): JsonValue {
        // A depth cap keeps a hostile response body from overflowing the stack.
        if (depth > MAX_DEPTH) fail("nesting too deep")
        skipWhitespace()
        if (pos >= text.length) fail("unexpected end")
        return when (val c = text[pos]) {
            '{' -> parseObject(depth)
            '[' -> parseArray(depth)
            '"' -> JsonValue.Str(parseString())
            't' -> literal("true", JsonValue.Bool(true))
            'f' -> literal("false", JsonValue.Bool(false))
            'n' -> literal("null", JsonValue.Null)
            else -> if (c == '-' || c in '0'..'9') parseNumber() else fail("unexpected '$c'")
        }
    }

    private fun parseObject(depth: Int): JsonValue.Obj {
        pos++
        val fields = LinkedHashMap<String, JsonValue>()
        skipWhitespace()
        if (peek() == '}') {
            pos++
            return JsonValue.Obj(fields)
        }
        while (true) {
            skipWhitespace()
            if (peek() != '"') fail("expected key")
            val key = parseString()
            skipWhitespace()
            expect(':')
            fields[key] = parseValue(depth + 1)
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                '}' -> { pos++; return JsonValue.Obj(fields) }
                else -> fail("expected ',' or '}'")
            }
        }
    }

    private fun parseArray(depth: Int): JsonValue.Arr {
        pos++
        val items = ArrayList<JsonValue>()
        skipWhitespace()
        if (peek() == ']') {
            pos++
            return JsonValue.Arr(items)
        }
        while (true) {
            items.add(parseValue(depth + 1))
            skipWhitespace()
            when (peek()) {
                ',' -> pos++
                ']' -> { pos++; return JsonValue.Arr(items) }
                else -> fail("expected ',' or ']'")
            }
        }
    }

    private fun parseString(): String {
        pos++
        val out = StringBuilder()
        while (true) {
            if (pos >= text.length) fail("unterminated string")
            val c = text[pos++]
            when {
                c == '"' -> return out.toString()
                c == '\\' -> out.append(parseEscape())
                c < ' ' -> fail("control character in string")
                else -> out.append(c)
            }
        }
    }

    private fun parseEscape(): Char {
        if (pos >= text.length) fail("unterminated escape")
        return when (val c = text[pos++]) {
            '"' -> '"'
            '\\' -> '\\'
            '/' -> '/'
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            // Surrogate pairs arrive as two consecutive escapes and are appended one unit at a
            // time, which reassembles them naturally in the UTF-16 builder.
            'u' -> {
                if (pos + 4 > text.length) fail("short unicode escape")
                val hex = text.substring(pos, pos + 4)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) fail("bad unicode escape")
                pos += 4
                hex.toInt(16).toChar()
            }
            else -> fail("bad escape '\\$c'")
        }
    }

    private fun parseNumber(): JsonValue.Num {
        val start = pos
        if (peek() == '-') pos++
        if (peek() == '0') pos++ else digits(required = true)
        if (peek() == '.') { pos++; digits(required = true) }
        if (peek() == 'e' || peek() == 'E') {
            pos++
            if (peek() == '+' || peek() == '-') pos++
            digits(required = true)
        }
        val value = text.substring(start, pos).toDouble()
        if (!value.isFinite()) fail("number out of range")
        return JsonValue.Num(value)
    }

    private fun digits(required: Boolean) {
        val start = pos
        while (pos < text.length && text[pos] in '0'..'9') pos++
        if (required && pos == start) fail("expected digit")
    }

    private fun literal(word: String, value: JsonValue): JsonValue {
        if (!text.startsWith(word, pos)) fail("bad literal")
        pos += word.length
        return value
    }

    private fun skipWhitespace() {
        while (pos < text.length && text[pos] in " \t\n\r") pos++
    }

    private fun peek(): Char? = if (pos < text.length) text[pos] else null

    private fun expect(c: Char) {
        if (peek() != c) fail("expected '$c'")
        pos++
    }

    private fun fail(message: String): Nothing = throw JsonParseException("$message at offset $pos")

    private companion object {
        const val MAX_DEPTH = 64
    }
}
