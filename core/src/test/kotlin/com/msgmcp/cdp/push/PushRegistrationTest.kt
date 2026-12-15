package com.msgmcp.cdp.push

import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.testToken
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PushRegistrationTest {
    private val devices = PushContract.PATH_DEVICES

    private fun registered(h: PushHarness): MsgmcpPush {
        val push = h.push()
        push.setToken("tok-a")
        push.setPermission(PushPermission.GRANTED)
        h.scheduler.runDue()
        return push
    }

    @Test
    fun `nothing is registered before a token exists`() {
        val h = PushHarness()
        h.push().setPermission(PushPermission.GRANTED)
        h.scheduler.advance(60_000)
        assertTrue(h.transport.requests.isEmpty())
    }

    @Test
    fun `first registration carries the contract fields and stores the device`() {
        val h = PushHarness()
        val push = registered(h)
        val bodies = h.transport.bodies(devices)
        assertEquals(1, bodies.size)
        val body = bodies[0]
        assertNull(PushRequestValidator.validateRegister(body))
        assertEquals(TEST_APP_ID, body.string("app_id"))
        assertEquals("android", body.string("platform"))
        assertEquals("fcm", body.string("provider"))
        assertEquals("tok-a", body.string("token"))
        assertEquals("granted", body.string("permission"))
        assertEquals(h.cdp.currentAnonymousId, body.string("anonymous_id"))
        assertFalse(body.has("previous_token") || body.has("user_id") || body.has("reset"))
        val context = body["context"] as JsonValue.Obj
        assertEquals("1.2.3", context.string("app_version"))
        assertEquals("Asia/Seoul", context.string("timezone"))
        assertEquals(TEST_DEVICE_ID, push.deviceId)
        assertTrue(push.subscribed)
        val request = h.transport.requests[0]
        assertTrue(request.url.startsWith("https://ingest.test/v1/client/push/devices?k=pk_"))
        assertEquals("com.example.app", request.headers["Msgmcp-App-Id"])
    }

    @Test
    fun `an unchanged device is not registered again within a day but is after one`() {
        val h = PushHarness()
        registered(h)
        h.push()
        h.scheduler.advance(3_600_000)
        assertEquals(1, h.transport.bodies(devices).size)
        h.scheduler.advance(PushContract.REREGISTER_INTERVAL_MS)
        h.push()
        h.scheduler.runDue()
        assertEquals(2, h.transport.bodies(devices).size)
    }

    @Test
    fun `a rotated token carries the acknowledged previous token`() {
        val h = PushHarness()
        val push = registered(h)
        push.setToken("tok-b")
        h.scheduler.runDue()
        val last = h.transport.bodies(devices).last()
        assertEquals("tok-b", last.string("token"))
        assertEquals("tok-a", last.string("previous_token"))
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        assertFalse(h.transport.bodies(devices).last().has("previous_token"))
    }

    @Test
    fun `identify moves the device and reset sends the rotated anonymous id once`() {
        val h = PushHarness()
        val push = registered(h)
        val token = testToken("user-42", h.nowSeconds() + 3600)
        push.identify("user-42", token)
        h.scheduler.runDue()
        val login = h.transport.bodies(devices).last()
        assertEquals("user-42", login.string("user_id"))
        assertEquals(token, login.string("identity_token"))
        val before = h.cdp.currentAnonymousId
        push.reset()
        h.scheduler.runDue()
        val logout = h.transport.bodies(devices).last()
        assertEquals(JsonValue.Bool(true), logout["reset"])
        assertFalse(logout.has("user_id"))
        assertTrue(before != logout.string("anonymous_id"))
        assertEquals(h.cdp.currentAnonymousId, logout.string("anonymous_id"))
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        assertFalse(h.transport.bodies(devices).last().has("reset"))
    }

    @Test
    fun `an expired identity token never logs the device out`() {
        val h = PushHarness()
        val push = registered(h)
        push.identify("user-42", testToken("user-42", h.nowSeconds() + 600))
        h.scheduler.runDue()
        assertEquals(2, h.transport.bodies(devices).size)
        h.scheduler.advance(600_000)
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        val last = h.transport.bodies(devices).last()
        assertFalse(last.has("user_id") || last.has("reset"))
    }

    @Test
    fun `a refused identity token is forgotten and the device registers anonymously`() {
        val h = PushHarness()
        val push = registered(h)
        h.transport.respond(devices, 401, """{"error":{"code":"identity_token_invalid","message":"no"}}""")
        push.identify("user-42", testToken("user-42", h.nowSeconds() + 3600))
        h.scheduler.runDue()
        assertEquals(2, h.transport.bodies(devices).size)
        assertTrue(h.transport.bodies(devices)[1].has("user_id"))
        // The refused call changed nothing; the next change registers without the forgotten token.
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        val last = h.transport.bodies(devices).last()
        assertEquals(3, h.transport.bodies(devices).size)
        assertFalse(last.has("user_id") || last.has("identity_token"))
    }

    @Test
    fun `retryable failures back off and a final failure waits for a change`() {
        val h = PushHarness()
        val push = h.push()
        h.transport.respond(devices, 503)
        push.setToken("tok-a")
        h.scheduler.runDue()
        assertEquals(1, h.transport.bodies(devices).size)
        h.scheduler.advance(60_000)
        assertEquals(2, h.transport.bodies(devices).size)
        assertEquals(TEST_DEVICE_ID, push.deviceId)

        h.transport.respond(devices, 409, """{"error":{"code":"device_limit","message":"cap"}}""")
        push.setToken("tok-b")
        h.scheduler.advance(60_000)
        assertEquals(3, h.transport.bodies(devices).size)
        assertEquals("device_limit", h.callbacks.errors.last().code)
        push.setPermission(PushPermission.GRANTED)
        h.scheduler.runDue()
        assertEquals(4, h.transport.bodies(devices).size)
    }

    @Test
    fun `a test enrollment is sent once on the next registration even without changes`() {
        val h = PushHarness()
        val push = registered(h)
        assertTrue(push.enrollTestDevice(ENROLLMENT))
        h.scheduler.runDue()
        val bodies = h.transport.bodies(devices)
        assertEquals(2, bodies.size)
        assertNull(PushRequestValidator.validateRegister(bodies[1]))
        assertEquals(ENROLLMENT, bodies[1].string("test_enrollment"))
        assertFalse(h.keyValueStore.get(PushStateStore.KEY_STATE)!!.contains(ENROLLMENT))
        assertNull(h.keyValueStore.get(PushStateStore.KEY_TEST_ENROLLMENT))
        push.flush()
        h.scheduler.advance(3_600_000)
        assertEquals(2, h.transport.bodies(devices).size)
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        assertFalse(h.transport.bodies(devices).last().has("test_enrollment"))
    }

    @Test
    fun `a refused test enrollment is dropped and a retryable failure keeps it`() {
        val h = PushHarness()
        val push = registered(h)
        h.transport.respond(devices, 403, """{"error":{"code":"test_enrollment_invalid","message":"no"}}""")
        push.enrollTestDevice(ENROLLMENT)
        h.scheduler.runDue()
        assertEquals("test_enrollment_invalid", h.callbacks.errors.last().code)
        assertTrue(h.callbacks.errors.none { it.message.contains(ENROLLMENT) })
        // Nothing else changed, so the registration decided again without the token sends nothing.
        assertEquals(2, h.transport.bodies(devices).size)
        push.setPermission(PushPermission.DENIED)
        h.scheduler.runDue()
        assertEquals(3, h.transport.bodies(devices).size)
        assertFalse(h.transport.bodies(devices).last().has("test_enrollment"))

        h.transport.respond(devices, 503)
        push.enrollTestDevice(ENROLLMENT)
        h.scheduler.runDue()
        assertEquals(4, h.transport.bodies(devices).size)
        assertEquals(ENROLLMENT, h.keyValueStore.get(PushStateStore.KEY_TEST_ENROLLMENT))
        h.scheduler.advance(60_000)
        assertEquals(5, h.transport.bodies(devices).size)
        assertEquals(ENROLLMENT, h.transport.bodies(devices).last().string("test_enrollment"))
        assertNull(h.keyValueStore.get(PushStateStore.KEY_TEST_ENROLLMENT))
    }

    @Test
    fun `a refused enrollment on a new device still registers it without the token`() {
        val h = PushHarness()
        val push = h.push()
        push.enrollTestDevice(ENROLLMENT)
        h.transport.respond(devices, 409, """{"error":{"code":"test_device_limit","message":"cap"}}""")
        push.setToken("tok-a")
        push.setPermission(PushPermission.GRANTED)
        h.scheduler.runDue()
        val bodies = h.transport.bodies(devices)
        assertEquals(2, bodies.size)
        assertEquals(ENROLLMENT, bodies[0].string("test_enrollment"))
        assertFalse(bodies[1].has("test_enrollment"))
        assertEquals("test_device_limit", h.callbacks.errors.single().code)
        assertFalse(h.callbacks.errors.single().message.contains(ENROLLMENT))
        assertEquals(TEST_DEVICE_ID, push.deviceId)
        assertNull(h.keyValueStore.get(PushStateStore.KEY_TEST_ENROLLMENT))
        h.scheduler.advance(3_600_000)
        assertEquals(2, h.transport.bodies(devices).size)
    }

    @Test
    fun `a malformed test enrollment is refused locally`() {
        val h = PushHarness()
        val push = registered(h)
        assertFalse(push.enrollTestDevice("pte1.a b"))
        assertFalse(push.enrollTestDevice(""))
        assertFalse(push.enrollTestDevice("x".repeat(1025)))
        h.scheduler.advance(60_000)
        assertEquals(1, h.transport.bodies(devices).size)
        assertEquals("validation_error", h.callbacks.errors.last().code)
        assertNull(h.keyValueStore.get(PushStateStore.KEY_TEST_ENROLLMENT))
    }

    @Test
    fun `registration state survives a restart`() {
        val h = PushHarness()
        registered(h)
        val restarted = PushHarness(scheduler = h.scheduler, transport = h.transport, keyValueStore = h.keyValueStore)
        val push = restarted.push()
        assertEquals(TEST_DEVICE_ID, push.deviceId)
        push.setToken("tok-c")
        h.scheduler.runDue()
        assertEquals("tok-a", h.transport.bodies(devices).last().string("previous_token"))
    }
}

private const val ENROLLMENT = "pte1.eyJ3IjoidzEifQ.c2lnbmF0dXJl"
