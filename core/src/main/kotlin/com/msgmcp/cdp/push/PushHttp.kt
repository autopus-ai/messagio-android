package com.msgmcp.cdp.push

import com.msgmcp.cdp.BackoffPolicy
import com.msgmcp.cdp.HttpRequest
import com.msgmcp.cdp.JsonParseException
import com.msgmcp.cdp.JsonValue
import com.msgmcp.cdp.MsgmcpConfig
import java.io.IOException
import java.net.URLEncoder

/**
 * Posts to the publishable-key routes (PCL01, PCL03, CIG04) through the CRM SDK's transport and
 * classifies the answer with its retry policy (crm-ingest x-sdk-guidance retry_statuses).
 */
internal class PushHttp(private val config: MsgmcpConfig) {
    sealed class Result {
        class Ok(val body: JsonValue.Obj?) : Result()
        class Retry(val retryAfterSeconds: Long?) : Result()
        class Failed(val status: Int, val code: String?) : Result()
    }

    fun post(path: String, body: String): Result {
        val key = URLEncoder.encode(config.publishableKey, "UTF-8")
        val request = HttpRequest(
            url = config.baseUrl.trimEnd('/') + path + "?k=" + key,
            headers = mapOf("Content-Type" to "application/json", "Msgmcp-App-Id" to config.device.appId),
            body = body,
        )
        val response = try {
            config.transport.post(request)
        } catch (_: IOException) {
            return Result.Retry(null)
        }
        val parsed = try {
            JsonValue.parse(response.body) as? JsonValue.Obj
        } catch (_: JsonParseException) {
            null
        }
        val code = (parsed?.get("error") as? JsonValue.Obj)?.string("code")
        return when {
            response.status in 200..299 -> Result.Ok(parsed)
            config.backoff.isRetryable(response.status, code) ->
                Result.Retry(BackoffPolicy.parseRetryAfter(response.retryAfter))
            else -> Result.Failed(response.status, code)
        }
    }
}
