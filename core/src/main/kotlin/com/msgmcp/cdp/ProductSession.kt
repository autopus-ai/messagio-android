package com.msgmcp.cdp

internal enum class ProductSignal { OPENED, BACKGROUNDED, SCREEN, CLICK }

/** In-memory only. All operations run under MsgmcpCdp's consent and reset lock. */
internal class ProductSession {
    private var lastActivity: Long? = null
    private var lastScreen: String? = null
    private var foreground = false

    fun record(signal: ProductSignal, key: String, now: Long, emit: (String, Map<String, Any?>) -> Unit) {
        val expired = lastActivity?.let { now < it || now - it >= 1_800_000 } ?: true
        val item: Pair<String, Map<String, String>> = when (signal) {
            ProductSignal.BACKGROUNDED -> {
                if (!foreground) return
                foreground = false
                lastScreen = null
                return emit("app.backgrounded", emptyMap())
            }
            ProductSignal.OPENED -> {
                if (foreground && !expired) return
                lastScreen = null
                "app.opened" to emptyMap()
            }
            ProductSignal.SCREEN -> {
                if (!valid(key) || (!expired && key == lastScreen)) return
                lastScreen = key
                "screen.viewed" to mapOf("screen_key" to key)
            }
            ProductSignal.CLICK -> {
                if (!valid(key)) return
                if (expired) lastScreen = null
                "element.clicked" to mapOf("element_key" to key)
            }
        }
        foreground = true
        lastActivity = now
        if (expired) emit("session.started", emptyMap())
        emit(item.first, item.second)
    }

    private fun valid(key: String) =
        ':' !in key && ItemValidator.isValidEventName(key.replace('-', '_'))
}
