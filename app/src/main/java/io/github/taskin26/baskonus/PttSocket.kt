package io.github.taskin26.baskonus

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject

/** Kopunca kendiliğinden yeniden bağlanan soket. onAudio dışındaki olaylar [scope] (ana iş parçacığı) içinde gelir. */
class PttSocket(
    private val scope: CoroutineScope,
    private val client: OkHttpClient,
    private val url: String,
    private val onEvent: (JSONObject) -> Unit,
    private val onLost: () -> Unit,
    private val onAudio: (ByteArray) -> Unit,
    private val device: () -> JSONObject = { JSONObject() },
    private val quiet: () -> Boolean = { false }
) {
    private companion object {
        const val KEEPALIVE_MS = 5 * 60 * 1000L
        val RETRY_DELAYS_MS = longArrayOf(500, 2000, 4000, 8000, 15000)
    }

    @Volatile
    private var socket: WebSocket? = null
    private var token: String? = null
    private var attempts = 0
    private var retryJob: Job? = null
    private var keepaliveJob: Job? = null

    fun connect(token: String) {
        if (this.token == token) return
        disconnect()
        this.token = token
        open()
    }

    fun disconnect() {
        token = null
        attempts = 0
        retryJob?.cancel()
        keepaliveJob?.cancel()
        val old = socket
        socket = null // Eski soketten gelecek olaylar artık yok sayılır
        if (old != null && !old.close(1000, null)) old.cancel()
    }

    /** Ağ değişince beklemeden yeniden bağlanır. */
    fun reconnectNow() {
        if (token == null) return
        val old = socket
        socket = null
        old?.cancel()
        keepaliveJob?.cancel()
        onLost()
        attempts = 0
        open()
    }

    fun send(type: String, vararg params: Pair<String, Any>) {
        val json = JSONObject().put("type", type)
        for ((key, value) in params) json.put(key, value)
        socket?.send(json.toString())
    }

    fun sendAudio(frame: ByteArray) {
        // Ağ tıkanırsa ses sonsuza kadar birikmesin
        socket?.let { if (it.queueSize() < 64 * 1024) it.send(frame.toByteString()) }
    }

    private fun open() {
        retryJob?.cancel()
        socket = client.newWebSocket(Request.Builder().url(url).build(), Events())
    }

    private fun lost(ws: WebSocket) {
        if (ws !== socket) return
        socket = null
        keepaliveJob?.cancel()
        onLost()
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(RETRY_DELAYS_MS[attempts.coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
            attempts++
            open()
        }
    }

    private fun handle(ws: WebSocket, json: JSONObject) {
        if (ws !== socket) return
        if (json.optString("type") == "ready") {
            attempts = 0
            // Ücretsiz sunucu 15 dakika mesaj gelmezse uyur; bağlıyken uyanık tut
            keepaliveJob?.cancel()
            keepaliveJob = scope.launch {
                while (true) {
                    delay(KEEPALIVE_MS)
                    send("keepalive")
                }
            }
        }
        onEvent(json)
    }

    private inner class Events : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket === socket) send("auth", "token" to (token ?: return@launch), "video" to true, "device" to device(), "quiet" to quiet())
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            scope.launch { handle(webSocket, json) }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket === socket) onAudio(bytes.toByteArray())
        }

        // Sunucu kapatınca OkHttp, biz de close() demeden onClosed çağırmaz
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            scope.launch { lost(webSocket) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            scope.launch { lost(webSocket) }
        }
    }
}
