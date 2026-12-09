package io.github.taskin26.baskonus

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

sealed interface CallState {
    data object Idle : CallState

    /** [callId] sunucu aramayı başlatınca dolar; [ringing] karşı telefon gerçekten çalınca true olur. */
    data class Outgoing(
        val peerId: Int,
        val name: String,
        val callId: String? = null,
        val ringing: Boolean = false
    ) : CallState
    data class Incoming(val peerId: Int, val name: String, val callId: String) : CallState
    data class Active(
        val peerId: Int,
        val name: String,
        val callId: String,
        val caller: Boolean,
        val connected: Boolean = false
    ) : CallState
}

/** Ekrandaki görüntü alanına bağlanır; görüşme bitse de ekran kapanana kadar güvenle durur. */
class ScreenSink : VideoSink {
    @Volatile
    var target: VideoSink? = null

    override fun onFrame(frame: VideoFrame) {
        target?.onFrame(frame)
    }
}

/**
 * Birebir görüntülü arama. Görüntü ve ses telefonlar arasında şifreli gider (WebRTC); sunucu yalnızca
 * buluşturur. Tüm işlevler ana iş parçacığından çağrılır.
 */
class VideoCall(
    private val context: Context,
    private val scope: CoroutineScope,
    private val send: (type: String, params: Array<out Pair<String, Any>>) -> Unit,
    private val show: (String) -> Unit,
    private val nameOf: (userId: Int, fallback: String) -> String = { _, name -> name }
) {
    private companion object {
        const val TAG = "VideoCall"
        const val WIDTH = 960
        const val HEIGHT = 540
        const val FPS = 24
        const val MAX_VIDEO_BPS = 900_000
        const val MAX_MOBILE_VIDEO_BPS = 450_000 // Mobil veride saatte ~0,5 GB
        const val CONNECT_TIMEOUT_MS = 30_000L
    }

    private val _state = MutableStateFlow<CallState>(CallState.Idle)
    val state = _state.asStateFlow()
    private val _micOn = MutableStateFlow(true)
    val micOn = _micOn.asStateFlow()
    private val _cameraOn = MutableStateFlow(true)
    val cameraOn = _cameraOn.asStateFlow()
    private val _frontCamera = MutableStateFlow(true)
    val frontCamera = _frontCamera.asStateFlow()

    val localSink = ScreenSink()
    val remoteSink = ScreenSink()
    val egl: EglBase by lazy { EglBase.create() }

    private val factory: PeerConnectionFactory by lazy {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context).createInitializationOptions()
        )
        PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var connection: PeerConnection? = null
    private var media: LocalMedia? = null
    private var remoteReady = false
    private val waitingCandidates = mutableListOf<IceCandidate>()
    private var timeoutJob: Job? = null
    private var screenVisible = false

    // --- Kullanıcı ---

    fun start(peerId: Int, name: String) {
        if (state.value != CallState.Idle) return
        _state.value = CallState.Outgoing(peerId, name)
        openMedia()
        send("call_start", arrayOf("id" to peerId))
    }

    fun accept() {
        val incoming = state.value as? CallState.Incoming ?: return
        _state.value = CallState.Active(incoming.peerId, incoming.name, incoming.callId, caller = false)
        openMedia()
        startTimeout()
        send("call_accept", arrayOf("callId" to incoming.callId))
    }

    fun hangUp() {
        val callId = when (val current = state.value) {
            CallState.Idle -> return
            is CallState.Outgoing -> current.callId
            is CallState.Incoming -> current.callId
            is CallState.Active -> current.callId
        }
        send("call_end", if (callId == null) emptyArray() else arrayOf("callId" to callId))
        close()
    }

    fun toggleMic() {
        _micOn.value = !micOn.value
        media?.audioTrack?.setEnabled(micOn.value)
    }

    fun toggleCamera() {
        _cameraOn.value = !cameraOn.value
        updateCamera()
    }

    fun switchCamera() {
        media?.capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) {
                _frontCamera.value = isFront
            }

            override fun onCameraSwitchError(error: String?) {
                Log.w(TAG, "Kamera değişmedi: $error")
            }
        })
    }

    /** Android arka planda kameraya izin vermez; ekran gidince görüntü durur, ses sürer. */
    fun onScreenVisible(visible: Boolean) {
        screenVisible = visible
        updateCamera()
    }

    // --- Sunucu ---

    fun onEvent(type: String, event: JSONObject) {
        val current = state.value
        when (type) {
            "call_ringing" -> if (current is CallState.Outgoing) {
                _state.value = current.copy(callId = event.getString("callId"))
            }
            "call_alerting" -> if (current is CallState.Outgoing) _state.value = current.copy(ringing = true)
            "call_incoming" -> {
                send("call_alerting", arrayOf("callId" to event.getString("callId")))
                if ((current as? CallState.Incoming)?.callId == event.getString("callId")) return
                // Arama kaydı yalnızca sunucuda tektir; burada kalan eski bir görüşme kapanır
                if (current != CallState.Idle) close()
                _state.value = CallState.Incoming(
                    event.getInt("id"), nameOf(event.getInt("id"), event.getString("from")), event.getString("callId")
                )
            }
            "call_accepted" -> {
                val callId = event.getString("callId")
                if (current is CallState.Outgoing) {
                    _state.value = CallState.Active(current.peerId, current.name, callId, caller = true)
                    startTimeout()
                }
                if ((state.value as? CallState.Active)?.callId == callId) connect(event.getJSONArray("iceServers"))
            }
            "call_signal" -> if ((current as? CallState.Active)?.callId == event.getString("callId")) {
                onSignal(event.getJSONObject("data"))
            }
            "call_ended" -> {
                val callId = if (event.isNull("callId")) null else event.getString("callId")
                val mine = when (current) {
                    CallState.Idle -> false
                    is CallState.Outgoing -> callId == null || current.callId == null || current.callId == callId
                    is CallState.Incoming -> current.callId == callId
                    is CallState.Active -> current.callId == callId
                }
                if (mine) {
                    close()
                    show(event.getString("reason"))
                }
            }
        }
    }

    /** Sunucu bağlantısı koparsa yalnızca henüz başlamamış arama biter; süren görüşme doğrudandır. */
    fun onServerLost() {
        if (state.value !is CallState.Active) close()
    }

    // --- Bağlantı ---

    private fun connect(servers: JSONArray) {
        if (connection != null) return
        val ice = (0 until servers.length()).map { index ->
            val server = servers.getJSONObject(index)
            val urls = server.getJSONArray("urls").let { list -> (0 until list.length()).map(list::getString) }
            PeerConnection.IceServer.builder(urls)
                .setUsername(server.optString("username"))
                .setPassword(server.optString("credential"))
                .createIceServer()
        }
        val config = PeerConnection.RTCConfiguration(ice).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        val metered = context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered
        val maxBitrate = if (metered) MAX_MOBILE_VIDEO_BPS else MAX_VIDEO_BPS
        val pc = factory.createPeerConnection(config, Observer()) ?: return fail()
        connection = pc
        media?.let { local ->
            local.audioTrack?.let { pc.addTrack(it, listOf("call")) }
            local.videoTrack?.let { track ->
                val sender = pc.addTrack(track, listOf("call"))
                sender.parameters = sender.parameters.apply { encodings.forEach { it.maxBitrateBps = maxBitrate } }
            }
        }
        if ((state.value as? CallState.Active)?.caller == true) offer()
    }

    private fun offer(restart: Boolean = false) {
        val pc = connection ?: return
        if (restart) pc.restartIce()
        val constraints = MediaConstraints().apply {
            // Kameraya izin vermeyen de karşı tarafı görebilsin
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        }
        pc.createOffer(Sdp(pc) { applyLocal(pc, it) }, constraints)
    }

    private fun applyLocal(pc: PeerConnection, description: SessionDescription) {
        pc.setLocalDescription(Sdp(pc), description)
        signal(JSONObject().put("type", description.type.canonicalForm()).put("sdp", description.description))
    }

    private fun onSignal(data: JSONObject) {
        val pc = connection ?: return
        if (data.has("candidate")) {
            val candidate = IceCandidate(data.getString("mid"), data.getInt("line"), data.getString("candidate"))
            if (remoteReady) pc.addIceCandidate(candidate) else waitingCandidates += candidate
            return
        }
        val type = SessionDescription.Type.fromCanonicalForm(data.getString("type"))
        pc.setRemoteDescription(
            Sdp(pc, onSet = {
                remoteReady = true
                waitingCandidates.forEach(pc::addIceCandidate)
                waitingCandidates.clear()
                if (type == SessionDescription.Type.OFFER) pc.createAnswer(Sdp(pc) { applyLocal(pc, it) }, MediaConstraints())
            }),
            SessionDescription(type, data.getString("sdp"))
        )
    }

    private fun signal(data: JSONObject) {
        val callId = (state.value as? CallState.Active)?.callId ?: return
        send("call_signal", arrayOf("callId" to callId, "data" to data))
    }

    private fun onConnectionChanged(pc: PeerConnection, change: PeerConnection.PeerConnectionState) {
        val active = state.value as? CallState.Active ?: return
        if (pc !== connection) return
        when (change) {
            PeerConnection.PeerConnectionState.CONNECTED -> {
                timeoutJob?.cancel()
                _state.value = active.copy(connected = true)
            }
            PeerConnection.PeerConnectionState.DISCONNECTED, PeerConnection.PeerConnectionState.FAILED -> {
                if (active.connected) {
                    _state.value = active.copy(connected = false)
                    startTimeout()
                }
                // Wi-Fi ile mobil veri arasında geçişte yeni yol aranır
                if (change == PeerConnection.PeerConnectionState.FAILED && active.caller) offer(restart = true)
            }
            else -> Unit
        }
    }

    private fun startTimeout() {
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(CONNECT_TIMEOUT_MS)
            timeoutJob = null
            fail()
        }
    }

    private fun fail() {
        hangUp()
        show("Görüntülü bağlantı kurulamadı")
    }

    private fun close() {
        if (state.value == CallState.Idle) return
        _state.value = CallState.Idle
        timeoutJob?.cancel()
        timeoutJob = null
        connection?.dispose()
        connection = null
        media?.close()
        media = null
        remoteReady = false
        waitingCandidates.clear()
        _micOn.value = true
        _cameraOn.value = true
        _frontCamera.value = true
        restoreAudio()
    }

    // --- Kamera, mikrofon, hoparlör ---

    private fun openMedia() {
        routeAudio()
        media = try {
            LocalMedia()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Kamera veya mikrofon açılamadı", e)
            null
        }
        updateCamera()
    }

    private fun updateCamera() {
        media?.capture(cameraOn.value && screenVisible)
    }

    private fun granted(permission: String) =
        context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private inner class LocalMedia {
        private val audioSource = factory.createAudioSource(MediaConstraints())
        val audioTrack = if (granted(android.Manifest.permission.RECORD_AUDIO)) {
            factory.createAudioTrack("audio", audioSource)
        } else null

        val capturer: CameraVideoCapturer? = if (granted(android.Manifest.permission.CAMERA)) openCamera() else null
        private val videoSource = capturer?.let { factory.createVideoSource(false) }
        private val helper = capturer?.let { SurfaceTextureHelper.create("camera", egl.eglBaseContext) }
        val videoTrack: VideoTrack? = videoSource?.let { factory.createVideoTrack("video", it) }
        private var capturing = false

        init {
            capturer?.initialize(helper, context, videoSource!!.capturerObserver)
            videoTrack?.addSink(localSink)
        }

        private fun openCamera(): CameraVideoCapturer? {
            val cameras = Camera2Enumerator(context)
            val name = cameras.deviceNames.firstOrNull(cameras::isFrontFacing) ?: cameras.deviceNames.firstOrNull()
            _frontCamera.value = name != null && cameras.isFrontFacing(name)
            return name?.let { cameras.createCapturer(it, null) }
        }

        fun capture(on: Boolean) {
            if (capturer == null || on == capturing) return
            capturing = on
            videoTrack?.setEnabled(on)
            if (on) capturer.startCapture(WIDTH, HEIGHT, FPS) else capturer.stopCapture()
        }

        fun close() {
            capture(false)
            capturer?.dispose()
            videoTrack?.dispose()
            videoSource?.dispose()
            helper?.dispose()
            audioTrack?.dispose()
            audioSource.dispose()
        }
    }

    /** Kulaklık takılıysa ona, değilse hoparlöre verir. */
    @Suppress("DEPRECATION")
    private fun routeAudio() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        if (Build.VERSION.SDK_INT >= 31) {
            val preferred = listOf(
                AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
            )
            val devices = audioManager.availableCommunicationDevices
            preferred.firstNotNullOfOrNull { type -> devices.find { it.type == type } }
                ?.let { runCatching { audioManager.setCommunicationDevice(it) } }
        } else {
            val headset = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
            audioManager.isSpeakerphoneOn = !headset
        }
    }

    @Suppress("DEPRECATION")
    private fun restoreAudio() {
        if (Build.VERSION.SDK_INT >= 31) audioManager.clearCommunicationDevice() else audioManager.isSpeakerphoneOn = false
        audioManager.mode = AudioManager.MODE_NORMAL
    }

    // --- WebRTC geri çağrıları başka iş parçacığından gelir ---

    private inner class Sdp(
        private val pc: PeerConnection,
        private val onSet: () -> Unit = {},
        private val onCreated: (SessionDescription) -> Unit = {}
    ) : SdpObserver {
        private fun run(block: () -> Unit) {
            scope.launch { if (pc === connection) block() }
        }

        override fun onCreateSuccess(description: SessionDescription) = run { onCreated(description) }
        override fun onSetSuccess() = run(onSet)
        override fun onCreateFailure(error: String?) {
            Log.e(TAG, "SDP oluşturulamadı: $error")
        }

        override fun onSetFailure(error: String?) {
            Log.e(TAG, "SDP uygulanamadı: $error")
        }
    }

    private inner class Observer : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            scope.launch {
                signal(
                    JSONObject().put("mid", candidate.sdpMid).put("line", candidate.sdpMLineIndex)
                        .put("candidate", candidate.sdp)
                )
            }
        }

        override fun onConnectionChange(change: PeerConnection.PeerConnectionState) {
            scope.launch { connection?.let { onConnectionChanged(it, change) } }
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            (transceiver.receiver.track() as? VideoTrack)?.addSink(remoteSink)
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState?) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) = Unit
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) = Unit
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
        override fun onAddStream(stream: MediaStream?) = Unit
        override fun onRemoveStream(stream: MediaStream?) = Unit
        override fun onDataChannel(channel: DataChannel?) = Unit
        override fun onRenegotiationNeeded() = Unit
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) = Unit
    }
}
