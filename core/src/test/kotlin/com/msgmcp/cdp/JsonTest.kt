package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class JsonTest {
    @Test
    fun `round trips nested documents compactly`() {
        val text = """{"a":[1,2.5,-3,true,false,null],"b":{"c":"d"},"e":""}"""
        assertEquals(text, JsonValue.parse(text).encode())
        assertEquals(text, JsonValue.parse(" {\n\"a\" : [ 1 , 2.5,-3,true,false,null],\"b\":{\"c\":\"d\"},\"e\":\"\"} ").encode())
    }

    @Test
    fun `escapes like JSON stringify`() {
        val value = JsonValue.Str("q\" b\\ \b\u000C\n\r\t \u0001 / 가 \uD83D\uDE00 \uD800")
        assertEquals("\"q\\\" b\\\\ \\b\\f\\n\\r\\t \\u0001 / 가 \uD83D\uDE00 \\ud800\"", value.encode())
    }

    @Test
    fun `decodes escapes and surrogate pairs`() {
        val parsed = JsonValue.parse("\"\\u0041\\/\\n\\ud83d\\ude00\"") as JsonValue.Str
        assertEquals("A/\n\uD83D\uDE00", parsed.value)
    }

    @Test
    fun `formats numbers like JavaScript`() {
        val cases = mapOf(
            0.0 to "0", -0.0 to "0", 1000.0 to "1000", 2.5 to "2.5", -3.0 to "-3", 0.1 to "0.1",
            1e20 to "100000000000000000000", 1e21 to "1e+21", 1.5e22 to "1.5e+22",
            0.000001 to "0.000001", 1e-7 to "1e-7", 1.25e-8 to "1.25e-8", 123456789.125 to "123456789.125",
            1790000000.0 to "1790000000",
        )
        cases.forEach { (value, expected) -> assertEquals(expected, JsonWriter.formatNumber(value), "$value") }
    }

    @Test
    fun `byte size counts UTF-8 of the compact form`() {
        assertEquals(11, JsonValue.obj("k" to JsonValue.Str("가")).byteSize())
    }

    @Test
    fun `rejects malformed input`() {
        listOf("", "{", "[1,]", "{\"a\":1,}", "01", "1.", "tru", "\"a", "\"\\x\"", "{} x", "\"\u0001\"", "-", "1e").forEach {
            assertThrows<JsonParseException>(it) { JsonValue.parse(it) }
        }
        assertThrows<JsonParseException> { JsonValue.parse("[".repeat(100) + "]".repeat(100)) }
    }

    @Test
    fun `converts Kotlin values and refuses unsupported ones`() {
        val value = JsonValue.from(mapOf("n" to 3, "l" to listOf("x", null), "b" to true))
        assertEquals("""{"n":3,"l":["x",null],"b":true}""", value!!.encode())
        assertNull(JsonValue.from(mapOf("bad" to Any())))
        assertNull(JsonValue.from(mapOf("nan" to Double.NaN)))
        assertNull(JsonValue.from(mapOf(1 to "x")))
    }
}
