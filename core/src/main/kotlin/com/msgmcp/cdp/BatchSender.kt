package com.msgmcp.cdp

import java.io.IOException
import java.net.URLEncoder

/**
 * Turns queued entries into CIG04 requests and classifies the answers. It holds no state, so the
 * client decides what to do with each outcome (remove, retry, strip identity, drop).
 */
internal class BatchSender(private val config: MsgmcpConfig) {

    class Chunk(val entries: List<QueueEntry>, val body: String)

    class Prepared(val chunks: List<Chunk>, val dropped: List<Pair<QueueEntry, String>>)

    sealed class Outcome {
        class Accepted(val rejected: List<String>) : Outcome()
        object TokenInvalid : Outcome()
        class Retry(val retryAfterSeconds: Long?) : Outcome()
        class Failed(val status: Int, val code: String?) : Outcome()
    }

    /**
     * Drops what the server could only reject (too_old, too large), detaches identity the token
     * cannot vouch for, and cuts the rest into bodies within the client batch limits.
     * [token] must already be known to be sendable at [nowMs]; null sends everything anonymously.
     */
    fun prepare(entries: List<QueueEntry>, token: String?, tokenSub: String?, nowMs: Long): Prepared {
        val dropped = ArrayList<Pair<QueueEntry, String>>()
        val ready = ArrayList<Pair<QueueEntry, JsonValue.Obj>>()
        for (entry in entries) {
            val timestamp = entry.item.string("timestamp")?.let { Timestamps.parse(it) }
            if (timestamp == null || ClockAdjust.isTooOld(timestamp, nowMs)) {
                dropped.add(entry to "too_old")
                continue
            }
            ready.add(entry to attachIdentity(entry.item, token, tokenSub))
        }
        val sentAt = Timestamps.format(nowMs)
        // The overhead assumes the token is present so a chunk that carries it still fits.
        val overhead = envelope(emptyList(), sentAt, token).byteSize()
        val sizes = ready.map { it.second.byteSize() }
        val split = BatchSplitter.split(sizes, Limits.CLIENT_BATCH_MAX_ITEMS, Limits.CLIENT_BATCH_MAX_BYTES, overhead)
        split.oversize.forEach { dropped.add(ready[it].first to "item_too_large") }
        val chunks = split.chunks.map { indexes ->
            val items = indexes.map { ready[it].second }
            val needsToken = items.any { it.has("user_id") || it.has("traits") }
            Chunk(indexes.map { ready[it].first }, envelope(items, sentAt, token.takeIf { needsToken }).encode())
        }
        return Prepared(chunks, dropped)
    }

    fun send(chunk: Chunk): Outcome {
        val key = URLEncoder.encode(config.publishableKey, "UTF-8")
        val request = HttpRequest(
            url = config.baseUrl.trimEnd('/') + "/v1/client/batch?k=" + key,
            headers = mapOf("Content-Type" to "application/json", "Msgmcp-App-Id" to config.device.appId),
            body = chunk.body,
        )
        val response = try {
            config.transport.post(request)
        } catch (error: IOException) {
            return Outcome.Retry(null)
        }
        val body = parseObject(response.body)
        return when {
            response.status in 200..299 -> Outcome.Accepted(rejectedCodes(body))
            response.status == 401 && errorCode(body) == "identity_token_invalid" -> Outcome.TokenInvalid
            config.backoff.isRetryable(response.status, errorCode(body)) ->
                Outcome.Retry(BackoffPolicy.parseRetryAfter(response.retryAfter))
            else -> Outcome.Failed(response.status, errorCode(body))
        }
    }

    // user_id (and traits, which the server would attach to the token's subject) may only travel
    // with a sendable token for that same user; otherwise the item goes out anonymously, and its
    // anonymous_id still reaches the merged profile.
    private fun attachIdentity(item: JsonValue.Obj, token: String?, tokenSub: String?): JsonValue.Obj {
        val userId = item.string("user_id")
        if (token != null && userId != null && userId == tokenSub) return item
        return if (item.has("user_id") || item.has("traits")) item.without("user_id", "traits") else item
    }

    private fun envelope(items: List<JsonValue>, sentAt: String, token: String?): JsonValue.Obj {
        val fields = linkedMapOf<String, JsonValue>("batch" to JsonValue.Arr(items), "sent_at" to JsonValue.Str(sentAt))
        token?.let { fields["identity_token"] = JsonValue.Str(it) }
        return JsonValue.Obj(fields)
    }

    private fun parseObject(text: String): JsonValue.Obj? = try {
        JsonValue.parse(text) as? JsonValue.Obj
    } catch (_: JsonParseException) {
        null
    }

    private fun errorCode(body: JsonValue.Obj?): String? = (body?.get("error") as? JsonValue.Obj)?.string("code")

    private fun rejectedCodes(body: JsonValue.Obj?): List<String> =
        (body?.get("rejected") as? JsonValue.Arr)?.items
            ?.mapNotNull { (it as? JsonValue.Obj)?.string("code") }
            ?: emptyList()
}
