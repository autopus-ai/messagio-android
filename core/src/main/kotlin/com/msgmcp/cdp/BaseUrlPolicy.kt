package com.msgmcp.cdp

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/**
 * The rule for a URL the SDK itself calls, today [MsgmcpConfig.baseUrl]: https, or plain http to
 * a local server only. Android 9+ blocks cleartext HTTP unless the host app opts in, so any other
 * http URL would fail on every request at runtime; it fails at configuration time instead.
 *
 * URLs the SDK only hands to the OS (push tap links and button links) are not checked here: the
 * browser or the app opens them, not the SDK. The push image, which the SDK downloads, stays
 * https only (PushPayload), with no local exception: it comes from the server, not the app.
 */
internal object BaseUrlPolicy {
    /** Hosts a plain http URL may name: the loopback names and the emulator's alias for the host. */
    val CLEARTEXT_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "10.0.2.2")

    /** Null when the SDK may call [url], otherwise a message naming [name] and the rule. */
    fun problem(name: String, url: String): String? {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            null
        }
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        val host = uri?.host?.lowercase(Locale.ROOT)
        if (host.isNullOrEmpty() || (scheme != "https" && scheme != "http")) {
            return "$name must be an absolute https URL with a host, such as https://api.messag.io"
        }
        if (scheme == "http" && host !in CLEARTEXT_HOSTS) {
            return "$name must use https; plain http is accepted only for a local server at " +
                "localhost, 127.0.0.1, [::1] or 10.0.2.2 (the emulator's alias for your machine), not $host"
        }
        return null
    }
}
