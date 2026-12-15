package com.msgmcp.cdp.push

import com.msgmcp.cdp.BackoffPolicy
import com.msgmcp.cdp.DeviceContext
import com.msgmcp.cdp.HttpRequest
import com.msgmcp.cdp.HttpResponse
import com.msgmcp.cdp.HttpTransport
import com.msgmcp.cdp.InMemoryKeyValueStore
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.KeyValueStore
import com.msgmcp.cdp.ManualScheduler
import com.msgmcp.cdp.MsgmcpCdp
import com.msgmcp.cdp.MsgmcpConfig
import com.msgmcp.cdp.RecordingCallbacks
import com.msgmcp.cdp.TEST_KEY
import java.io.IOException

object PushVectors {
    fun load(name: String): JsonValue.Obj {
        val stream = PushVectors::class.java.getResourceAsStream("/push-vectors/$name.json")
            ?: error("missing vendored push vector $name (run scripts/check-crm-vectors.sh --sync)")
        return JsonValue.parse(stream.use { String(it.readBytes(), Charsets.UTF_8) }) as JsonValue.Obj
    }

    fun cases(doc: JsonValue.Obj, key: String = "cases"): List<JsonValue.Obj> =
        (doc[key] as JsonValue.Arr).items.map { it as JsonValue.Obj }

    fun stringMap(value: JsonValue?): Map<String, String> =
        (value as? JsonValue.Obj)?.fields?.mapValues { (it.value as JsonValue.Str).value }.orEmpty()
}

const val TEST_APP_ID = "pap_0123456789abcdef0123456789abcdef"
const val TEST_DEVICE_ID = "pdv_00000000000000000000000000000a01"
const val ACCEPTED_BODY = """{"accepted":1,"duplicate":0,"rejected":[]}"""

/**
 * Answers by route: PCL01 with a device, PCL03 and CIG04 with an empty result. A test queues
 * overrides per route path; they are used first, in order.
 */
class RoutingTransport : HttpTransport {
    val requests = ArrayList<HttpRequest>()
    private val overrides = HashMap<String, ArrayDeque<() -> HttpResponse>>()
    var deviceId = TEST_DEVICE_ID
    var subscribed = true

    override fun post(request: HttpRequest): HttpResponse {
        requests.add(request)
        val path = request.url.substringAfter("://").substringAfter("/").substringBefore("?").let { "/$it" }
        overrides[path]?.removeFirstOrNull()?.let { return it() }
        return if (path == PushContract.PATH_DEVICES) {
            HttpResponse(200, """{"device_id":"$deviceId","subscribed":$subscribed}""")
        } else {
            HttpResponse(200, ACCEPTED_BODY)
        }
    }

    fun respond(path: String, status: Int, body: String = ACCEPTED_BODY, retryAfter: String? = null) {
        overrides.getOrPut(path) { ArrayDeque() }.addLast { HttpResponse(status, body, retryAfter) }
    }

    fun failNetwork(path: String) {
        overrides.getOrPut(path) { ArrayDeque() }.addLast { throw IOException("offline") }
    }

    fun bodies(path: String): List<JsonValue.Obj> =
        requests.filter { it.url.contains("$path?") }.map { JsonValue.parse(it.body) as JsonValue.Obj }
}

class PushHarness(
    val scheduler: ManualScheduler = ManualScheduler(),
    val transport: RoutingTransport = RoutingTransport(),
    val keyValueStore: KeyValueStore = InMemoryKeyValueStore(),
    val callbacks: RecordingCallbacks = RecordingCallbacks(),
    val appVersion: String = "1.2.3",
) {
    val config = MsgmcpConfig(
        publishableKey = TEST_KEY,
        baseUrl = "https://ingest.test/",
        device = DeviceContext(appId = "com.example.app", appVersion = appVersion, osVersion = "14", locale = "ko-KR", timezone = "Asia/Seoul"),
        keyValueStore = keyValueStore,
        transport = transport,
        scheduler = scheduler,
        clock = scheduler,
        backoff = BackoffPolicy { 0.5 },
        callbacks = callbacks,
    )
    val cdp = MsgmcpCdp(config)

    fun push(wording: String? = null) = MsgmcpPush(cdp, PushConfig(appId = TEST_APP_ID, senderName = "메시지오", consentWording = wording))

    fun nowSeconds() = scheduler.now / 1000
}
