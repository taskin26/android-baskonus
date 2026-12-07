package io.github.taskin26.baskonus

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Telefon açılınca ve uygulama güncellenince dinlemeye kendiliğinden başlar. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val expected = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> context.repository.settings.startOnBoot
            Intent.ACTION_MY_PACKAGE_REPLACED -> true
            else -> false
        }
        if (!expected || context.repository.token.value == null) return
        runCatching { PttService.startInBackground(context) }
            .onFailure { Log.w("StartReceiver", "Servis başlatılamadı", it) }
    }
}
