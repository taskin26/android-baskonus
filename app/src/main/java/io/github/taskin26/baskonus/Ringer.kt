package io.github.taskin26.baskonus

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator

/** Gelen aramada telefonun zil sesi ve titreşimi, giden aramada çalma sesi. */
class Ringer(private val context: Context) {
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var ringtone: Ringtone? = null
    private var ringback: ToneGenerator? = null

    fun update(state: CallState) {
        stop()
        when (state) {
            is CallState.Incoming -> ring()
            is CallState.Outgoing -> if (state.callId != null) {
                ringback = runCatching { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70) }.getOrNull()
                    ?.apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) }
            }
            else -> Unit
        }
    }

    @Suppress("DEPRECATION")
    private fun ring() {
        val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        val mode = context.getSystemService(AudioManager::class.java).ringerMode
        if (filter > NotificationManager.INTERRUPTION_FILTER_ALL || mode == AudioManager.RINGER_MODE_SILENT) return
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build()
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 1000), 0), attributes)
        if (mode != AudioManager.RINGER_MODE_NORMAL) return
        ringtone = RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))
            ?.apply {
                audioAttributes = attributes
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                runCatching { play() }
            }
    }

    fun stop() {
        ringtone?.stop()
        ringtone = null
        ringback?.release()
        ringback = null
        vibrator.cancel()
    }
}
