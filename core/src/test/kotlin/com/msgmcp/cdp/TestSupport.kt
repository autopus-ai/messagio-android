package com.msgmcp.cdp

import java.io.IOException
import java.util.Base64

/** Virtual time: tasks run only when a test advances the clock, so no test ever sleeps. */
class ManualScheduler(var now: Long = 1_790_000_000_000L) : Scheduler, Clock {
    private class Task(val at: Long, val seq: Long, val body: () -> Unit) {
        var cancelled = false
    }

    private val tasks = ArrayList<Task>()
    private var seq = 0L

    override fun nowMs(): Long = now

    override fun schedule(delayMs: Long, task: () -> Unit): Cancellable {
        val entry = Task(now + Math.max(0, delayMs), seq++, task)
        tasks.add(entry)
        return Cancellable { entry.cancelled = true }
    }

    /** Runs everything due up to now + [ms], including tasks those tasks schedule. */
    fun advance(ms: Long) {
        val target = now + ms
        while (true) {
            val next = tasks.filter { !it.cancelled && it.at <= target }.minWithOrNull(compareBy({ it.at }, { it.seq })) ?: break
            tasks.remove(next)
            now = Math.max(now, next.at)
            next.body()
        }
        now = target
    }

    fun runDue() = advance(0)

    fun pendingCount(): Int = tasks.count { !it.cancelled }
}

/** Records requests and answers from a script; an empty script answers 200 with no rejections. */
class FakeTransport : HttpTransport {
    val requests = ArrayList<HttpRequest>()
    val script = ArrayDeque<() -> HttpResponse>()

    override fun post(request: HttpRequest): HttpResponse {
        requests.add(request)
        val next = script.removeFirstOrNull() ?: return HttpResponse(200, OK_BODY)
        return next()
    }

    fun respond(status: Int, body: String = OK_BODY, retryAfter: String? = null) {
        script.addLast { HttpResponse(status, body, retryAfter) }
    }

    fun failNetwork() {
        script.addLast { throw IOException("offline") }
    }

    fun bodies(): List<JsonValue.Obj> = requests.map { JsonValue.parse(it.body) as JsonValue.Obj }

    fun items(): List<JsonValue.Obj> = bodies().flatMap { body -> (body["batch"] as JsonValue.Arr).items.map { it as JsonValue.Obj } }

    companion object {
        const val OK_BODY = """{"accepted":1,"duplicate":0,"rejected":[]}"""
    }
}

class RecordingCallbacks : MsgmcpCallbacks {
    val errors = ArrayList<MsgmcpError>()
    val warnings = ArrayList<String>()
    override fun onError(error: MsgmcpError) { errors.add(error) }
    override fun onWarning(message: String) { warnings.add(message) }
}

object Vectors {
    fun load(name: String): JsonValue.Obj {
        val stream = Vectors::class.java.getResourceAsStream("/crm-vectors/$name.json")
            ?: error("missing vendored vector $name")
        return JsonValue.parse(stream.use { String(it.readBytes(), Charsets.UTF_8) }) as JsonValue.Obj
    }

    fun cases(doc: JsonValue.Obj, key: String = "cases"): List<JsonValue.Obj> =
        (doc[key] as JsonValue.Arr).items.map { it as JsonValue.Obj }
}

const val TEST_KEY = "pk_0123456789abcdef0123456789abcdef"

/** Builds an unsigned-but-well-formed HS256 token; the client never verifies signatures. */
fun testToken(sub: String, exp: Long, iat: Long = exp - 3600): String {
    val enc = Base64.getUrlEncoder().withoutPadding()
    val header = enc.encodeToString("""{"alg":"HS256","kid":"ik_00000000000000a1"}""".toByteArray())
    val claims = JsonValue.obj(
        "wid" to JsonValue.Str("ws"), "sub" to JsonValue.Str(sub),
        "iat" to JsonValue.Num(iat.toDouble()), "exp" to JsonValue.Num(exp.toDouble()),
    ).encode()
    return header + "." + enc.encodeToString(claims.toByteArray()) + "." + "A".repeat(43)
}

class Harness(
    val scheduler: ManualScheduler = ManualScheduler(),
    val transport: FakeTransport = FakeTransport(),
    val queueStore: QueueStore = InMemoryQueueStore(),
    val keyValueStore: KeyValueStore = InMemoryKeyValueStore(),
    val tokenStore: TokenStore = InMemoryTokenStore(),
    val callbacks: RecordingCallbacks = RecordingCallbacks(),
    val random: Double = 0.5,
) {
    fun config(productAnalytics: Boolean = false) = MsgmcpConfig(
        productAnalytics = productAnalytics,
        publishableKey = TEST_KEY,
        baseUrl = "https://ingest.test/",
        device = DeviceContext(appId = "com.example.app", appVersion = "1.2.3", osVersion = "14", locale = "ko-KR", timezone = "Asia/Seoul"),
        queueStore = queueStore,
        keyValueStore = keyValueStore,
        tokenStore = tokenStore,
        transport = transport,
        scheduler = scheduler,
        clock = scheduler,
        backoff = BackoffPolicy { random },
        callbacks = callbacks,
    )

    fun client(productAnalytics: Boolean = false) = MsgmcpCdp(config(productAnalytics))

    fun nowSeconds() = scheduler.now / 1000
}
