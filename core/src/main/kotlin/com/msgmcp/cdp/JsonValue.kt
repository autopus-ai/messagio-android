package com.msgmcp.cdp

/**
 * A minimal JSON value model. The SDK ships with no runtime dependencies, and the wire contract
 * measures limits in UTF-8 bytes of compact JSON, so encoding has to be under our control anyway.
 * Objects keep insertion order so the bytes we measure are the bytes we send.
 */
sealed class JsonValue {
    object Null : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    data class Num(val value: Double) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue() {
        operator fun get(key: String): JsonValue? = fields[key]
        fun has(key: String): Boolean = fields.containsKey(key)
        fun string(key: String): String? = (fields[key] as? Str)?.value
        fun without(vararg keys: String): Obj = Obj(LinkedHashMap(fields).apply { keys.forEach { remove(it) } })
    }

    /** Compact JSON, byte-for-byte what JavaScript's JSON.stringify would produce. */
    fun encode(): String = JsonWriter.write(this)

    /** The size the contract's byte limits are measured against. */
    fun byteSize(): Int = encode().toByteArray(Charsets.UTF_8).size

    companion object {
        fun parse(text: String): JsonValue = JsonParser(text).parseDocument()

        fun obj(vararg pairs: Pair<String, JsonValue>): Obj = Obj(linkedMapOf(*pairs))

        /**
         * Converts plain Kotlin values supplied by app code. Returns null for unsupported types
         * (and non-finite numbers) so callers can report properties_invalid instead of throwing.
         */
        fun from(value: Any?): JsonValue? = when (value) {
            null -> Null
            is JsonValue -> value
            is String -> Str(value)
            is Boolean -> Bool(value)
            is Number -> value.toDouble().takeIf { it.isFinite() }?.let { Num(it) }
            is Map<*, *> -> {
                val fields = LinkedHashMap<String, JsonValue>()
                for ((key, entry) in value) {
                    if (key !is String) return null
                    fields[key] = from(entry) ?: return null
                }
                Obj(fields)
            }
            is Iterable<*> -> Arr(value.map { from(it) ?: return null })
            is Array<*> -> Arr(value.map { from(it) ?: return null })
            else -> null
        }
    }
}

class JsonParseException(message: String) : RuntimeException(message)
