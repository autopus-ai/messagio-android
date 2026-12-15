package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

// Android 9+ blocks cleartext HTTP unless the host app opts in, so the SDK refuses an http
// baseUrl at configuration time instead of failing on every flush. The one exception is a local
// server: the loopback hosts and the emulator's alias for the development machine.
class BaseUrlTest {
    private fun config(baseUrl: String) =
        MsgmcpConfig(publishableKey = TEST_KEY, baseUrl = baseUrl, device = DeviceContext(appId = "com.example.app"))

    @Test
    fun `accepts any https origin`() {
        listOf(
            "https://api.messag.io",
            "https://api.messag.io/",
            "https://ingest.test:8443/base",
            "HTTPS://API.MESSAG.IO",
            "https://localhost:8443",
        ).forEach { assertEquals(it, config(it).baseUrl, it) }
    }

    @Test
    fun `accepts http only for loopback and the emulator host`() {
        listOf(
            "http://localhost:8080",
            "http://LOCALHOST:8080/",
            "http://127.0.0.1:8080",
            "http://[::1]:8080",
            "http://10.0.2.2:8080",
            "http://10.0.2.2",
        ).forEach { assertEquals(it, config(it).baseUrl, it) }
    }

    @Test
    fun `refuses http to any other host with a message naming the rule`() {
        listOf(
            "http://api.messag.io",
            "http://192.168.0.10:8080",
            "http://10.0.2.3:8080",
            "http://127.0.0.2:8080",
            "http://localhost.example.com",
            "http://127.0.0.1.nip.io",
            "http://10.0.2.2.example.com",
        ).forEach { url ->
            val error = assertThrows<IllegalArgumentException>(url) { config(url) }
            val message = error.message ?: ""
            assertTrue(message.contains("https"), message)
            assertTrue(message.contains("localhost, 127.0.0.1, [::1] or 10.0.2.2"), message)
        }
    }

    @Test
    fun `refuses anything that is not an http(s) URL with a host`() {
        listOf("", "api.messag.io", "ftp://api.messag.io", "https://", "https:///v1", "https://exa mple.com", "ws://localhost")
            .forEach { url -> assertThrows<IllegalArgumentException>(url) { config(url) } }
    }
}
