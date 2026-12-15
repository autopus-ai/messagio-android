package com.msgmcp.cdp

import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Executes every vendored vector from contracts/v1/crm-vectors against the Kotlin port, the same
 * way scripts/crm-vectors.test.mjs runs them against the JavaScript reference.
 */
class VectorTest {
    private fun JsonValue.Obj.str(key: String) = (this[key] as? JsonValue.Str)?.value
    private fun JsonValue.Obj.bool(key: String) = this[key] == JsonValue.Bool(true)
    private fun JsonValue.Obj.long(key: String) = (this[key] as? JsonValue.Num)?.value?.toLong()
    private fun JsonValue.Obj.ints(key: String) = (this[key] as JsonValue.Arr).items.map { (it as JsonValue.Num).value.toInt() }

    @Test
    fun `event-name vectors`() {
        val cases = Vectors.cases(Vectors.load("event-name"))
        assertTrue(cases.size >= 20)
        cases.forEach { c -> assertEquals(c.bool("valid"), ItemValidator.isValidEventName(c.str("name")!!), c.str("name")) }
    }

    @Test
    fun `batch-payload vectors follow the precedence order`() {
        val doc = Vectors.load("batch-payload")
        val cases = Vectors.cases(doc)
        assertEquals(55, cases.size)
        for (c in cases) {
            val mode = if (c.str("mode") == "client") ItemValidator.Mode.CLIENT else ItemValidator.Mode.SECRET
            val expected = c.str("expected")
            assertEquals(expected, ItemValidator.validate(c["item"]!!, mode, c.bool("identity_token")), c.str("name"))
        }
        Vectors.cases(doc, "pii_hints").forEach { assertEquals(it.bool("hint"), ItemValidator.piiHint(it.str("key")!!), it.str("key")) }
        val examples = doc["examples"] as JsonValue.Obj
        val client = examples["client_batch"] as JsonValue.Obj
        (client["batch"] as JsonValue.Arr).items.forEach { assertNull(ItemValidator.validate(it, ItemValidator.Mode.CLIENT, false)) }
        val secret = examples["secret_batch"] as JsonValue.Obj
        (secret["batch"] as JsonValue.Arr).items.forEach { assertNull(ItemValidator.validate(it, ItemValidator.Mode.SECRET, false)) }
        assertTrue(client.byteSize() <= Limits.CLIENT_BATCH_MAX_BYTES)
    }

    @Test
    fun `byte-exact property boundary survives our encoder`() {
        val cases = Vectors.cases(Vectors.load("batch-payload")).associateBy { it.str("name") }
        val exact = (cases["properties exactly 8192 bytes"]!!["item"] as JsonValue.Obj)["properties"]!!
        val over = (cases["properties 8193 bytes"]!!["item"] as JsonValue.Obj)["properties"]!!
        assertEquals(8192, exact.byteSize())
        assertEquals(8193, over.byteSize())
    }

    @Test
    fun `clock-skew vectors`() {
        val cases = Vectors.cases(Vectors.load("clock-skew"))
        assertEquals(12, cases.size)
        for (c in cases) {
            val result = ClockAdjust.adjust(
                Timestamps.parse(c.str("received_at")!!)!!,
                c.str("sent_at")?.let { Timestamps.parse(it)!! },
                Timestamps.parse(c.str("timestamp")!!)!!,
            )
            assertEquals(c.str("outcome"), result.outcome.name.lowercase(), c.str("name"))
            assertEquals(c.str("expected_timestamp"), result.timestampMs?.let { Timestamps.format(it) }, c.str("name"))
            assertEquals(c.bool("clock_adjusted"), result.clockAdjusted, c.str("name"))
        }
    }

    @Test
    fun `split vectors`() {
        val doc = Vectors.load("split")
        assertEquals(JsonValue.obj("max_items" to JsonValue.Num(100.0), "max_bytes" to JsonValue.Num(65536.0)), doc["client_limits"])
        assertEquals(Limits.CLIENT_BATCH_MAX_ITEMS, (doc["client_limits"] as JsonValue.Obj).long("max_items")!!.toInt())
        for (c in Vectors.cases(doc)) {
            val limits = c["limits"] as JsonValue.Obj
            val result = BatchSplitter.split(
                c.ints("sizes"), limits.long("max_items")!!.toInt(), limits.long("max_bytes")!!.toInt(), limits.long("overhead")!!.toInt(),
            )
            val expected = c["expected"] as JsonValue.Obj
            val chunks = (expected["chunks"] as JsonValue.Arr).items.map { chunk ->
                (chunk as JsonValue.Arr).items.map { (it as JsonValue.Num).value.toInt() }
            }
            assertEquals(chunks, result.chunks, c.str("name"))
            assertEquals(expected.ints("oversize"), result.oversize, c.str("name"))
        }
    }

    @Test
    fun `identity-token client_sendable vectors`() {
        val cases = Vectors.cases(Vectors.load("identity-token"), "client_sendable")
        assertEquals(7, cases.size)
        for (c in cases) {
            val inspection = IdentityToken.inspect(c.str("token")!!, c.long("now")!!)
            assertEquals(IdentityToken.Inspection(c.bool("sendable"), c.str("sub"), c.long("exp")), inspection, c.str("name"))
        }
    }

    // Signing happens on the customer's backend, never in the SDK; this only proves the vendored
    // tokens are genuine HS256 tokens so the inspection vectors exercise real-world shapes.
    @Test
    fun `identity-token sign vectors carry valid HMAC-SHA256 signatures`() {
        val doc = Vectors.load("identity-token")
        val secrets = doc["secrets"] as JsonValue.Obj
        val enc = Base64.getUrlEncoder().withoutPadding()
        for (c in Vectors.cases(doc, "sign")) {
            val claims = c["claims"] as JsonValue.Obj
            val header = JsonValue.obj("alg" to JsonValue.Str("HS256"), "kid" to JsonValue.Str(c.str("kid")!!))
            val canonicalClaims = JsonValue.obj("wid" to claims["wid"]!!, "sub" to claims["sub"]!!, "iat" to claims["iat"]!!, "exp" to claims["exp"]!!)
            val signing = enc.encodeToString(header.encode().toByteArray()) + "." + enc.encodeToString(canonicalClaims.encode().toByteArray())
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secrets.str(c.str("secret_kid")!!)!!.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val token = signing + "." + enc.encodeToString(mac.doFinal(signing.toByteArray()))
            assertEquals(c.str("token"), token, c.str("name"))
            assertTrue(IdentityToken.inspect(token, claims.long("iat")!!).sendable)
        }
    }
}
