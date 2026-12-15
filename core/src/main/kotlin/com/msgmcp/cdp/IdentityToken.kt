package com.msgmcp.cdp

import java.util.Base64

/**
 * Client-side identity token inspection. The device never holds the signing secret, so it can
 * only check shape, algorithm and remaining lifetime; the server does the real verification.
 * This decides whether user_id may be attached (x-sdk-guidance.identity_token_expiry).
 */
object IdentityToken {
    data class Inspection(val sendable: Boolean, val sub: String?, val exp: Long?)

    private val SEGMENT = Regex("^[A-Za-z0-9_-]+$")
    private val SIGNATURE = Regex("^[A-Za-z0-9_-]{43}$")
    private val REFUSED = Inspection(false, null, null)

    fun inspect(token: String, nowSeconds: Long): Inspection {
        val parts = token.split(".")
        if (parts.size != 3) return REFUSED
        val header = decode(parts[0]) ?: return REFUSED
        val claims = decode(parts[1]) ?: return REFUSED
        if (header.string("alg") != "HS256" || !SIGNATURE.matches(parts[2])) return REFUSED
        val sub = claims.string("sub") ?: return REFUSED
        val exp = integer(claims["exp"]) ?: return REFUSED
        return Inspection(exp > nowSeconds + Limits.TOKEN_EXPIRY_MARGIN_S, sub, exp)
    }

    private fun decode(part: String): JsonValue.Obj? {
        if (!SEGMENT.matches(part)) return null
        return try {
            val bytes = Base64.getUrlDecoder().decode(part)
            JsonValue.parse(String(bytes, Charsets.UTF_8)) as? JsonValue.Obj
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: JsonParseException) {
            null
        }
    }

    // Mirrors Number.isInteger: any finite whole number, whether written as 5 or 5.0. Values
    // beyond Long saturate, which keeps the "far future" meaning of an absurd exp.
    private fun integer(value: JsonValue?): Long? {
        val number = (value as? JsonValue.Num)?.value ?: return null
        return if (number == Math.floor(number)) number.toLong() else null
    }
}
