package io.github.taskin26.baskonus

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log

/**
 * Telefon açılınca, uygulama güncellenince ve telefon uygulamayı arka planda kapattığında
 * dinlemeye kendiliğinden yeniden başlar. Kişi çevrimdışı görünmesin diye 15 dakikada bir de bakılır.
 */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> if (context.repository.settings.startOnBoot) start(context, force = true)
            Intent.ACTION_MY_PACKAGE_REPLACED -> start(context, force = true)
            ACTION_KEEP_ALIVE -> start(context, force = false)
        }
    }

    companion object {
        private const val TAG = "StartReceiver"
        private const val ACTION_KEEP_ALIVE = "io.github.taskin26.baskonus.KEEP_ALIVE"
        private const val CHECK_EVERY_MS = AlarmManager.INTERVAL_FIFTEEN_MINUTES

        /** Servis çalışmıyorsa başlatır. Kişi kendisi kapattıysa yalnızca [force] ile başlar. */
        fun start(context: Context, force: Boolean) {
            val repository = context.repository
            if (repository.token.value == null || PttService.running) return
            if (!force && repository.settings.stoppedByUser) return
            repository.settings.stoppedByUser = false
            // Pil kısıtı varsa Android arka planda başlatmaya izin vermeyebilir; sonraki denemede yine bakılır
            runCatching { PttService.startInBackground(context) }
                .onFailure { Log.w(TAG, "Servis başlatılamadı", it) }
        }

        private fun pending(context: Context, code: Int) = PendingIntent.getBroadcast(
            context, code,
            Intent(context, StartReceiver::class.java).setAction(ACTION_KEEP_ALIVE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        /** Düzenli kontrolü kurar; aynı alarm tekrar kurulursa yenisi eskinin yerini alır. */
        fun schedulePeriodic(context: Context) {
            context.getSystemService(AlarmManager::class.java).setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + CHECK_EVERY_MS,
                CHECK_EVERY_MS,
                pending(context, 0)
            )
        }

        /** Uygulama son uygulamalardan kaydırılınca bazı telefonlar servisi de öldürür; birkaç saniye sonra bakılır. */
        fun scheduleSoon(context: Context) {
            context.getSystemService(AlarmManager::class.java).set(
                AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 5000, pending(context, 1)
            )
        }
    }
}
