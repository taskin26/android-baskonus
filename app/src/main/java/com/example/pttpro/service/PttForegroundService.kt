package com.example.pttpro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.pttpro.MainActivity
import com.example.pttpro.R
import com.example.pttpro.audio.AudioEngine
import com.example.pttpro.network.PttSocketClient
import com.example.pttpro.network.PttSocketListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class PttState {
    DISCONNECTED,
    IDLE,
    TRANSMITTING,
    RECEIVING,
    BUSY
}

data class PttUiState(
    val state: PttState = PttState.DISCONNECTED,
    val activeSpeaker: String? = null,
    val statusMessage: String = "Bağlanılıyor..."
)

class PttForegroundService : Service(), PttSocketListener {

    companion object {
        private const val TAG = "PttService"
        const val CHANNEL_ID = "ptt_channel_01"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.example.pttpro.STOP"
        const val EXTRA_URL = "extra_url"
        const val EXTRA_ROOM = "extra_room"
        const val EXTRA_USER = "extra_user"
    }

    inner class LocalBinder : Binder() {
        fun getService(): PttForegroundService = this@PttForegroundService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _uiState = MutableStateFlow(PttUiState())
    val uiState: StateFlow<PttUiState> = _uiState.asStateFlow()

    /** Kullanıcı düğmeyi şu an basılı tutuyor mu? */
    private var isPressed = false

    /** Söz hakkı bizde mi? Ses iş parçacıkları da okur. */
    @Volatile
    private var isTalking = false
    private var currentSpeakerId: String? = null

    private val socketClient = PttSocketClient(serviceScope, this)
    private val audioEngine = AudioEngine { pcmFrame ->
        if (isTalking) socketClient.sendAudioFrame(pcmFrame)
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification("Bağlanılıyor..."),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } catch (e: RuntimeException) {
            // Örn. mikrofon izni sonradan geri alınmış olabilir
            Log.e(TAG, "Ön plan servisi başlatılamadı", e)
            shutdown()
            return START_NOT_STICKY
        }
        acquireLocks()
        audioEngine.startPlayback(serviceScope)

        val url = intent?.getStringExtra(EXTRA_URL).orEmpty()
        val room = intent?.getStringExtra(EXTRA_ROOM).orEmpty()
        val user = intent?.getStringExtra(EXTRA_USER).orEmpty()
        endTalking()
        currentSpeakerId = null
        _uiState.value = PttUiState()
        if (!socketClient.connect(url, room, user)) shutdown()

        // Android, arka planda mikrofonlu servisi yeniden başlatmaya izin vermez.
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    fun startPushToTalk() {
        if (isPressed || _uiState.value.state == PttState.DISCONNECTED) return
        isPressed = true
        socketClient.requestFloor()
    }

    fun stopPushToTalk() {
        if (!isPressed) return
        isPressed = false
        // İzin cevabı henüz gelmemiş olsa bile bırak; yoksa mikrofon açık kalabilir.
        endTalking()
        socketClient.releaseFloor()
        refreshIdleOrReceivingState()
    }

    private fun endTalking() {
        isPressed = false
        isTalking = false
        audioEngine.stopCapture()
    }

    override fun onConnectionStateChanged(connected: Boolean) {
        if (connected) {
            refreshIdleOrReceivingState()
        } else {
            endTalking()
            currentSpeakerId = null
            setState(
                PttUiState(
                    state = PttState.DISCONNECTED,
                    statusMessage = "Sunucuya ulaşılamıyor, yeniden deneniyor..."
                )
            )
        }
    }

    override fun onFloorGranted() {
        // Parmak çoktan kalktıysa mikrofonu hiç açma (floor_release zaten gönderildi).
        if (!isPressed) return
        currentSpeakerId = null
        audioEngine.clearIncomingAudio()
        isTalking = true
        if (!audioEngine.startCapture(serviceScope)) {
            endTalking()
            socketClient.releaseFloor()
            setState(PttUiState(PttState.IDLE, statusMessage = "Mikrofon açılamadı"))
            return
        }
        setState(PttUiState(PttState.TRANSMITTING, statusMessage = "Konuşuyorsunuz..."))
    }

    override fun onFloorDenied(currentSpeaker: String?) {
        currentSpeakerId = currentSpeaker
        if (!isPressed) {
            refreshIdleOrReceivingState()
            return
        }
        setState(
            PttUiState(
                state = PttState.BUSY,
                activeSpeaker = currentSpeaker,
                statusMessage = "Kanal meşgul (${currentSpeaker ?: "başka kullanıcı"})"
            )
        )
    }

    override fun onFloorRevoked() {
        if (!isTalking) return
        endTalking()
        refreshIdleOrReceivingState()
    }

    override fun onSpeakerChanged(speakerId: String?) {
        currentSpeakerId = speakerId
        if (!isTalking) refreshIdleOrReceivingState()
    }

    override fun onAudioFrameReceived(pcmData: ByteArray) {
        if (!isTalking) audioEngine.enqueueIncomingAudio(pcmData)
    }

    private fun refreshIdleOrReceivingState() {
        val spk = currentSpeakerId
        setState(
            if (spk != null) {
                PttUiState(PttState.RECEIVING, spk, "$spk konuşuyor...")
            } else {
                PttUiState(PttState.IDLE, null, "Hazır — Konuşmak için basılı tutun")
            }
        )
    }

    private fun setState(state: PttUiState) {
        _uiState.value = state
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(state.statusMessage))
    }

    private fun shutdown() {
        endTalking()
        socketClient.disconnect()
        currentSpeakerId = null
        _uiState.value = PttUiState(statusMessage = "Bağlantı kapalı")
        audioEngine.releaseAll()
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Ekran kapalıyken de telsizin dinlemede kalması için. */
    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pttpro:connection")
                .apply { acquire() }
        }
        if (wifiLock == null) {
            wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pttpro:wifi")
                .apply { acquire() }
        }
    }

    private fun releaseLocks() {
        wakeLock?.release()
        wakeLock = null
        wifiLock?.release()
        wifiLock = null
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Bas-Konuş Servisi",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, PttForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("PTT Pro")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(open)
            .addAction(0, "Bağlantıyı Kes", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    override fun onDestroy() {
        endTalking()
        socketClient.shutdown()
        audioEngine.releaseAll()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }
}
