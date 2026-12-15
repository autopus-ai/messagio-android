package com.msgmcp.cdp.android.push

import android.content.Context
import android.content.SharedPreferences
import com.msgmcp.cdp.Cancellable
import com.msgmcp.cdp.Clock
import com.msgmcp.cdp.DeviceContext
import com.msgmcp.cdp.HttpTransport
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.MsgmcpConfig
import com.msgmcp.cdp.Scheduler
import com.msgmcp.cdp.android.SharedPreferencesKeyValueStore
import com.msgmcp.cdp.push.MsgmcpPush
import com.msgmcp.cdp.push.PushConfig
import com.msgmcp.cdp.push.PushContract

/** Never runs a task, so nothing leaves the device: tests read what was persisted instead. */
internal class IdleScheduler : Scheduler {
    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable = Cancellable {}
}

/**
 * A [MsgmcpPush] over the real SharedPreferences store with no network, attached to
 * [MsgmcpPushAndroid] the way install() does, minus Firebase and the process lifecycle.
 */
internal class PushTestFixture(private val context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("msgmcp_test", Context.MODE_PRIVATE)
    val push: MsgmcpPush

    init {
        prefs.edit().clear().commit()
        val config = MsgmcpConfig(
            publishableKey = "pk_0123456789abcdef0123456789abcdef",
            baseUrl = "https://ingest.test/",
            device = DeviceContext(appId = "com.example.app", locale = "ko-KR", timezone = "Asia/Seoul"),
            keyValueStore = SharedPreferencesKeyValueStore(prefs),
            transport = HttpTransport { error("tests send nothing") },
            scheduler = IdleScheduler(),
            clock = Clock { NOW_MS },
        )
        push = MsgmcpPush(MsgmcpCdp(config), PushConfig(appId = APP_ID, senderName = "메시지오"))
    }

    fun attach(deepLinkHandler: MsgmcpDeepLinkHandler? = null) {
        MsgmcpPushAndroid.attach(push, deepLinkHandler = deepLinkHandler)
    }

    /** The queued receipts as (receipt token, event) pairs, read back from SharedPreferences. */
    fun receipts(): List<Pair<String, String>> {
        val raw = prefs.getString("msgmcp.push.receipts", null) ?: return emptyList()
        return (JsonValue.parse(raw) as JsonValue.Arr).items.map { item ->
            val obj = item as JsonValue.Obj
            obj.string("receipt_token")!! to obj.string("event")!!
        }
    }

    companion object {
        const val APP_ID = "pap_0123456789abcdef0123456789abcdef"
        const val RECEIPT = "rt.test-token_1"
        const val NOW_MS = 1_760_000_000_000L

        /** A 메시지오 data message; [extra] adds or overrides keys. */
        fun payload(vararg extra: Pair<String, String>): Map<String, String> = linkedMapOf(
            PushContract.KEY_VERSION to "1",
            PushContract.KEY_TITLE to "주문이 출발했어요",
            PushContract.KEY_BODY to "오늘 도착 예정입니다",
            PushContract.KEY_RECEIPT_TOKEN to RECEIPT,
        ).apply { putAll(extra) }
    }
}
