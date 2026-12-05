package com.alphaaiservice.voicemint.core

import java.net.URI

/** Rule C2 (protocol/MOBILE-PROTOCOL.md): where the live socket is. Vectors in urls.json. */
object LiveUrls {
    const val DEFAULT_BASE_URL = "https://voicemint-api.alphaaiservice.com"

    private val LOCAL_HOSTS = setOf("localhost", "127.0.0.1", "[::1]", "::1", "10.0.2.2")

    /** `https://host[/prefix]` + agent id -> `wss://host[/prefix]/api/v1/agents/{id}/live`, or null when refused. */
    fun forAgent(baseUrl: String, agentId: String): String? {
        if (agentId.isEmpty()) return null
        val uri = parse(baseUrl) ?: return null
        val host = uri.host ?: return null
        val scheme = when (uri.scheme?.lowercase()) {
            "https", "wss" -> "wss"
            "http", "ws" -> if (isLocal(host)) "ws" else return null
            else -> return null
        }
        val path = (uri.rawPath ?: "").trimEnd('/')
        return "$scheme://${uri.rawAuthority}$path/api/v1/agents/${encodeSegment(agentId)}/live"
    }

    /** A `ws_url` from the mint response is usable as is when wss:// (or ws:// to a local host). */
    fun isValidWsUrl(wsUrl: String): Boolean {
        val uri = parse(wsUrl) ?: return false
        val host = uri.host ?: return false
        return when (uri.scheme?.lowercase()) {
            "wss" -> true
            "ws" -> isLocal(host)
            else -> false
        }
    }

    private fun isLocal(host: String): Boolean = host.lowercase() in LOCAL_HOSTS

    private fun parse(value: String): URI? = try {
        if (value.isBlank()) null else URI(value)
    } catch (_: Exception) {
        null
    }

    /** Percent-encode everything but RFC 3986 unreserved characters. */
    fun encodeSegment(segment: String): String {
        val sb = StringBuilder()
        for (b in segment.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xff
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '.' || ch == '_' || ch == '~') {
                sb.append(ch)
            } else {
                sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 0xf])
            }
        }
        return sb.toString()
    }
}
