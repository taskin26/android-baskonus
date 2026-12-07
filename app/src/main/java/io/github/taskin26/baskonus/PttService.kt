package io.github.taskin26.baskonus

import android.Manifest
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Uygulama arka plandayken ve ekran kapalıyken bağlantıyı ayakta tutar. */
class PttService : Service() {

    companion object {
        private const val TAG = "PttService"
        private const val CHANNEL_ID = "connection_no_badge"
        private const val OLD_CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "stop"

        private const val EXTRA_BACKGROUND = "background"

        /** Mikrofon açılamaz; konuşma ekranı görününce [start] ile tamamlanır. */
        fun startInBackground(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, PttService::class.java).putExtra(EXTRA_BACKGROUND, true)
        )

        /** Uygulamayı kapatır ve çevrimdışı olur. */
        fun stop(context: Context) {
            context.startService(Intent(context, PttService::class.java).setAction(ACTION_STOP))
        }

        /** Yalnızca uygulama ekrandayken çağrılmalı. */
        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, PttService::class.java))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var currentNetwork: Network? = null

    // Wi-Fi ile mobil veri arasında geçince eski bağlantının zaman aşımını bekleme
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (currentNetwork != null && currentNetwork != network) repository.networkChanged()
            else if (currentNetwork == null && !repository.connected.value) repository.networkChanged()
            currentNetwork = network
        }
    }

    private val ringerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = repository.applySilentMode()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            // Samsung sürekli bildirimi simgede "1" diye sayar; rozet kapalı olmalı
            NotificationChannel(CHANNEL_ID, "Bağlantı", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
        // Var olan kanalın rozet ayarı değiştirilemediği için eski kanal silinir
        runCatching { notifications.deleteNotificationChannel(OLD_CHANNEL_ID) }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "baskonus:connection")
            .apply { acquire() }
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "baskonus:wifi")
            .apply { acquire() }
        getSystemService(ConnectivityManager::class.java)
            .registerDefaultNetworkCallback(networkCallback, Handler(Looper.getMainLooper()))

        ContextCompat.registerReceiver(
            this, ringerReceiver, IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        scope.launch { // Sessiz moda bağlantı yokken geçildiyse bağlanınca uygulanır
            repository.snapshot.collect { if (it != null) repository.applySilentMode() }
        }
        scope.launch {
            repository.token.collect { if (it == null) stopSelf() }
        }
        scope.launch {
            repository.talk.collect { if (it is TalkState.Hearing) LockScreen.bringToFront(this@PttService, it.key) }
        }
        scope.launch {
            combine(repository.connected, repository.talk) { c, t -> statusText(c, t) }.distinctUntilChanged().collect {
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(it))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
            stopSelf()
            return START_NOT_STICKY
        }
        val inBackground = intent?.getBooleanExtra(EXTRA_BACKGROUND, false) == true
        var types = if (inBackground && Build.VERSION.SDK_INT >= 34) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
        // Mikrofon izni yoksa Android mikrofon türünü reddeder; yine de dinlenebilsin
        if (!inBackground && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID,
                notification(statusText(repository.connected.value, repository.talk.value)), types
            )
        } catch (e: RuntimeException) {
            Log.e(TAG, "Ön plan servisi başlatılamadı", e)
            stopSelf()
            return START_NOT_STICKY
        }
        repository.goOnline()
        // Android, arka planda mikrofonlu servisi yeniden başlatmaya izin vermez
        return START_NOT_STICKY
    }

    private fun statusText(connected: Boolean, talk: TalkState) = when {
        !connected -> "Bağlanıyor..."
        talk is TalkState.Hearing && talk.key.kind == Kind.GROUP -> "${talk.speaker} konuşuyor (${talk.title})"
        talk is TalkState.Hearing -> "${talk.speaker} konuşuyor"
        talk is TalkState.Talking -> "Konuşuyorsun"
        else -> "Bağlı, dinlemede"
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, PttService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Bas Konuş")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(open)
            .addAction(0, "Kapat", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_NONE)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        unregisterReceiver(ringerReceiver)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        repository.goOffline()
        wakeLock?.release()
        wifiLock?.release()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }
}
