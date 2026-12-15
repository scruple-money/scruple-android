package com.scruple.wallet.miner.pool

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

/**
 * Minimal active WebSocket handle returned by [PoolWebSocketFactory.connect].
 */
interface PoolWebSocketSession {
    fun sendText(text: String): Boolean
    fun close(code: Int = 1000, reason: String = "bye")
}

/**
 * Callback interface for incoming `scruple-pool-v1` WebSocket events.
 */
interface PoolWebSocketListener {
    fun onOpen()
    fun onTextMessage(text: String)
    fun onClosed(code: Int, reason: String)
    fun onFailure(error: String)
}

/**
 * Pluggable WebSocket factory enabling production OkHttp TLS/WS connections and
 * deterministic fake transports in JVM unit tests.
 */
interface PoolWebSocketFactory {
    fun connect(url: String, listener: PoolWebSocketListener): PoolWebSocketSession
}

/**
 * Production OkHttp-backed WebSocket factory supporting both `wss://` (system TLS trust store)
 * and `ws://` endpoints with bounded message frame checks.
 */
class OkHttpPoolWebSocketFactory(
    private val client: OkHttpClient = defaultClient(),
) : PoolWebSocketFactory {

    override fun connect(url: String, listener: PoolWebSocketListener): PoolWebSocketSession {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "scruple-android")
            .build()

        val ws = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    listener.onOpen()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (text.toByteArray(Charsets.UTF_8).size > PoolProtocol.MAX_WS_FRAME_BYTES) {
                        webSocket.close(1009, "frame too large")
                        listener.onFailure("Pool WebSocket frame exceeded 256 KiB limit")
                        return
                    }
                    listener.onTextMessage(text)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(code, reason)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    listener.onClosed(code, reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val detail = t.message?.takeIf { it.isNotBlank() }
                        ?: response?.let { "HTTP ${it.code} ${it.message}" }
                        ?: t::class.simpleName
                        ?: "WebSocket connection failed"
                    listener.onFailure(detail)
                }
            },
        )

        return object : PoolWebSocketSession {
            override fun sendText(text: String): Boolean = ws.send(text)
            override fun close(code: Int, reason: String) {
                ws.close(code, reason)
            }
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(PoolProtocol.CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // Managed by pool idle timer
            .writeTimeout(PoolProtocol.CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }
}
