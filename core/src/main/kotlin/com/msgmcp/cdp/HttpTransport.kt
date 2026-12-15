package com.msgmcp.cdp

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class HttpRequest(val url: String, val headers: Map<String, String>, val body: String)

data class HttpResponse(val status: Int, val body: String, val retryAfter: String? = null)

/**
 * The one network seam of the SDK. Implementations must throw [IOException] for network
 * failures (which are retried) and return every HTTP status, including errors, as a response.
 */
fun interface HttpTransport {
    @Throws(IOException::class)
    fun post(request: HttpRequest): HttpResponse
}

/**
 * A dependency-free transport on HttpURLConnection, which exists on both the JVM and Android so
 * the SDK does not force OkHttp or similar on host apps.
 */
class HttpUrlConnectionTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 15_000,
) : HttpTransport {

    override fun post(request: HttpRequest): HttpResponse {
        val bytes = request.body.toByteArray(Charsets.UTF_8)
        val connection = URL(request.url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.doOutput = true
            connection.useCaches = false
            connection.instanceFollowRedirects = false
            // A fixed length makes the stack send Content-Length, which the route requires.
            connection.setFixedLengthStreamingMode(bytes.size)
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val body = stream?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            return HttpResponse(status, body, connection.getHeaderField("Retry-After"))
        } finally {
            connection.disconnect()
        }
    }
}
