package com.example.pttpro.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** onAudioFrameReceived dışındaki tüm çağrılar [PttSocketClient] scope'unda (ana iş parçacığı) gelir. */
interface PttSocketListener {
    fun onConnectionStateChanged(connected: Boolean)
    fun onFloorGranted()
    fun onFloorDenied(currentSpeaker: String?)
    fun onFloorRevoked()
    fun onSpeakerChanged(speakerId: String?)
    fun onAudioFrameReceived(pcmData: ByteArray)
}

class PttSocketClient(
    private val scope: CoroutineScope,
    private val listener: PttSocketListener
) {
    companion object {
        private const val RECONNECT_DELAY_MS = 2500L
        private const val KEEPALIVE_MS = 5 * 60 * 1000L
    }

    private val client = OkHttpClient.Builder()
        .pingInterval(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null
    private var request: Request? = null
    private var roomId: String = ""
    private var userId: String = ""
    private var reconnectJob: Job? = null
    private var keepaliveJob: Job? = null

    /** Adres geçersizse false döner. */
    fun connect(url: String, room: String, user: String): Boolean {
        val newRequest = try {
            Request.Builder().url(url).build()
        } catch (_: IllegalArgumentException) {
            return false
        }
        disconnect()
        request = newRequest
        roomId = room
        userId = user
        openSocket()
        return true
    }

    fun disconnect() {
        request = null
        reconnectJob?.cancel()
        keepaliveJob?.cancel()
        val old = webSocket
        webSocket = null // Eski soketten gelecek olaylar artık yok sayılır
        if (old != null && !old.close(1000, "Client closed")) old.cancel()
    }

    /** Servis kapanırken çağrılır; OkHttp iş parçacıklarını da bırakır. */
    fun shutdown() {
        disconnect()
        client.dispatcher.executorService.shutdown()
    }

    fun requestFloor() = sendType("floor_request")

    fun releaseFloor() = sendType("floor_release")

    fun sendAudioFrame(pcmData: ByteArray) {
        webSocket?.send(pcmData.toByteString())
    }

    private fun sendType(type: String) {
        webSocket?.send(JSONObject().put("type", type).toString())
    }

    private fun openSocket() {
        val req = request ?: return
        webSocket = client.newWebSocket(req, SocketEvents())
    }

    private fun onLost(ws: WebSocket) {
        if (ws !== webSocket) return
        webSocket = null
        keepaliveJob?.cancel()
        listener.onConnectionStateChanged(false)
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(RECONNECT_DELAY_MS)
            openSocket()
        }
    }

    private fun handleMessage(ws: WebSocket, json: JSONObject) {
        if (ws !== webSocket) return
        val speaker = if (json.isNull("speakerId")) null
        else json.optString("speakerId").takeIf { it.isNotEmpty() }

        when (json.optString("type")) {
            "joined" -> {
                listener.onConnectionStateChanged(true)
                listener.onSpeakerChanged(speaker)
                // Ücretsiz barındırma servisleri mesaj gelmezse uyur; bağlıyken uyanık tut.
                keepaliveJob?.cancel()
                keepaliveJob = scope.launch {
                    while (isActive) {
                        delay(KEEPALIVE_MS)
                        sendType("keepalive")
                    }
                }
            }
            "floor_granted" -> listener.onFloorGranted()
            "floor_denied" -> listener.onFloorDenied(speaker)
            "floor_revoked" -> listener.onFloorRevoked()
            "speaker_changed" -> listener.onSpeakerChanged(speaker)
        }
    }

    private inner class SocketEvents : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            scope.launch {
                if (webSocket !== this@PttSocketClient.webSocket) return@launch
                webSocket.send(
                    JSONObject()
                        .put("type", "join")
                        .put("roomId", roomId)
                        .put("userId", userId)
                        .toString()
                )
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return
            scope.launch { handleMessage(webSocket, json) }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (webSocket === this@PttSocketClient.webSocket) {
                listener.onAudioFrameReceived(bytes.toByteArray())
            }
        }

        // Sunucu kapatınca OkHttp, biz de close() demeden onClosed çağırmaz.
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            scope.launch { onLost(webSocket) }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            scope.launch { onLost(webSocket) }
        }
    }
}
