package com.msgmcp.cdp

import java.math.BigDecimal

/**
 * Encodes [JsonValue] the way JavaScript's JSON.stringify does. The shared vectors were produced
 * by a JavaScript reference, and their byte-exact cases (properties of exactly 8192 bytes, split
 * sizes) only hold if string escaping and number formatting match it.
 */
internal object JsonWriter {
    fun write(value: JsonValue): String = StringBuilder().also { append(it, value) }.toString()

    private fun append(out: StringBuilder, value: JsonValue) {
        when (value) {
            JsonValue.Null -> out.append("null")
            is JsonValue.Bool -> out.append(if (value.value) "true" else "false")
            is JsonValue.Num -> out.append(formatNumber(value.value))
            is JsonValue.Str -> appendString(out, value.value)
            is JsonValue.Arr -> {
                out.append('[')
                value.items.forEachIndexed { index, item ->
                    if (index > 0) out.append(',')
                    append(out, item)
                }
                out.append(']')
            }
            is JsonValue.Obj -> {
                out.append('{')
                var first = true
                for ((key, item) in value.fields) {
                    if (!first) out.append(',')
                    first = false
                    appendString(out, key)
                    out.append(':')
                    append(out, item)
                }
                out.append('}')
            }
        }
    }

    // JSON.stringify escapes only quote, backslash, control characters and lone surrogates;
    // everything else (including non-ASCII and '/') is emitted verbatim.
    private fun appendString(out: StringBuilder, text: String) {
        out.append('"')
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '"' -> out.append("\\\"")
                c == '\\' -> out.append("\\\\")
                c == '\b' -> out.append("\\b")
                c == '\u000C' -> out.append("\\f")
                c == '\n' -> out.append("\\n")
                c == '\r' -> out.append("\\r")
                c == '\t' -> out.append("\\t")
                c < ' ' -> out.append(unicodeEscape(c))
                Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                    out.append(c).append(text[i + 1])
                    i++
                }
                Character.isSurrogate(c) -> out.append(unicodeEscape(c))
                else -> out.append(c)
            }
            i++
        }
        out.append('"')
    }

    private fun unicodeEscape(c: Char): String = "\\u" + String.format("%04x", c.code)

    // JavaScript prints integers up to 1e21 in plain notation, other values in plain notation
    // down to 1e-6, and switches to exponent form ("1e-7", "1e+21") outside that range.
    // Java's Double.toString already yields the shortest round-tripping digits (JDK 19+), so
    // only the notation needs rewriting.
    internal fun formatNumber(value: Double): String {
        require(value.isFinite()) { "JSON cannot encode $value" }
        if (value == 0.0) return "0"
        val magnitude = Math.abs(value)
        if (magnitude >= 1e-6 && magnitude < 1e21) {
            return BigDecimal(value.toString()).stripTrailingZeros().toPlainString()
        }
        val decimal = BigDecimal(value.toString()).stripTrailingZeros()
        val digits = decimal.unscaledValue().abs().toString()
        val exponent = digits.length - 1 - decimal.scale()
        val mantissa = if (digits.length == 1) digits else digits[0] + "." + digits.substring(1)
        val sign = if (value < 0) "-" else ""
        return sign + mantissa + "e" + (if (exponent >= 0) "+" else "-") + Math.abs(exponent)
    }
}
