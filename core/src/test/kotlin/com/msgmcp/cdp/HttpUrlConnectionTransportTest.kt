package com.msgmcp.cdp

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class HttpUrlConnectionTransportTest {
    private lateinit var server: HttpServer
    private val seen = AtomicReference<Map<String, String>>()
    private var status = 200
    private var reply = FakeTransport.OK_BODY

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/client/batch") { exchange ->
            val body = exchange.requestBody.use { String(it.readBytes(), Charsets.UTF_8) }
            seen.set(
                mapOf(
                    "method" to exchange.requestMethod,
                    "query" to (exchange.requestURI.rawQuery ?: ""),
                    "content-type" to (exchange.requestHeaders.getFirst("Content-Type") ?: ""),
                    "content-length" to (exchange.requestHeaders.getFirst("Content-Length") ?: ""),
                    "app-id" to (exchange.requestHeaders.getFirst("Msgmcp-App-Id") ?: ""),
                    "body" to body,
                ),
            )
            val bytes = reply.toByteArray()
            if (status == 429) exchange.responseHeaders.add("Retry-After", "7")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stop() {
        server.stop(0)
    }

    private fun url() = "http://127.0.0.1:${server.address.port}/v1/client/batch?k=$TEST_KEY"

    @Test
    fun `posts JSON with content length and the app id header`() {
        val body = """{"batch":[{"event":"가입"}],"sent_at":"2026-10-04T00:00:00.000Z"}"""
        val response = HttpUrlConnectionTransport().post(
            HttpRequest(url(), mapOf("Content-Type" to "application/json", "Msgmcp-App-Id" to "com.example.app"), body),
        )
        assertEquals(200, response.status)
        assertEquals(FakeTransport.OK_BODY, response.body)
        val request = seen.get()
        assertEquals("POST", request["method"])
        assertEquals("k=$TEST_KEY", request["query"])
        assertEquals("application/json", request["content-type"])
        assertEquals(body.toByteArray().size.toString(), request["content-length"])
        assertEquals("com.example.app", request["app-id"])
        assertEquals(body, request["body"])
    }

    @Test
    fun `returns error statuses with body and Retry-After`() {
        status = 429
        reply = """{"error":{"code":"rate_limited","message":"slow down"}}"""
        val response = HttpUrlConnectionTransport().post(HttpRequest(url(), emptyMap(), "{}"))
        assertEquals(429, response.status)
        assertEquals(reply, response.body)
        assertEquals("7", response.retryAfter)
    }

    @Test
    fun `throws IOException when nothing listens`() {
        val port = server.address.port
        server.stop(0)
        assertThrows<IOException> {
            HttpUrlConnectionTransport(connectTimeoutMs = 2_000).post(HttpRequest("http://127.0.0.1:$port/v1/client/batch", emptyMap(), "{}"))
        }
    }
}
