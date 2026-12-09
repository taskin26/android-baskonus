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
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Uygulama arka plandayken ve ekran kapalıyken bağlantıyı ayakta tutar. */
class PttService : Service() {

    companion object {
        private const val TAG = "PttService"
        private const val CHANNEL_ID = "connection_no_badge"
        private const val POKE_CHANNEL_ID = "pokes_own_sound"
        private val POKE_VIBRATION = longArrayOf(0, 400, 150, 400, 150, 700)
        private const val EMOJI_CHANNEL_ID = "emojis"
        private const val CALL_CHANNEL_ID = "calls"
        private const val CALL_NOTIFICATION_ID = 3
        private const val SOS_CHANNEL_ID = "sos"
        private const val SOS_NOTIFICATION_ID = 4
        private const val BIRTHDAY_NOTIFICATION_ID = 5
        private const val LOCATION_NOTIFICATION_ID = 6
        private val HEADSET_KEYS = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE
        )
        /** Kimse "Gördüm" demezse alarm bu kadar çalar, bildirim kalır. */
        private const val SOS_RING_MS = 5 * 60_000L
        private const val ACTION_REJECT = "reject"
        private const val POKE_NOTIFICATION_ID = 2
        private const val OLD_CHANNEL_ID = "connection"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "stop"

        private const val EXTRA_BACKGROUND = "background"

        /** Mikrofon açılamaz; konuşma ekranı görününce [start] ile tamamlanır. */
        fun startInBackground(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, PttService::class.java).putExtra(EXTRA_BACKGROUND, true)
        )

        /** Servis ön planda çalışıyor mu? */
        @Volatile
        var running = false
            private set

        /** Uygulamayı kapatır ve çevrimdışı olur. */
        fun stop(context: Context) {
            context.startService(Intent(context, PttService::class.java).setAction(ACTION_STOP))
        }

        /** Yalnızca uygulama ekrandayken çağrılmalı. */
        fun start(context: Context) {
            context.repository.settings.stoppedByUser = false
            ContextCompat.startForegroundService(context, Intent(context, PttService::class.java))
        }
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
        notifications.createNotificationChannel(
            NotificationChannel(POKE_CHANNEL_ID, "Dürtmeler", NotificationManager.IMPORTANCE_HIGH).apply {
                // Çağrı sesini ve titreşimi uygulama kendisi verir; telefonun kısık bipi yetmiyor
                setSound(null, null)
                enableVibration(false)
            }
        )
        notifications.createNotificationChannel(
            NotificationChannel(EMOJI_CHANNEL_ID, "Emojiler", NotificationManager.IMPORTANCE_DEFAULT)
        )
        repository.onPoke = ::onPoke
        notifications.createNotificationChannel(
            NotificationChannel(CALL_CHANNEL_ID, "Görüntülü aramalar", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // Zili Ringer çalar
                enableVibration(false)
            }
        )
        notifications.createNotificationChannel(
            NotificationChannel(SOS_CHANNEL_ID, "Acil durum (SOS)", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null) // Alarmı SosAlarm çalar
                enableVibration(false)
            }
        )
        repository.onSos = { LockScreen.openSos(this) }
        val sosAlarm = SosAlarm(this).also { sosAlarm = it }
        scope.launch {
            repository.sosAlerts.collectLatest { alerts ->
                showSos(alerts)
                if (alerts.isEmpty()) return@collectLatest sosAlarm.stop()
                sosAlarm.start()
                delay(SOS_RING_MS)
                sosAlarm.stop()
            }
        }
        repository.onLocation = ::showLocation
        scope.launch {
            repository.headsetTalk.collect { on ->
                if (on) startHeadset() else stopHeadset()
            }
        }
        scope.launch { // Gece sessiz saati başlayınca ve bitince
            while (true) {
                repository.updateQuiet()
                delay(30_000)
            }
        }
        scope.launch {
            repository.snapshot.collect { it?.let(::notifyBirthdays) }
        }
        val ringer = Ringer(this).also { ringer = it }
        scope.launch {
            repository.call.state.collect {
                ringer.update(it)
                showCall(it)
            }
        }
        // Var olan kanalın rozet ayarı değiştirilemediği için eski kanal silinir
        for (old in listOf(OLD_CHANNEL_ID, "pokes")) runCatching { notifications.deleteNotificationChannel(old) }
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
        if (intent?.action == ACTION_REJECT) {
            repository.call.hangUp()
            return if (running) START_STICKY else START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            repository.settings.stoppedByUser = true
            getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
            stopSelf()
            return START_NOT_STICKY
        }
        // intent null: telefon servisi kapatıp kendisi yeniden başlattı, ekran açık değil
        if (intent == null && (repository.settings.stoppedByUser || repository.token.value == null)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val inBackground = intent == null || intent.getBooleanExtra(EXTRA_BACKGROUND, false)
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
        running = true
        repository.goOnline()
        StartReceiver.schedulePeriodic(this)
        // Telefon servisi kapatırsa yeniden başlatsın; o zaman mikrofonsuz (arka plan) türüyle açılır
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        if (!repository.settings.stoppedByUser) StartReceiver.scheduleSoon(this)
    }

    private fun statusText(connected: Boolean, talk: TalkState) = when {
        !connected -> "Bağlanıyor..."
        talk is TalkState.Hearing && talk.key.kind == Kind.GROUP -> "${talk.speaker} konuşuyor (${talk.title})"
        talk is TalkState.Hearing -> "${talk.speaker} konuşuyor"
        talk is TalkState.Talking -> "Konuşuyorsun"
        else -> "Bağlı, dinlemede"
    }

    private var ringer: Ringer? = null
    private var sosAlarm: SosAlarm? = null
    private var mediaSession: MediaSession? = null

    /** Kulaklığın düğmesi bu oturuma gelir. Müzik uygulaması çalarken düğme onda kalabilir. */
    private fun startHeadset() {
        if (mediaSession != null) return
        mediaSession = MediaSession(this, "baskonus").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onMediaButtonEvent(intent: Intent): Boolean {
                    val event = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (event == null || event.keyCode !in HEADSET_KEYS) return super.onMediaButtonEvent(intent)
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) repository.onHeadsetButton(true)
                    if (event.action == KeyEvent.ACTION_UP) repository.onHeadsetButton(false)
                    return true
                }
            })
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .build()
            )
            isActive = true
        }
    }

    private fun stopHeadset() {
        mediaSession?.run {
            isActive = false
            release()
        }
        mediaSession = null
    }

    private fun showLocation(from: String, lat: Double, lon: Double) {
        val open = PendingIntent.getActivity(
            this, 8, Intent(Intent.ACTION_VIEW, Locator.mapUrl(lat, lon).toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, EMOJI_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("📍 $from konumunu gönderdi")
            .setContentText("Haritada görmek için dokun")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(LOCATION_NOTIFICATION_ID, notification)
    }

    private fun showSos(alerts: List<SosAlert>) {
        val notifications = getSystemService(NotificationManager::class.java)
        val alert = alerts.lastOrNull() ?: return notifications.cancel(SOS_NOTIFICATION_ID)
        val open = PendingIntent.getActivity(
            this, 6, SosActivity.intent(this), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, SOS_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("🆘 ${alert.from} acil durum bildirdi!")
            .setContentText("Görmek için dokun")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setOngoing(true)
            .build()
        notifications.notify(SOS_NOTIFICATION_ID, notification)
    }

    /** Günde bir kez, sabah 9'dan sonra. */
    private fun notifyBirthdays(snapshot: Snapshot) {
        val now = java.util.Calendar.getInstance()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(now.time)
        if (now.get(java.util.Calendar.HOUR_OF_DAY) < 9 || repository.settings.birthdayNotified == today) return
        val people = snapshot.birthdaysToday()
        if (people.isEmpty()) return
        repository.settings.birthdayNotified = today
        val open = PendingIntent.getActivity(
            this, 7, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, EMOJI_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("🎂 Bugün doğum günü")
            .setContentText(people.joinToString { it.name } + " — kutlamayı unutma!")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(BIRTHDAY_NOTIFICATION_ID, notification)
    }

    private fun showCall(state: CallState) {
        val notifications = getSystemService(NotificationManager::class.java)
        if (state == CallState.Idle) return notifications.cancel(CALL_NOTIFICATION_ID)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 3, CallActivity.intent(this), flags)
        val reject = PendingIntent.getService(
            this, 4, Intent(this, PttService::class.java).setAction(ACTION_REJECT), flags
        )
        // Yalnızca gelen arama ekranın üstünde belirsin
        val builder = NotificationCompat.Builder(this, if (state is CallState.Incoming) CALL_CHANNEL_ID else CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setGroup("call") // Diğer bildirimlerin altına katlanmasın
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (state is CallState.Incoming) {
            // Önce ekran, sonra bildirim; bkz. onPoke
            LockScreen.openCall(this)
            builder.setContentTitle(state.name).setContentText("📹 Görüntülü arıyor")
                .setFullScreenIntent(open, true)
                .addAction(0, "Reddet", reject)
                .addAction(0, "Aç", PendingIntent.getActivity(this, 5, CallActivity.intent(this, accept = true), flags))
        } else {
            builder.setContentTitle("Görüntülü görüşme").setContentText("Dönmek için dokun")
                .addAction(0, "Bitir", reject)
        }
        notifications.notify(CALL_NOTIFICATION_ID, builder.build())
    }

    private fun onPoke(poke: Poke) {
        // Bildirim bazı telefonlarda ekranı kendisi yakar ve "kullanılıyor" sandırır; önce ekran açılmalı
        if (repository.settings.pokesOpenScreen) {
            LockScreen.bringToFront(this, poke.key, onlyWhenLocked = poke.emoji != null)
        }
        if (poke.emoji == null) alertForNudge()
        // Emoji uygulama açıkken ekranda görünür
        if (poke.emoji != null && repository.mainVisible) return
        val open = PendingIntent.getActivity(
            this, 2, MainActivity.openIntent(this, poke.key),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, if (poke.emoji == null) POKE_CHANNEL_ID else EMOJI_CHANNEL_ID)
            .setContentTitle(poke.from)
            .setContentText(poke.emoji ?: "👉 Seni dürttü! Neredesin?")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setPriority(if (poke.emoji == null) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .build()
        getSystemService(NotificationManager::class.java).notify(POKE_NOTIFICATION_ID, notification)
    }

    /** Telefon sessizse susar, titreşimdeyse yalnızca titrer, Rahatsız Etme açıksa hiçbir şey yapmaz. */
    @Suppress("DEPRECATION")
    private fun alertForNudge() {
        val filter = getSystemService(NotificationManager::class.java).currentInterruptionFilter
        val ringer = getSystemService(AudioManager::class.java).ringerMode
        if (filter > NotificationManager.INTERRUPTION_FILTER_ALL || ringer == AudioManager.RINGER_MODE_SILENT) return
        getSystemService(Vibrator::class.java).vibrate(
            VibrationEffect.createWaveform(POKE_VIBRATION, -1),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build()
        )
        if (ringer == AudioManager.RINGER_MODE_NORMAL) repository.playCallTone()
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
        running = false
        scope.cancel()
        repository.onPoke = null
        repository.onSos = null
        repository.onLocation = null
        stopHeadset()
        sosAlarm?.stop()
        getSystemService(NotificationManager::class.java).cancel(SOS_NOTIFICATION_ID)
        repository.call.hangUp()
        ringer?.stop()
        getSystemService(NotificationManager::class.java).cancel(CALL_NOTIFICATION_ID)
        unregisterReceiver(ringerReceiver)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        repository.goOffline()
        wakeLock?.release()
        wifiLock?.release()
        getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        super.onDestroy()
    }
}
