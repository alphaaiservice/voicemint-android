package com.alphaaiservice.voicemint

import com.alphaaiservice.voicemint.core.LiveTransport
import com.alphaaiservice.voicemint.core.TransportListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/**
 * The live socket over OkHttp. The token rides in `Sec-WebSocket-Protocol`
 * (`voicemint.live, vm_lst_…`), never in the URL; pings every 20 s detect a
 * dead network (protocol/MOBILE-PROTOCOL.md section 2-3).
 */
internal class OkHttpTransport(client: OkHttpClient?) : LiveTransport {
    private val client: OkHttpClient = (client ?: sharedClient).newBuilder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var socket: WebSocket? = null

    override fun connect(url: String, protocols: List<String>, listener: TransportListener) {
        val request = Request.Builder()
            .url(url.replaceFirst("wss://", "https://").replaceFirst("ws://", "http://"))
            .header("Sec-WebSocket-Protocol", protocols.joinToString(", "))
            .header("User-Agent", "voicemint-android/${BuildConfig.SDK_VERSION}")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = listener.onOpen()

            override fun onMessage(webSocket: WebSocket, text: String) = listener.onText(text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = listener.onBinary(bytes.toByteArray())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // The server closed: report it now and complete the close handshake.
                listener.onClosed(code)
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = listener.onClosed(code)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = listener.onFailure(t)
        })
    }

    override fun sendText(text: String) {
        socket?.send(text)
    }

    override fun sendBinary(bytes: ByteArray) {
        socket?.send(bytes.toByteString())
    }

    override fun close(code: Int) {
        socket?.close(code, null)
    }

    private companion object {
        val sharedClient: OkHttpClient by lazy { OkHttpClient() }
    }
}
