package com.msgmcp.cdp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProductAnalyticsTest {
    private fun Harness.flush(client: MsgmcpCdp): List<String?> {
        client.flush()
        scheduler.runDue()
        return transport.items().filter { it.string("type") == "track" }.map { it.string("event") }
    }

    @Test
    fun defaultsAndNoReplayBeforeConsent() {
        val off = Harness()
        val ordinary = off.client()
        ordinary.setConsent(true)
        ordinary.screenViewed("home")
        ordinary.appOpened()
        ordinary.track("manual")
        assertEquals(listOf("manual"), off.flush(ordinary))

        val h = Harness()
        val client = h.client(productAnalytics = true)
        client.appOpened()
        client.screenViewed("before")
        client.elementClicked("early")
        client.setConsent(true)
        for (key in listOf("", "123", "customer123456", "name@example.com", "/orders?id=17", "free text", "x\n", "a".repeat(65))) {
            client.screenViewed(key)
            client.elementClicked(key)
        }
        client.appOpened()
        client.appOpened()
        client.screenViewed("checkout-step_1")
        client.screenViewed("checkout-step_1")
        client.elementClicked("checkout.pay")
        client.appBackgrounded()
        client.appBackgrounded()
        client.appOpened()
        client.screenViewed("checkout-step_1")
        assertEquals(listOf(
            "session.started", "app.opened", "screen.viewed", "element.clicked", "app.backgrounded",
            "app.opened", "screen.viewed",
        ), h.flush(client))
        val items = h.transport.items()
        assertEquals(JsonValue.obj("screen_key" to JsonValue.Str("checkout-step_1")), items.first { it.string("event") == "screen.viewed" }["properties"])
        assertEquals(JsonValue.obj("element_key" to JsonValue.Str("checkout.pay")), items.first { it.string("event") == "element.clicked" }["properties"])
    }

    @Test
    fun sessionBoundaryAndIdentityReset() {
        val h = Harness()
        val client = h.client(productAnalytics = true)
        client.setConsent(true)
        client.screenViewed("home")
        h.scheduler.now += 1_799_999
        client.elementClicked("start")
        h.scheduler.now += 1_800_000
        client.screenViewed("home")
        assertEquals(listOf(
            "session.started", "screen.viewed", "element.clicked", "session.started", "screen.viewed",
        ), h.flush(client))
        client.reset()
        client.screenViewed("home")
        assertEquals(listOf("session.started", "screen.viewed"), h.flush(client).drop(5))
        client.elementClicked("queued")
        client.setConsent(false)
        client.elementClicked("denied")
        client.setConsent(true)
        client.screenViewed("home")
        assertEquals(listOf("session.started", "screen.viewed"), h.flush(client).drop(7))
    }
}
