package com.msgmcp.cdp.android

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.msgmcp.cdp.Cancellable
import com.msgmcp.cdp.DeviceContext
import com.msgmcp.cdp.InMemoryQueueStore
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.MsgmcpConfig
import com.msgmcp.cdp.Scheduler
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProductLifecycleTest {
    @Test
    fun processLifecycleForwardsEntryAndQueuesBackgroundBeforeFlush() {
        val store = InMemoryQueueStore()
        val flushes = mutableListOf<List<String>>()
        val scheduler = object : Scheduler {
            override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
                if (delayMs == 0L) flushes += store.load().mapNotNull { it.item.string("event") }
                return Cancellable {}
            }
        }
        val client = MsgmcpCdp(MsgmcpConfig(
            publishableKey = "pk_0123456789abcdef0123456789abcdef",
            baseUrl = "https://example.test",
            device = DeviceContext("com.example.app"),
            productAnalytics = true,
            queueStore = store,
            scheduler = scheduler,
        ))
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val lifecycle = owner.lifecycle
        lifecycle.addObserver(ProductLifecycle(client))
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        client.setConsent(true)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        assertEquals(listOf(listOf("session.started", "app.opened", "app.backgrounded")), flushes)
    }
}
